package dev.kira.ui.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SettingsScreenStateTest {
    @Test fun settingsStateTracksThemeLockQuietHoursAndEgressLog() {
        val state = SettingsScreenState(
            appVersion = "0.1.0",
            darkTheme = true,
            appLockEnabled = true,
            quietHoursEnabled = true,
            egressLog = listOf(EgressRowUi("https://api.openai.com", "PROVIDER", "ALLOWED", 200)),
            status = SettingsStatus.DiagnosticsReady(120),
        )
        assertTrue(state.appLockEnabled)
        assertTrue(state.quietHoursEnabled)
        assertEquals(200, state.egressLog.single().status)
    }
}
