package dev.kira.ui.designsystem.i18n

import dev.kira.ui.designsystem.security.AppLockController
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KiraStringsAndLockTest {
    @Test fun languagesDeclareTheirDirection() {
        assertTrue(KiraLanguage.AR.isRtl)
        assertFalse(KiraLanguage.EN.isRtl)
        assertEquals(listOf("en", "ar"), KiraLanguage.entries.map { it.tag })
    }

    @Test fun appLockLocksAfterTimeoutAndUnlocksViaAuthenticator() = runTest {
        var now = 1_000L
        val lock = AppLockController(enabled = true, timeoutMillis = 30_000L, nowMillis = { now })
        assertTrue(lock.locked.value)
        assertFalse(lock.unlock({ false }))
        assertTrue(lock.locked.value)
        assertTrue(lock.unlock({ true }))
        assertFalse(lock.locked.value)

        // Short background (< 30s) stays unlocked
        lock.onBackground()
        now += 10_000L
        lock.onForeground()
        assertFalse(lock.locked.value)

        // Long background (>= 30s) re-locks
        lock.onBackground()
        now += 45_000L
        lock.onForeground()
        assertTrue(lock.locked.value)
    }
}
