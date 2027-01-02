package dev.kira.platform.audio

import dev.kira.core.common.SimpleLock

/**
 * Thread-safe audio session & engine lifecycle coordinator shared across audio adapters (#102).
 *
 * Serializes `activate` / `deactivate` transitions behind [sessionLock] while keeping buffer-tracking
 * state under [stateLock] (never held across hardware stop/deactivate calls), and tags each activation
 * with a monotonic [epoch] plus a [pendingAcquisitions] ref-count so neither a deferred async teardown
 * nor a concurrent owner stop can tear down the session while another caller is in flight between
 * [ensureActive] and [markCaptureStartedLocked]/[markPlaybackStartedLocked].
 */
internal class AudioSessionLifecycle(
    private val stateLock: SimpleLock,
    private val sessionLock: SimpleLock = SimpleLock(),
    private val onActivate: () -> Boolean,
    private val onBeforeDeactivateLocked: () -> Unit = {},
    private val onDeactivate: () -> Unit,
    private val onScheduleTeardown: (epoch: Long, runTeardown: () -> Unit) -> Unit,
) {
    private var sessionActive = false
    private var sessionEpoch = 0L
    private var pendingAcquisitions = 0

    private val owners = AudioOwners {
        if (pendingAcquisitions > 0) return@AudioOwners
        val releaseEpoch = sessionEpoch
        onScheduleTeardown(releaseEpoch) {
            performTeardownIfIdle(releaseEpoch)
        }
    }

    val isSessionActive: Boolean get() = stateLock.withLock { sessionActive }
    val isIdle: Boolean get() = stateLock.withLock { owners.isIdle && pendingAcquisitions == 0 }
    val isIdleLocked: Boolean get() = owners.isIdle && pendingAcquisitions == 0

    /**
     * Ensures the audio session is active, serialized under [sessionLock]. Returns `true` if active.
     * Increments [pendingAcquisitions] until the caller either acquires capture/playback or rolls back.
     */
    fun ensureActive(onActivatedLocked: () -> Unit = {}): Boolean = sessionLock.withLock {
        val alreadyActive = stateLock.withLock {
            if (sessionActive) {
                sessionEpoch++
                pendingAcquisitions++
                true
            } else {
                false
            }
        }
        if (alreadyActive) return@withLock true
        if (!onActivate()) return@withLock false
        stateLock.withLock {
            sessionActive = true
            sessionEpoch++
            pendingAcquisitions++
            onActivatedLocked()
        }
        true
    }

    fun markCaptureStartedLocked() {
        if (pendingAcquisitions > 0) pendingAcquisitions--
        sessionEpoch++
        owners.captureStarted()
    }

    fun markPlaybackStartedLocked() {
        if (pendingAcquisitions > 0) pendingAcquisitions--
        sessionEpoch++
        owners.playbackStarted()
    }

    fun markCaptureStoppedLocked() {
        owners.captureStopped()
    }

    fun markPlaybackStoppedLocked() {
        owners.playbackStopped()
    }

    /**
     * Marks the underlying session inactive (e.g., after an engine reset) so the next [ensureActive]
     * re-configures it. Caller holds [stateLock].
     */
    fun invalidateSessionLocked() {
        sessionActive = false
        pendingAcquisitions = 0
        sessionEpoch++
    }

    /**
     * Rolls back an active session when a caller activated the session via [ensureActive] but aborted
     * before acquiring a capture or playback owner. No-op if another owner or acquisition is active.
     */
    fun rollbackIfIdle(extraBeforeDeactivateLocked: () -> Unit = {}) {
        val releaseEpoch = stateLock.withLock {
            if (pendingAcquisitions > 0) pendingAcquisitions--
            if (!sessionActive || !owners.isIdle || pendingAcquisitions > 0) null else sessionEpoch
        } ?: return
        onScheduleTeardown(releaseEpoch) {
            performTeardownIfIdle(releaseEpoch, extraBeforeDeactivateLocked)
        }
    }

    fun performTeardownIfIdle(
        expectedEpoch: Long,
        extraBeforeDeactivateLocked: () -> Unit = {},
    ) {
        sessionLock.withLock {
            val shouldDeactivate = stateLock.withLock {
                if (!sessionActive || !owners.isIdle || pendingAcquisitions > 0 || sessionEpoch != expectedEpoch) {
                    false
                } else {
                    onBeforeDeactivateLocked()
                    extraBeforeDeactivateLocked()
                    sessionActive = false
                    true
                }
            }
            if (shouldDeactivate) {
                onDeactivate()
            }
        }
    }
}
