package dev.kira.ui.designsystem.components

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The idle voice orb is static, so it must not keep an infinite animation (and a new frame every vsync) running. */
class VoiceVisualizerMotionTest {
    @Test fun onlyAnActiveSessionAnimatesTheOrb() {
        assertTrue(voiceVisualizerAnimates(active = true, reducedMotion = false))
        assertFalse(voiceVisualizerAnimates(active = false, reducedMotion = false), "idle draws constants only")
        assertFalse(voiceVisualizerAnimates(active = true, reducedMotion = true), "reduced motion stands still")
        assertFalse(voiceVisualizerAnimates(active = false, reducedMotion = true))
    }
}
