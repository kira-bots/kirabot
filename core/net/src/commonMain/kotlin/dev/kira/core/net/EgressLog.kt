package dev.kira.core.net

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class EgressResult { COMPLETED, BLOCKED, FAILED }

/**
 * One request as the privacy view shows it. Never contains bodies, headers, query strings or paths: the
 * origin, sizes and status are enough to answer "where did my data go".
 */
data class EgressLogEntry(
    val atEpochMillis: Long,
    val purpose: EgressPurpose,
    val origin: String,
    val method: String,
    val result: EgressResult,
    val status: Int? = null,
    val requestBytes: Long? = null,
    val responseBytes: Long? = null,
    val denialReason: DenialReason? = null,
)

fun interface EgressLogSink {
    fun record(entry: EgressLogEntry)
}

/**
 * Bounded in-memory log. It feeds the privacy view until the store persists `egress_log`
 * (T-R1-DATA-02 adds the persistent sink).
 */
class InMemoryEgressLog(private val capacity: Int = 1_000) : EgressLogSink {
    private val state = MutableStateFlow<List<EgressLogEntry>>(emptyList())
    val entries: StateFlow<List<EgressLogEntry>> = state.asStateFlow()

    override fun record(entry: EgressLogEntry) {
        state.update { (it + entry).takeLast(capacity) }
    }
}
