package dev.kira.platform.audio

/**
 * Tracks whether capture or playback is using the audio hardware, and calls [release] once when the last of them
 * stops (#102): the platform then stops its engine and gives the audio session back, instead of holding both for
 * as long as the app runs. Barge-in stops playback while capture continues, so it does not release anything.
 * Not thread-safe: callers hold their own lock.
 */
internal class AudioOwners(private val release: () -> Unit) {
    private var capturing = false
    private var playing = false
    private var acquired = false

    val isIdle: Boolean get() = !capturing && !playing

    fun captureStarted() {
        capturing = true
        acquired = true
    }

    fun playbackStarted() {
        playing = true
        acquired = true
    }

    fun captureStopped() {
        capturing = false
        releaseIfIdle()
    }

    fun playbackStopped() {
        playing = false
        releaseIfIdle()
    }

    private fun releaseIfIdle() {
        if (acquired && !capturing && !playing) {
            acquired = false
            release()
        }
    }
}
