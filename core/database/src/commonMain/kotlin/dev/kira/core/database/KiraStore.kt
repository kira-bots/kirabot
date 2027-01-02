package dev.kira.core.database

import app.cash.sqldelight.db.SqlDriver
import dev.kira.core.common.SimpleLock
import dev.kira.core.common.UlidFactory
import dev.kira.core.database.db.KiraDatabase
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.JsonObject
import kotlin.concurrent.Volatile
import kotlin.time.TimeSource

/** The authority identity stamped on every authoritative row. Constant in R1; R2 authority moves change it. */
data class StoreIdentity(val lineageId: String, val epoch: Long)

/**
 * The open Kira store: one SQLCipher database per device (ADR-014, architecture §5).
 *
 * The repositories are the only access path. Every authoritative write goes through [write], which runs one
 * transaction and appends `event_log` rows in it, so the log is complete by construction (T-R1-DATA-02).
 */
class KiraStore internal constructor(
    private val driver: SqlDriver,
    internal val db: KiraDatabase,
    val identity: StoreIdentity,
    internal val clock: () -> Long,
    internal val ids: UlidFactory,
    /** Diagnostics for the store that was opened. */
    val report: StoreReport?,
    /** Optional hook invoked when a store read/write exceeds [SLOW_QUERY_THRESHOLD_MS]. */
    onSlowQuery: ((operation: String, durationMs: Long) -> Unit)? = null,
) : AutoCloseable {
    /** Optional hook invoked when a store read/write exceeds [SLOW_QUERY_THRESHOLD_MS]. */
    @Volatile
    var onSlowQuery: ((operation: String, durationMs: Long) -> Unit)? = onSlowQuery
    /** Signalled after a commit that enqueued outbox jobs, so the worker wakes without polling. */
    internal val outboxSignal = Channel<Unit>(Channel.CONFLATED)

    private val commits = MutableStateFlow(0L)
    private val embeddingCommits = MutableStateFlow(0L)
    private val writer = SimpleLock()

    /**
     * A counter that increases after every committed [write]. Observers re-read when it changes, so every
     * store-backed `Flow` sees each commit without per-table listeners. It is a [StateFlow], so a burst of
     * commits is conflated into one re-read.
     */
    val changes: StateFlow<Long> = commits.asStateFlow()

    /**
     * Dedicated monotonic counter incremented ONLY when rows in `embedding` are inserted, updated, or deleted.
     * Vector indexes observe this instead of [changes] so streaming chat commits never invalidate the embedding matrix.
     */
    val embeddingGeneration: StateFlow<Long> = embeddingCommits.asStateFlow()

    val spaces = SpaceRepository(this)
    val chats = ChatRepository(this)
    val messages = MessageRepository(this)
    val runs = RunRepository(this)
    val effects = EffectRepository(this)
    val providers = ProviderRepository(this)
    val usage = UsageRepository(this)
    val memories = MemoryRepository(this)
    val notes = NoteRepository(this)
    val lifeHub = LifeHubRepository(this)
    val skills = SkillRepository(this)
    val daemons = DaemonRepository(this)
    val syncState = SyncStateRepository(this)
    val syncOps = SyncStoreOps(this)
    val egressLog = EgressLogRepository(this)
    val mcp = McpRepository(this)
    val t3 = T3Repository(this)
    val notifications = NotificationRepository(this)
    val settings = SettingsRepository(this)
    val backups = BackupSnapshotOps(this)
    val events = EventLogReader(this)
    val outbox = OutboxQueue(this)
    val search = SearchService(this)

    /**
     * Runs one write transaction. Writes are serialized here, and on drivers with a connection per thread the
     * transaction also takes the database write lock when it begins ([WriteTransactions]).
     */
    fun <T> write(block: WriteScope.() -> T): T = writeInternal(operation = "write", notifyChanges = true, block = block)

    /**
     * Runs one write transaction WITHOUT incrementing [changes]. Use for background, audit, or internal
     * metadata writes that must not trigger reactive UI refreshes during an active turn.
     */
    fun <T> writeQuiet(block: WriteScope.() -> T): T =
        writeInternal(operation = "writeQuiet", notifyChanges = false, block = block)

    private fun <T> writeInternal(operation: String, notifyChanges: Boolean, block: WriteScope.() -> T): T =
        trackSlow(operation) {
            writer.withLock {
                val transaction = {
                    db.transactionWithResult {
                        val scope = WriteScope(this@KiraStore, clock())
                        val result = scope.block()
                        if (notifyChanges) afterCommit { commits.update { it + 1 } }
                        if (scope.embeddingsMutated) afterCommit { embeddingCommits.update { it + 1 } }
                        if (scope.enqueued) afterCommit { outboxSignal.trySend(Unit) }
                        result
                    }
                }
                val writes = driver as? WriteTransactions
                if (writes != null) writes.asWriter(transaction) else transaction()
            }
        }

    /**
     * Runs read queries on the driver's concurrent WAL reader pool with per-statement WAL consistency
     * (no `BEGIN TRANSACTION` writer lock, avoiding iOS SQLiter single-writer contention on UI renders).
     * Use [readSnapshot] when multiple queries must observe a single atomic point-in-time snapshot.
     */
    fun <T> read(block: () -> T): T = trackSlow("read") { block() }

    /**
     * Runs [block] as a snapshot read for multi-table exports (such as backups). On drivers that support
     * non-blocking `BEGIN DEFERRED` transactions ([ConcurrentReadSnapshot]), wraps [block] in a single read
     * transaction; on Android/iOS, runs directly on the concurrent WAL reader pool without acquiring the
     * exclusive write lock.
     */
    fun <T> readSnapshot(block: () -> T): T = trackSlow("readSnapshot") {
        if (driver is ConcurrentReadSnapshot) {
            db.transactionWithResult { block() }
        } else {
            block()
        }
    }

    private inline fun <T> trackSlow(operation: String, block: () -> T): T {
        val callback = onSlowQuery ?: return block()
        val started = TimeSource.Monotonic.markNow()
        try {
            return block()
        } finally {
            val elapsedMs = started.elapsedNow().inWholeMilliseconds
            if (elapsedMs > SLOW_QUERY_THRESHOLD_MS) {
                callback(operation, elapsedMs)
            }
        }
    }

    /** Generates a monotonic ULID using the store's clock. */
    fun newId(): String = ids.next()

    /** `PRAGMA integrity_check`; "ok" when the store is sound. */
    fun integrityCheck(): String = StoreVerifier.integrityCheck(driver)

    internal fun rawDriver(): SqlDriver = driver

    override fun close() {
        runCatching { egressLog.flushPending() }
        outboxSignal.close()
        driver.close()
    }

    companion object {
        /** The schema version this build writes. */
        val SCHEMA_VERSION: Long get() = KiraSchema.version

        /** Operations slower than this trigger [onSlowQuery] when configured. */
        const val SLOW_QUERY_THRESHOLD_MS: Long = 50L
    }
}

