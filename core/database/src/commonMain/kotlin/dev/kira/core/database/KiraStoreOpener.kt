package dev.kira.core.database

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import dev.kira.core.common.UlidFactory
import dev.kira.core.database.db.KiraDatabase
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/** Supplies the store key; [StoreKeyProvider] is the production implementation. */
interface StoreKeySource {
    /**
     * Returns the store key. With app lock on, the key needs user authentication: without [unlockReason] the
     * result is [StoreKeyResult.NeedsUserAuth], and with it the platform prompt is shown with that reason.
     */
    suspend fun obtain(storeFileExists: Boolean, unlockReason: String? = null): StoreKeyResult

    /**
     * Forgets a key that can no longer open the store, after the store was set aside (#128), so the next [obtain]
     * creates a new one. Only called once the store is [StoreKeyResult.Lost].
     */
    suspend fun discardLostKey() {}
}

/** A [StoreKeySource] from a function, for tests and fixed-key tools. */
fun storeKeySource(block: suspend (storeFileExists: Boolean) -> StoreKeyResult): StoreKeySource = object : StoreKeySource {
    override suspend fun obtain(storeFileExists: Boolean, unlockReason: String?): StoreKeyResult = block(storeFileExists)
}

/** The outcome of opening the store. Only [Opened] lets the app continue. */
sealed interface StoreOpenResult {
    /**
     * [key] is a copy of the store key for the attachment store (T-R1-DATA-03), which encrypts files with keys derived
     * from it. Handing it over here means the key is read from the keystore, or released by the app-lock prompt, once.
     */
    class Opened(
        val store: KiraStore,
        val recovery: RecoveryReport,
        val created: Boolean,
        val migratedFrom: Long?,
        val key: StoreKey,
    ) : StoreOpenResult

    /** The key is gone; offer restore from backup or an explicit reset. */
    data object KeyLost : StoreOpenResult

    /** App lock is on: the key is released only after the user authenticates. Nothing was opened. */
    data class Locked(val failure: StoreKeyResult.AuthFailed? = null) : StoreOpenResult

    /** Written by a newer app. The user must update; the store is left untouched. */
    data class NewerSchema(val found: Long, val supported: Long) : StoreOpenResult

    /** The migration failed. When [restored] the pre-migration snapshot is back in place. */
    data class MigrationFailed(val from: Long, val to: Long, val cause: Throwable, val restored: Boolean) : StoreOpenResult
}

/**
 * Opens the Kira store (T-R1-DATA-02, architecture §5.4–5.5):
 *
 * 1. Gets the key; a missing key for an existing file is [StoreOpenResult.KeyLost].
 * 2. For an existing file, opens it with a schema that refuses changes, to learn whether it is current,
 *    older or newer without writing anything.
 * 3. Before a migration, snapshots the closed file; if the migration fails, restores it.
 * 4. Records `schema_meta`, seeds the "Personal" space, runs [StartupRecovery], compacts the event log and
 *    deletes snapshots from earlier starts (the newest one stays until the next successful start).
 */
