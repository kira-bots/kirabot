package dev.kira.platform.sharein

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Normalized inbound content shared into Kira from OS share sheets / drag-and-drop (T-R1-PLAT-02, Issue #10). */
sealed interface SharedPayload {
    data class Text(val text: String, val subject: String? = null) : SharedPayload
    data class Binary(val mimeType: String, val fileName: String, val bytes: ByteArray) : SharedPayload
}

/** Reactive bridge carrying inbound OS share payloads to the active Chat composer. */
class ShareIntakeBridge {
    private val _pending = MutableStateFlow<List<SharedPayload>>(emptyList())
    val pending: StateFlow<List<SharedPayload>> = _pending.asStateFlow()

    fun submit(payload: SharedPayload) {
        submitAll(listOf(payload))
    }

    /**
     * Queues [payloads] until the app takes them. Files beyond [MAX_PENDING_BYTES] in total are dropped, so repeated
     * large shares while nothing takes them cannot fill the heap (#93). Returns how many were dropped.
     */
    fun submitAll(payloads: List<SharedPayload>): Int {
        if (payloads.isEmpty()) return 0
        var dropped = 0
        _pending.update { current ->
            var bytes = current.sumOf { (it as? SharedPayload.Binary)?.bytes?.size?.toLong() ?: 0L }
            val accepted = payloads.filter { p ->
                val size = (p as? SharedPayload.Binary)?.bytes?.size?.toLong() ?: 0L
                (bytes + size <= MAX_PENDING_BYTES).also { ok -> if (ok) bytes += size else dropped++ }
            }
            current + accepted
        }
        return dropped
    }

    companion object {
        const val MAX_PENDING_BYTES: Long = 64L * 1024 * 1024
    }

    fun consumeAll(): List<SharedPayload> {
        var drained: List<SharedPayload> = emptyList()
        _pending.update { current ->
            drained = current
            emptyList()
        }
        return drained
    }
}
