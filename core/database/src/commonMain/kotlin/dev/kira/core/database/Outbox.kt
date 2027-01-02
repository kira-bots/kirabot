package dev.kira.core.database

import dev.kira.core.database.db.Outbox
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** A job handed to an [OutboxHandler]. [attempt] starts at 1. */
data class OutboxJob(val id: String, val kind: String, val dedupeKey: String, val payload: String, val attempt: Long)

/**
 * Runs one kind of outbox job. Delivery is at least once: a crash after the handler ran but before the job
 * was marked done runs it again, so handlers must be idempotent (use [OutboxJob.dedupeKey]).
 */
interface OutboxHandler {
    suspend fun handle(job: OutboxJob)
}

/** An [OutboxHandler] from a function. */
fun outboxHandler(block: suspend (OutboxJob) -> Unit): OutboxHandler = object : OutboxHandler {
    override suspend fun handle(job: OutboxJob) = block(job)
}

/** Read access to the outbox, for diagnostics and tests. Jobs are enqueued through [WriteScope.enqueue]. */
class OutboxQueue internal constructor(private val store: KiraStore) {
    fun get(id: String): Outbox? = store.db.outboxQueries.getJob(id).executeAsOneOrNull()

    fun byKey(dedupeKey: String): Outbox? = store.db.outboxQueries.getJobByKey(dedupeKey).executeAsOneOrNull()

    fun count(state: String): Long = store.db.outboxQueries.countJobs(state).executeAsOne()
}

/**
 * Executes outbox jobs after commit (T-R1-DATA-02): claims each due job in a transaction, runs its handler
 * outside any transaction, then marks it done or schedules a retry with exponential backoff. After
 * [maxAttempts] failures, or for a kind with no handler, the job is marked `dead` and kept for diagnostics.
 */
class OutboxWorker(
    private val store: KiraStore,
    private val handlers: Map<String, OutboxHandler>,
    private val maxAttempts: Int = 10,
    private val baseBackoffMillis: Long = 2_000,
    private val maxBackoffMillis: Long = 60 * 60 * 1000,
) {
    /** Runs every job that is due now, up to [limit]. Returns the number of jobs that completed. */
    suspend fun drain(limit: Long = 50): Int {
        val due = store.db.outboxQueries.dueJobs(now = store.clock(), limit = limit).executeAsList()
        var done = 0
        for (row in due) {
            val claimed = store.writeQuiet {
                db.outboxQueries.claimJob(now = now, id = row.id)
                db.metaQueries.rowsChanged().executeAsOne() == 1L
            }
            if (!claimed) continue
            val job = OutboxJob(row.id, row.kind, row.dedupe_key, row.payload, row.attempts + 1)
            val handler = handlers[row.kind]
            if (handler == null) {
                store.writeQuiet { db.outboxQueries.buryJob(last_error = "no handler for ${row.kind}", now = now, id = row.id) }
                continue
            }
            try {
                handler.handle(job)
                store.writeQuiet { db.outboxQueries.completeJob(now = now, id = row.id) }
                done++
            } catch (e: CancellationException) {
                // Return the cancelled job to pending immediately so a restarted worker in the same process can pick it up.
                withContext(NonCancellable) {
                    runCatching {
                        store.writeQuiet {
                            db.outboxQueries.retryJob(
                                next_attempt_at = now,
                                last_error = "cancelled",
                                now = now,
                                id = row.id,
                            )
                        }
                    }
                }
                throw e
            } catch (e: Exception) {
                val error = e::class.simpleName ?: "error"
                store.writeQuiet {
                    if (job.attempt >= maxAttempts) {
                        db.outboxQueries.buryJob(last_error = error, now = now, id = row.id)
                    } else {
                        db.outboxQueries.retryJob(next_attempt_at = now + backoff(job.attempt), last_error = error, now = now, id = row.id)
                    }
                }
            }
        }
        return done
    }

    /** Drains forever: wakes on new commits that enqueued work, or when the next retry is due. */
    suspend fun run() {
        while (true) {
            drain()
            val nextDue = store.db.outboxQueries.nextDueAt().executeAsOneOrNull()?.due
            val wait = if (nextDue == null) IDLE_MILLIS else (nextDue - store.clock()).coerceIn(0, IDLE_MILLIS)
            try {
                withTimeoutOrNull(wait) { store.outboxSignal.receive() }
            } catch (_: ClosedReceiveChannelException) {
                return // the store was closed
            }
        }
    }

    internal fun backoff(attempt: Long): Long {
        val shift = (attempt - 1).coerceIn(0, 30).toInt()
        return (baseBackoffMillis shl shift).coerceAtMost(maxBackoffMillis)
    }

    private companion object {
        const val IDLE_MILLIS = 60_000L
    }
}