@OptIn(ExperimentalTime::class)
class KiraStoreOpener(
    private val factory: EncryptedDriverFactory,
    private val keys: StoreKeySource,
    private val appVersion: String,
    private val name: String = DEFAULT_NAME,
    private val clock: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    internal val schema: SqlSchema<QueryResult.Value<Unit>> = KiraSchema,
    private val onSlowQuery: ((operation: String, durationMs: Long) -> Unit)? = null,
) {
    private val ids = UlidFactory(nowMillis = clock)

    /**
     * Opens the store. The key is obtained on the caller's context, because an app-lock prompt must be shown
     * from the platform's UI thread; the file work then runs on [io] when given.
     */
    suspend fun open(unlockReason: String? = null, io: CoroutineDispatcher? = null): StoreOpenResult {
        val path = factory.path(name)
        val exists = if (io == null) existsAfterRecovery(path) else withContext(io) { existsAfterRecovery(path) }
        val key = when (val k = keys.obtain(exists, unlockReason)) {
            StoreKeyResult.Lost -> return StoreOpenResult.KeyLost
            StoreKeyResult.NeedsUserAuth -> return StoreOpenResult.Locked()
            is StoreKeyResult.AuthFailed -> return StoreOpenResult.Locked(k)
            is StoreKeyResult.Ready -> k.key
        }
        // Issue #118: when the caller is cancelled while the open on [io] hands its result back, withContext throws
        // and the result is lost. The store it opened would then have no owner, so it is closed here.
        var produced: StoreOpenResult? = null
        try {
            return if (io == null) {
                openWithKey(path, exists, key)
            } else {
                withContext(io) { openWithKey(path, exists, key).also { produced = it } }
            }
        } catch (e: CancellationException) {
            (produced as? StoreOpenResult.Opened)?.let { lost ->
                lost.store.close()
                lost.key.destroy()
            }
            throw e
        } finally {
            key.destroy()
        }
    }

    /**
     * Moves a store whose key is lost out of the way, so a new store can be created and a backup restored into it
     * (#128). The files are copied to `<store>.unreadable-<time>` beside it before the originals are removed, and
     * Kira never deletes that copy. The store must be closed. Returns the copy's path.
     */
    suspend fun setAsideUnreadable(io: CoroutineDispatcher? = null): String {
        val work = {
            val path = factory.path(name)
            val target = "$path$UNREADABLE_INFIX${clock()}"
            if (StoreFiles.exists(path)) {
                StoreFiles.copy(path, target)
                if (StoreFiles.exists("$path-wal")) StoreFiles.copy("$path-wal", "$target-wal")
                listOf("", "-wal", "-shm", "-journal").forEach { StoreFiles.delete(path + it) }
            }
            target
        }
        val target = if (io == null) work() else withContext(io) { work() }
        keys.discardLostKey()
        return target
    }

    /** Finishes a rollback a previous process left half done (#98), then reports whether the store file exists. */
    private fun existsAfterRecovery(path: String): Boolean {
        SnapshotManager(path).finishInterruptedRestore()
        return StoreFiles.exists(path)
    }

    private fun openWithKey(path: String, exists: Boolean, key: StoreKey): StoreOpenResult {
        val snapshots = SnapshotManager(path)
        var driver: SqlDriver? = null
        var migratedFrom: Long? = null
        var snapshotLabel: String? = null
        var created = !exists

        if (exists) {
            try {
                driver = factory.open(name, key, ProbeSchema(schema.version))
            } catch (t: Throwable) {
                t.findCause<NewerSchemaException>()?.let { return StoreOpenResult.NewerSchema(it.found, it.supported) }
                val upgrade = t.findCause<UpgradeNeededException>()
                when {
                    upgrade != null -> {
                        migratedFrom = upgrade.from
                        snapshotLabel = snapshots.take("v${upgrade.from}-${clock()}")
                    }
                    t.findCause<SchemaMissingException>() != null -> created = true // empty file: create below
                    else -> throw t
                }
            }
        }

        if (driver == null) {
            try {
                driver = factory.open(name, key, schema)
            } catch (t: Throwable) {
                t.findCause<NewerSchemaException>()?.let { return StoreOpenResult.NewerSchema(it.found, it.supported) }
                val from = migratedFrom ?: throw t
                val restored = snapshotLabel?.let { label -> runCatching { snapshots.restore(label) }.isSuccess } ?: false
                return StoreOpenResult.MigrationFailed(from, schema.version, t, restored)
            }
        }

        val open = checkNotNull(driver)
        try {
            val version = open.queryString("PRAGMA user_version")?.toLongOrNull() ?: 0L
            if (version > schema.version) {
                open.close()
                return StoreOpenResult.NewerSchema(version, schema.version)
            }
            val db = KiraDatabase(open)
            ensurePerformanceIndexes(open)
            val identity = recordMeta(db, migratedFrom != null || created)
            val store = KiraStore(open, db, identity, clock, ids, report = null, onSlowQuery = onSlowQuery)
            store.spaces.ensurePersonal()
            val recovery = StartupRecovery.run(store)
            store.events.compact()
            store.writeQuiet { db.outboxQueries.purgeDoneBefore(now - DONE_JOB_RETENTION_MILLIS) }
            snapshots.deleteAllExcept(keep = snapshotLabel)
            return StoreOpenResult.Opened(store, recovery, created, migratedFrom, StoreKey(key.bytes()))
        } catch (t: Throwable) {
            open.close()
            throw t
        }
    }

    private fun recordMeta(db: KiraDatabase, changed: Boolean): StoreIdentity = db.transactionWithResult {
        val meta = db.metaQueries.getMeta().executeAsOneOrNull()
        val identity = meta?.let { StoreIdentity(it.lineage_id, it.epoch) } ?: StoreIdentity(ids.next(), 0)
        if (meta == null || changed || meta.app_version != appVersion || meta.version != schema.version) {
            db.metaQueries.putMeta(
                version = schema.version,
                app_version = appVersion,
                migrated_at = if (meta == null || changed || meta.version != schema.version) clock() else meta.migrated_at,
                lineage_id = identity.lineageId,
                epoch = identity.epoch,
            )
        }
        identity
    }

    /**
     * Ensures secondary indexes exist on already-upgraded v6 stores (zero writes when already present).
     */
    private fun ensurePerformanceIndexes(driver: SqlDriver) {
        val present = driver.queryString(
            "SELECT count(*) FROM sqlite_master WHERE type = 'index' AND name = 'mcp_tool_policy_by_server_tool'",
        )?.toLongOrNull() ?: 0L
        if (present > 0L) return
        for (ddl in PERFORMANCE_INDEX_DDL) {
            driver.execute(null, ddl, 0)
        }
    }

    companion object {
        const val DEFAULT_NAME = "kira.db"

        /** Marks a copy of a store whose key was lost, kept beside the new store (#128). */
        const val UNREADABLE_INFIX = ".unreadable-"
        private const val DONE_JOB_RETENTION_MILLIS = 7L * 24 * 60 * 60 * 1000
        private val PERFORMANCE_INDEX_DDL = listOf(
            "CREATE INDEX IF NOT EXISTS run_by_active_state ON run(state) WHERE state IN ('running', 'waiting_approval')",
            "CREATE INDEX IF NOT EXISTS tool_call_by_run ON tool_call(run_id, created_at, id)",
            "CREATE INDEX IF NOT EXISTS tool_call_by_active_status ON tool_call(status) WHERE status IN ('pending', 'running')",
            "CREATE INDEX IF NOT EXISTS usage_record_by_time ON usage_record(created_at DESC, id DESC)",
            "CREATE INDEX IF NOT EXISTS usage_record_by_trigger ON usage_record(trigger_message_id, created_at, id) WHERE trigger_message_id IS NOT NULL",
            "CREATE INDEX IF NOT EXISTS message_by_parent ON message(parent_id) WHERE parent_id IS NOT NULL",
            "CREATE INDEX IF NOT EXISTS message_part_by_ref ON message_part(space_id, ref, kind) WHERE ref IS NOT NULL",
            "CREATE INDEX IF NOT EXISTS attachment_by_sha256 ON attachment(sha256)",
            "CREATE INDEX IF NOT EXISTS standing_rule_by_space_tool ON standing_rule(space_id, tool, expires_at)",
            "CREATE INDEX IF NOT EXISTS notification_log_by_scheduled ON notification_log(scheduled_at DESC)",
            "CREATE INDEX IF NOT EXISTS mcp_tool_policy_by_server_tool ON mcp_tool_policy(server_id, tool_name)",
        )
    }
}
