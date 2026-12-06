package dev.kira.platform.audio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BufferedPlaybackTrackerTest {
    @Test fun reportsConsumedSubsetAndIgnoresDiscardedCompletionsAfterStop() {
        val tracker = BufferedPlaybackTracker()
        val first = tracker.onScheduled(1_000L)
        assertTrue(first.resetNodeClock)
        assertEquals(100L, tracker.playedMillis(activeSegmentRenderedMillis = 100L))
        assertEquals(0L, tracker.playedMillis(activeSegmentRenderedMillis = null))

        // Barge-in stops playback; the discarded buffer's completion callback fires afterwards and must be ignored.
        tracker.onStopped()
        tracker.onBufferCompleted(first.generation, 1_000L)
        assertEquals(0L, tracker.playedMillis(activeSegmentRenderedMillis = 500L))
    }

    @Test fun doesNotCountSilenceBetweenBurstsAsPlayedAudio() {
        val tracker = BufferedPlaybackTracker()
        val first = tracker.onScheduled(500L)
        assertTrue(first.resetNodeClock)
        tracker.onBufferCompleted(first.generation, 500L)

        // Three seconds of silence while idle must not advance playedMillis beyond the completed 500 ms.
        assertEquals(500L, tracker.playedMillis(activeSegmentRenderedMillis = 3_500L))

        // Next burst requests a node-clock reset and starts measuring from 500 ms.
        val second = tracker.onScheduled(1_000L)
        assertTrue(second.resetNodeClock)
        assertEquals(600L, tracker.playedMillis(activeSegmentRenderedMillis = 100L))

        // Queuing a third buffer while the second is still playing does not reset the node clock.
        val third = tracker.onScheduled(400L)
        assertFalse(third.resetNodeClock)
        assertEquals(600L, tracker.playedMillis(activeSegmentRenderedMillis = 100L))
        assertEquals(1_900L, tracker.playedMillis(activeSegmentRenderedMillis = 5_000L), "clamped to total scheduled")
    }
}
