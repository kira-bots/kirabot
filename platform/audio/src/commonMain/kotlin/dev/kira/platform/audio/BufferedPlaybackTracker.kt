package dev.kira.platform.audio

/**
 * Tracks queued versus actually played audio duration for buffered players such as iOS's
 * `AVAudioPlayerNode` (#114).
 *
 * - Each scheduled buffer receives the current [generation] token so completion callbacks triggered by
 *   `stop()` for discarded buffers are ignored.
 * - When a new burst starts after all prior buffers finished (`inFlightBuffers == 0`), [onScheduled]
 *   returns `resetNodeClock = true` so the player resets its sample clock instead of counting silence
 *   between turns as played audio.
 * - [playedMillis] combines completed-buffer duration with the active burst's rendered sample clock,
 *   clamped to the total scheduled duration.
 *
 * Not thread-safe: callers hold their own lock.
 */
internal class BufferedPlaybackTracker {
    data class Scheduled(val generation: Long, val resetNodeClock: Boolean)

    private var generation: Long = 0L
    private var inFlightBuffers: Int = 0
    private var scheduledMillis: Long = 0L
    private var completedMillis: Long = 0L
    private var segmentStartCompletedMillis: Long = 0L

    val isIdle: Boolean get() = inFlightBuffers == 0

    fun onScheduled(durationMillis: Long): Scheduled {
        val dur = durationMillis.coerceAtLeast(0L)
        val resetNodeClock = inFlightBuffers == 0
        if (resetNodeClock) {
            segmentStartCompletedMillis = completedMillis
        }
        inFlightBuffers++
        scheduledMillis += dur
        return Scheduled(generation = generation, resetNodeClock = resetNodeClock)
    }

    fun onBufferCompleted(bufferGeneration: Long, durationMillis: Long) {
        if (bufferGeneration != generation) return
        val dur = durationMillis.coerceAtLeast(0L)
        inFlightBuffers = (inFlightBuffers - 1).coerceAtLeast(0)
        completedMillis = (completedMillis + dur).coerceAtMost(scheduledMillis)
    }

    fun playedMillis(activeSegmentRenderedMillis: Long?): Long {
        if (inFlightBuffers == 0 || activeSegmentRenderedMillis == null) {
            return completedMillis.coerceIn(0L, scheduledMillis)
        }
        val fromClock = segmentStartCompletedMillis + activeSegmentRenderedMillis.coerceAtLeast(0L)
        return maxOf(completedMillis, fromClock).coerceIn(0L, scheduledMillis)
    }

    fun onStopped() {
        generation++
        inFlightBuffers = 0
        scheduledMillis = 0L
        completedMillis = 0L
        segmentStartCompletedMillis = 0L
    }
}
