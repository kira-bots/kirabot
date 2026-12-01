package dev.kira.domain.providers

import dev.kira.core.model.KiraError
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.produce
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull

/**
 * How long a reply stream may go without a single event before Kira treats the provider as stalled: long enough for a
 * reasoning model to think before its first token, short enough that a hung connection does not spin forever.
 */
const val STREAM_IDLE_MILLIS: Long = 180_000

/** [KiraError.Network] detail for a stream that stopped sending events. */
const val STREAM_IDLE_DETAIL = "stream_idle"

/**
 * Passes the stream through, and ends it with [InferenceEvent.Failed] ([KiraError.Network], [STREAM_IDLE_DETAIL]) when
 * no event arrives for [idleMillis]. Streaming requests carry no socket timeout (the same client holds live-voice
 * WebSockets open, issue #24), so before 2026-12-01 a provider that accepted a turn and then sent nothing left the
 * reply streaming until the user pressed Stop, with no error and no Retry. Time the collector spends handling an
 * event is not counted, so slow storage writes never look like a stalled provider.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun Flow<InferenceEvent>.failWhenIdle(idleMillis: Long = STREAM_IDLE_MILLIS): Flow<InferenceEvent> {
    val upstream = this
    return flow {
        coroutineScope {
            val events = produce { upstream.collect { send(it) } }
            while (true) {
                val next = withTimeoutOrNull(idleMillis) { events.receiveCatching() }
                if (next == null) {
                    events.cancel()
                    emit(InferenceEvent.Failed(KiraError.Network(STREAM_IDLE_DETAIL)))
                    break
                }
                if (next.isClosed) {
                    next.exceptionOrNull()?.let { throw it }
                    break
                }
                emit(next.getOrThrow())
            }
        }
    }
}
