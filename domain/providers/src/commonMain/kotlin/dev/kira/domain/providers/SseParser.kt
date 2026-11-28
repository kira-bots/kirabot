package dev.kira.domain.providers

import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readUTF8Line
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** One Server-Sent Event frame decoded per the WHATWG SSE specification. */
data class SseEvent(
    val event: String? = null,
    val data: String,
    val id: String? = null,
)

/**
 * Cold incremental SSE parser over a Ktor [ByteReadChannel].
 * Checks coroutine cancellation on every line so cancelling collection tears down the stream promptly.
 */
fun ByteReadChannel.parseSseEvents(): Flow<SseEvent> = flow {
    var eventType: String? = null
    var eventId: String? = null
    val dataLines = mutableListOf<String>()

    suspend fun emitIfReady() {
        if (dataLines.isNotEmpty()) {
            emit(SseEvent(event = eventType, data = dataLines.joinToString("\n"), id = eventId))
            dataLines.clear()
        }
        eventType = null
    }

    while (!isClosedForRead) {
        currentCoroutineContext().ensureActive()
        val line = readUTF8Line() ?: break
        when {
            line.isEmpty() -> emitIfReady()
            line.startsWith(":") -> continue // SSE comment / keep-alive heartbeat
            else -> {
                val colon = line.indexOf(':')
                val field = if (colon == -1) line else line.substring(0, colon)
                val rawValue = if (colon == -1) "" else line.substring(colon + 1)
                val value = if (rawValue.startsWith(" ")) rawValue.substring(1) else rawValue
                when (field) {
                    "event" -> eventType = value
                    "data" -> dataLines += value
                    "id" -> if ('\u0000' !in value) eventId = value
                }
            }
        }
    }
    emitIfReady()
}
