package dev.kira.ui.voice

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VoiceScreenStateTest {
    @Test fun voiceStateReflectsIdleActiveAndSoftCap() {
        val idle = VoiceScreenState()
        assertFalse(idle.active)
        assertEquals("$0.00", idle.costFormatted)

        val live = idle.copy(sessionState = "Listening", active = true, micActive = true, costFormatted = "$1.05", softCapWarned = true)
        assertTrue(live.active)
        assertTrue(live.softCapWarned)
    }
}