/** The context of one write transaction: the commit time, the event log and the outbox. */
class WriteScope internal constructor(private val store: KiraStore, val now: Long) {
    internal var enqueued = false
        private set

    internal var embeddingsMutated = false
        private set

    internal val db: KiraDatabase get() = store.db
    internal val identity: StoreIdentity get() = store.identity

    internal fun newId(): String = store.ids.next()

    internal fun markEmbeddingsMutated() {
        embeddingsMutated = true
    }

    /** Idempotently appends a content-free tombstone row to `deletion_log` for E2EE sync dominance. */
    internal fun recordDeletionTombstone(ownerKind: String, ownerId: String, deletedAt: Long = now): Boolean {
        if (db.memoryQueries.hasDeletionForOwner(ownerKind, ownerId).executeAsOne() > 0L) return false
        db.memoryQueries.insertDeletionLog(newId(), ownerKind, ownerId, deletedAt)
        return true
    }

    /** Appends one `event_log` row. Payloads carry ids, states and sizes only; never user message text (Issue #29). */
    internal fun event(spaceId: String, entity: String, entityId: String, op: String, payload: JsonObject = EMPTY) {
        db.eventLogQueries.appendEvent(
            space_id = spaceId,
            entity = entity,
            entity_id = entityId,
            op = op,
            payload_json = payload.toString(),
            now = now,
            lineage_id = identity.lineageId,
            epoch = identity.epoch,
        )
    }

    /**
     * Enqueues a job that runs after this transaction commits. [dedupeKey] makes enqueueing idempotent: a
     * second job with the same key is ignored. Returns false when the key already existed.
     */
    fun enqueue(kind: String, dedupeKey: String, payload: String, delayMillis: Long = 0): Boolean {
        db.outboxQueries.enqueueJob(
            id = newId(),
            kind = kind,
            dedupe_key = dedupeKey,
            payload = payload,
            next_attempt_at = now + delayMillis,
            now = now,
        )
        val inserted = db.metaQueries.rowsChanged().executeAsOne() == 1L
        if (inserted) enqueued = true
        return inserted
    }

    internal companion object {
        val EMPTY = JsonObject(emptyMap())
    }
}

/** Raised by repositories for writes that break a state rule, such as consuming an approval twice. */
class StoreConflictException(message: String) : Exception(message)
