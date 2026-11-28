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
        _pending.update { it + payload }
    }

    fun submitAll(payloads: List<SharedPayload>) {
        if (payloads.isEmpty()) return
        _pending.update { it + payloads }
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
