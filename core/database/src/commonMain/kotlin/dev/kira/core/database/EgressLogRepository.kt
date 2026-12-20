package dev.kira.core.database

import dev.kira.core.database.db.Egress_log

/** Persistent egress audit log repository with 30-day retention pruning (T-R1-SEC-03). */
class EgressLogRepository internal constructor(private val store: KiraStore) {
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
    ) = store.writeQuiet {
        db.egressLogQueries.insertEntry(
            at = at,
            purpose = purpose,
            origin = origin,
            method = method,
            result = result,
            status = status?.toLong(),
            request_bytes = requestBytes,
            response_bytes = responseBytes,
            denial_reason = denialReason,
        )
    }

    fun listRecent(limit: Long = 200): List<Egress_log> =
        store.db.egressLogQueries.listRecent(limit).executeAsList()

    fun pruneOlderThan(retentionMillis: Long = DEFAULT_RETENTION_MILLIS) = store.writeQuiet {
        db.egressLogQueries.pruneBefore(now - retentionMillis)
    }

    fun count(): Long = store.db.egressLogQueries.countAll().executeAsOne()

    companion object {
        const val DEFAULT_RETENTION_MILLIS: Long = 30L * 24 * 60 * 60 * 1000
    }
}
