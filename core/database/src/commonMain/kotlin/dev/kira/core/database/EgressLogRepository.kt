package dev.kira.core.database

import dev.kira.core.common.SimpleLock
import dev.kira.core.database.db.Egress_log

/** Persistent egress audit log repository with batched writes and bounded retention (T-R1-SEC-03). */
class EgressLogRepository internal constructor(private val store: KiraStore) {
    private data class PendingEntry(
        val at: Long,
        val purpose: String,
        val origin: String,
        val method: String,
        val result: String,
        val status: Int?,
        val requestBytes: Long?,
        val responseBytes: Long?,
        val denialReason: String?,
    )

    private val batchLock = SimpleLock()
    private val pending = mutableListOf<PendingEntry>()
    private var lastFlushAtMs: Long = 0L

    fun append(
        at: Long,
        purpose: String,
        origin: String,
        method: String,
        result: String,
        status: Int? = null,
        requestBytes: Long? = null,
        responseBytes: Long? = null,
        denialReason: String? = null,
    ) {
        val shouldFlushNow = batchLock.withLock {
            pending += PendingEntry(at, purpose, origin, method, result, status, requestBytes, responseBytes, denialReason)
            if (lastFlushAtMs == 0L) lastFlushAtMs = at
            pending.size >= BATCH_FLUSH_THRESHOLD || (at - lastFlushAtMs) >= BATCH_FLUSH_INTERVAL_MS
        }
        if (shouldFlushNow) {
            flushPending()
        }
    }

    /** Flushes buffered egress entries in a single SQLite transaction and enforces the row cap. */
    fun flushPending() {
        val batch = batchLock.withLock {
            if (pending.isEmpty()) {
                emptyList()
            } else {
                val copy = pending.toList()
                pending.clear()
                lastFlushAtMs = copy.last().at
                copy
            }
        }
        if (batch.isEmpty()) return
        try {
            store.writeQuiet {
                for (e in batch) {
                    db.egressLogQueries.insertEntry(
                        at = e.at,
                        purpose = e.purpose,
                        origin = e.origin,
                        method = e.method,
                        result = e.result,
                        status = e.status?.toLong(),
                        request_bytes = e.requestBytes,
                        response_bytes = e.responseBytes,
                        denial_reason = e.denialReason,
                    )
                }
                db.egressLogQueries.pruneExcess(MAX_STORED_ROWS)
            }
        } catch (t: Throwable) {
            // Retain failed entries in front of the buffer (bounded) so transient write errors don't drop audit rows.
            batchLock.withLock {
                val merged = ArrayList<PendingEntry>(batch.size + pending.size)
                merged.addAll(batch)
                merged.addAll(pending)
                pending.clear()
                val cap = MAX_STORED_ROWS.toInt()
                if (merged.size > cap) {
                    pending.addAll(merged.subList(merged.size - cap, merged.size))
                } else {
                    pending.addAll(merged)
                }
            }
            throw t
        }
    }

    fun listRecent(limit: Long = 200): List<Egress_log> {
        flushPending()
        return store.db.egressLogQueries.listRecent(limit).executeAsList()
    }

    fun pruneOlderThan(retentionMillis: Long = DEFAULT_RETENTION_MILLIS) {
        flushPending()
        store.writeQuiet {
            db.egressLogQueries.pruneBefore(now - retentionMillis)
            db.egressLogQueries.pruneExcess(MAX_STORED_ROWS)
        }
    }

    fun count(): Long {
        flushPending()
        return store.db.egressLogQueries.countAll().executeAsOne()
    }

    companion object {
        const val DEFAULT_RETENTION_MILLIS: Long = 30L * 24 * 60 * 60 * 1000
        private const val BATCH_FLUSH_THRESHOLD: Int = 20
        private const val BATCH_FLUSH_INTERVAL_MS: Long = 5_000L
        private const val MAX_STORED_ROWS: Long = 2_000L
    }
}
