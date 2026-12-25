package dev.kira.platform.audio

import dev.kira.core.common.SimpleLock

/**
 * Thread-safe audio session & engine lifecycle coordinator shared across audio adapters (#102).
 *
 * Serializes `activate` / `deactivate` transitions behind [sessionLock] while keeping buffer-tracking
 * state under [stateLock] (never held across hardware stop/deactivate calls), and tags each activation
 * with a monotonic [epoch] so a deferred async teardown scheduled before a rapid restart is safely
 * ignored rather than tearing down the newly active session.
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

    private val owners = AudioOwners {
        val releaseEpoch = sessionEpoch
        onScheduleTeardown(releaseEpoch) {
            performTeardownIfIdle(releaseEpoch)
        }
    }

    val isSessionActive: Boolean get() = stateLock.withLock { sessionActive }
    val isIdle: Boolean get() = stateLock.withLock { owners.isIdle }
    val isIdleLocked: Boolean get() = owners.isIdle

    /**
     * Ensures the audio session is active, serialized under [sessionLock]. Returns `true` if active.
     */
    fun ensureActive(onActivatedLocked: () -> Unit = {}): Boolean = sessionLock.withLock {
        val alreadyActive = stateLock.withLock {
            if (sessionActive) {
                sessionEpoch++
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
            onActivatedLocked()
        }
        true
    }

    fun markCaptureStartedLocked() {
        sessionEpoch++
        owners.captureStarted()
    }

    fun markPlaybackStartedLocked() {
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
        sessionEpoch++
    }

    /**
     * Rolls back an active session when a caller activated the session via [ensureActive] but aborted
     * before acquiring a capture or playback owner. No-op if another owner is currently active.
     */
    fun rollbackIfIdle(extraBeforeDeactivateLocked: () -> Unit = {}) {
        val releaseEpoch = stateLock.withLock {
            if (!sessionActive || !owners.isIdle) null else sessionEpoch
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
                if (!sessionActive || !owners.isIdle || sessionEpoch != expectedEpoch) {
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
