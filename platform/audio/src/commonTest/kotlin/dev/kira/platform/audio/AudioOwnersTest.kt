package dev.kira.platform.audio

import dev.kira.core.common.SimpleLock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AudioOwnersTest {
    /** #102: the audio hardware is released when the last user stops, once, and not on barge-in. */
    @Test fun releasesOnceWhenTheLastUserStops() {
        var releases = 0
        val owners = AudioOwners { releases++ }

        owners.captureStarted()
        owners.playbackStarted()
        owners.playbackStopped() // barge-in: the microphone is still listening
        assertEquals(0, releases)
        owners.captureStopped() // the voice session ends
        assertEquals(1, releases)
        owners.captureStopped()
        owners.playbackStopped()
        assertEquals(1, releases, "stopping again releases nothing more")

        owners.playbackStarted() // a voice message plays back on its own
        owners.playbackStopped()
        assertEquals(2, releases)
    }

    /** #102: capture teardown preserves active playback; final owner stops engine and deactivates once. */
    @Test fun lifecyclePreservesActivePlaybackAndDeactivatesOnceOnFinalOwner() {
        val lock = SimpleLock()
        var activates = 0
        var deactivates = 0
        var observerInstalls = 0
        var observerRemovals = 0
        val pendingTeardowns = mutableListOf<() -> Unit>()

        val lifecycle = AudioSessionLifecycle(
            stateLock = lock,
            onActivate = { activates++; true },
            onBeforeDeactivateLocked = { observerRemovals++ },
            onDeactivate = { deactivates++ },
            onScheduleTeardown = { _, run -> pendingTeardowns += run },
        )

        assertTrue(lifecycle.ensureActive { observerInstalls++ })
        lock.withLock {
            lifecycle.markCaptureStartedLocked()
            lifecycle.markPlaybackStartedLocked()
        }
        // Capture stops while playback is still draining: no teardown yet.
        lock.withLock { lifecycle.markCaptureStoppedLocked() }
        assertTrue(pendingTeardowns.isEmpty())
        assertTrue(lifecycle.isSessionActive)
        assertEquals(0, deactivates)

        // Playback finishes: exactly one teardown scheduled and executed.
        lock.withLock { lifecycle.markPlaybackStoppedLocked() }
        assertEquals(1, pendingTeardowns.size)
        pendingTeardowns.removeFirst().invoke()

        assertFalse(lifecycle.isSessionActive)
        assertEquals(1, activates)
        assertEquals(1, deactivates)
        assertEquals(1, observerInstalls)
        assertEquals(1, observerRemovals)

        // Repeated stop calls are idempotent.
        lock.withLock {
            lifecycle.markCaptureStoppedLocked()
            lifecycle.markPlaybackStoppedLocked()
        }
        assertTrue(pendingTeardowns.isEmpty())
        assertEquals(1, deactivates)
    }

    /** #102: rapid stop -> immediate restart before deferred teardown runs must not deactivate the new session. */
    @Test fun staleDeferredTeardownDoesNotDeactivateRestartedSession() {
        val lock = SimpleLock()
        var activates = 0
        var deactivates = 0
        val pendingTeardowns = mutableListOf<() -> Unit>()

        val lifecycle = AudioSessionLifecycle(
            stateLock = lock,
            onActivate = { activates++; true },
            onDeactivate = { deactivates++ },
            onScheduleTeardown = { _, run -> pendingTeardowns += run },
        )

        assertTrue(lifecycle.ensureActive())
        lock.withLock { lifecycle.markCaptureStartedLocked() }
        lock.withLock { lifecycle.markCaptureStoppedLocked() }
        assertEquals(1, pendingTeardowns.size)

        // Caller immediately starts playback BEFORE the async teardown executes.
        assertTrue(lifecycle.ensureActive())
        lock.withLock { lifecycle.markPlaybackStartedLocked() }

        // Now the stale teardown from capture-stop finally runs on completionQueue.
        pendingTeardowns.removeFirst().invoke()
        assertTrue(lifecycle.isSessionActive, "stale teardown must not deactivate active playback session")
        assertEquals(0, deactivates)

        // Stopping playback now cleanly tears down once.
        lock.withLock { lifecycle.markPlaybackStoppedLocked() }
        assertEquals(1, pendingTeardowns.size)
        pendingTeardowns.removeFirst().invoke()
        assertFalse(lifecycle.isSessionActive)
        assertEquals(1, deactivates)
    }

    /** #102: early failure after ensureActive() rolls back session & observers when idle, but spares active owners. */
    @Test fun rollbackIfIdleCleansUpEarlyFailureWithoutDisturbingActiveOwner() {
        val lock = SimpleLock()
        var deactivates = 0
        var observerRemovals = 0
        val pendingTeardowns = mutableListOf<() -> Unit>()

        val lifecycle = AudioSessionLifecycle(
            stateLock = lock,
            onActivate = { true },
            onBeforeDeactivateLocked = { observerRemovals++ },
            onDeactivate = { deactivates++ },
            onScheduleTeardown = { _, run -> pendingTeardowns += run },
        )

        // Case 1: idle caller activates, then aborts before acquiring capture/playback.
        assertTrue(lifecycle.ensureActive())
        lifecycle.rollbackIfIdle()
        assertEquals(1, pendingTeardowns.size)
        pendingTeardowns.removeFirst().invoke()
        assertFalse(lifecycle.isSessionActive)
        assertEquals(1, deactivates)
        assertEquals(1, observerRemovals)

        // Case 2: capture is active, playback fails early and calls rollbackIfIdle -> must NOT deactivate.
        assertTrue(lifecycle.ensureActive())
        lock.withLock { lifecycle.markCaptureStartedLocked() }
        lifecycle.rollbackIfIdle()
        assertTrue(pendingTeardowns.isEmpty())
        assertTrue(lifecycle.isSessionActive)
        assertEquals(1, deactivates)
    }

    /** Rapid stop -> ensureActive() while sessionActive is still true must invalidate stale teardown BEFORE markStarted. */
    @Test fun ensureActiveIncrementsEpochWhenAlreadyActiveInvalidatingStaleTeardown() {
        val lock = SimpleLock()
        var activates = 0
        var deactivates = 0
        val pendingTeardowns = mutableListOf<() -> Unit>()

        val lifecycle = AudioSessionLifecycle(
            stateLock = lock,
            onActivate = { activates++; true },
            onDeactivate = { deactivates++ },
            onScheduleTeardown = { _, run -> pendingTeardowns += run },
        )

        // Start and stop capture -> queues deferred teardown for the current epoch.
        assertTrue(lifecycle.ensureActive())
        lock.withLock { lifecycle.markCaptureStartedLocked() }
        lock.withLock { lifecycle.markCaptureStoppedLocked() }
        assertEquals(1, pendingTeardowns.size)
        assertTrue(lifecycle.isSessionActive)

        // Restart calls ensureActive() while sessionActive is STILL true, BEFORE acquiring capture/playback owner.
        assertTrue(lifecycle.ensureActive())
        assertEquals(1, activates)

        // Stale teardown from the previous stop now fires during the window before markPlaybackStartedLocked().
        pendingTeardowns.removeFirst().invoke()
        assertTrue(lifecycle.isSessionActive, "stale teardown must be invalidated immediately by ensureActive() epoch bump")
        assertEquals(0, deactivates)

        // If the restarted caller then aborts cleanly via rollbackIfIdle(), the new epoch tears down once.
        lifecycle.rollbackIfIdle()
        assertEquals(1, pendingTeardowns.size)
        pendingTeardowns.removeFirst().invoke()
        assertFalse(lifecycle.isSessionActive)
        assertEquals(1, deactivates)
    }
}
