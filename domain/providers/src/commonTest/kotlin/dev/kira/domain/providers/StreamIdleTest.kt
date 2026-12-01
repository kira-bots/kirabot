package dev.kira.domain.providers

import dev.kira.core.model.KiraError
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** A provider that stops sending mid-reply ends the turn as a network failure instead of streaming forever. */
class StreamIdleTest {
    private val completed = InferenceEvent.Completed(StopReason.END_TURN)

    @Test fun aStreamThatGoesSilentEndsWithANetworkFailureAfterTheIdleTime() = runTest {
        var cancelled = false
        val stalled = flow {
            emit(InferenceEvent.TextDelta("Partial"))
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        }
        val events = stalled.failWhenIdle(idleMillis = 5_000).toList()
        assertEquals(listOf(InferenceEvent.TextDelta("Partial"), InferenceEvent.Failed(KiraError.Network(STREAM_IDLE_DETAIL))), events)
        assertEquals(5_000, currentTime, "it waits the idle time once, after the last event")
        assertTrue(cancelled, "the stalled provider stream is cancelled, which closes its connection")
    }

    @Test fun aSilentStartCountsAsStalledToo() = runTest {
        val events = flow<InferenceEvent> { awaitCancellation() }.failWhenIdle(idleMillis = 5_000).toList()
        assertEquals(listOf<InferenceEvent>(InferenceEvent.Failed(KiraError.Network(STREAM_IDLE_DETAIL))), events)
    }

    @Test fun slowButSteadyEventsPassThroughUntouched() = runTest {
        val steady = flow {
            repeat(4) {
                delay(4_000)
                emit(InferenceEvent.TextDelta("chunk $it "))
            }
            emit(completed)
        }
        val events = steady.failWhenIdle(idleMillis = 5_000).toList()
        assertEquals(List(4) { InferenceEvent.TextDelta("chunk $it ") } + completed, events)
        assertEquals(16_000, currentTime, "the limit is per gap between events, not for the whole reply")
    }

    @Test fun timeTheCollectorSpendsIsNotCountedAsSilence() = runTest {
        val two = flow {
            emit(InferenceEvent.TextDelta("a"))
            emit(completed)
        }
        val seen = mutableListOf<InferenceEvent>()
        two.failWhenIdle(idleMillis = 1_000).collect {
            seen += it
            delay(10_000)
        }
        assertEquals(listOf(InferenceEvent.TextDelta("a"), completed), seen)
    }

    @Test fun aProviderErrorStillReachesTheCollector() = runTest {
        val broken = flow<InferenceEvent> {
            emit(InferenceEvent.TextDelta("a"))
            throw IllegalStateException("boom")
        }
        assertFailsWith<IllegalStateException> { broken.failWhenIdle(idleMillis = 1_000).toList() }
    }
}
