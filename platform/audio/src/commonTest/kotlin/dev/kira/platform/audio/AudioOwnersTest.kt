package dev.kira.platform.audio

import kotlin.test.Test
import kotlin.test.assertEquals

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
}
