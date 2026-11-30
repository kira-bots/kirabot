package dev.kira.app

import dev.kira.app.di.isolatedKira
import dev.kira.core.common.KiraClock
import dev.kira.core.database.StoreKeyLock
import dev.kira.core.database.StoreSession
import dev.kira.core.secrets.SecretRef
import dev.kira.core.secrets.UserAuthAvailability
import dev.kira.core.testing.FakeUserPresenceVault
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.ui.settings.AppLockFailure
import dev.kira.ui.settings.AppLockSupport
import dev.kira.ui.settings.SettingsStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * App lock end to end through the controller with the real encrypted JVM store (T-R1-SEC-02, AT-SEC-18). The platform
 * prompt is the [FakeUserPresenceVault]; the Android and iOS vaults are exercised on devices and emulators.
 */
class AppLockTest {
    private val directory = Files.createTempDirectory("kira-applock").toFile().apply { deleteOnExit() }
    private val dbFile get() = File(directory, "kira.db")

    @Test fun withAppLockOnTheStoreOpensOnlyAfterTheUserAuthenticates() = runTest {
        val secrets = InMemorySecretStore()
        val vault = FakeUserPresenceVault()

        // First launch: lock off, data created, then the user turns app lock on from Settings.
        val first = isolatedKira(testPlatform(directory, secrets, vault))
        val setup = KiraAppController(first.koin, backgroundScope)
        val rt = assertNotNull(setup.start())
        rt.store.spaces.create("Private")
        setup.refreshAll()
        assertEquals(AppLockSupport.AVAILABLE, setup.ui.value.settings.appLockSupport)
        assertFalse(setup.ui.value.settings.appLockEnabled)

        vault.nextAnswer = FakeUserPresenceVault.Answer.CANCEL
        setup.setAppLockEnabled(true, "Turn on app lock").join()
        assertEquals(SettingsStatus.AppLockUnchanged(AppLockFailure.CANCELLED), setup.ui.value.settings.status)
        assertFalse(setup.ui.value.settings.appLockEnabled)

        vault.nextAnswer = FakeUserPresenceVault.Answer.AUTHENTICATE
        setup.setAppLockEnabled(true, "Turn on app lock").join()
        assertEquals(SettingsStatus.AppLockChanged(true), setup.ui.value.settings.status)
        assertTrue(setup.ui.value.settings.appLockEnabled)
        assertNull(secrets.get(SecretRef.STORE_KEY), "the store key left the plain secret store")
        first.koin.get<StoreSession>().close()
        val sizeBefore = dbFile.length()

        // Next launch: the store stays sealed and the lock screen shows, without any prompt yet.
        val app = isolatedKira(testPlatform(directory, secrets, vault))
        val controller = KiraAppController(app.koin, backgroundScope)
        val promptsBefore = vault.prompts
        assertNull(controller.start())
        assertTrue(controller.ui.value.locked)
        assertFalse(controller.ui.value.ready)
        assertNull(controller.ui.value.storeIssue, "a locked store is not a store problem")
        assertEquals(promptsBefore, vault.prompts)

        // A dismissed prompt keeps it locked without an error; a failed one says so.
        vault.nextAnswer = FakeUserPresenceVault.Answer.CANCEL
        controller.unlockApp("Unlock Kira").join()
        assertNull(controller.currentRuntime)
        assertTrue(controller.ui.value.locked)
        assertFalse(controller.ui.value.unlockFailed)
        vault.nextAnswer = FakeUserPresenceVault.Answer.FAIL
        controller.unlockApp("Unlock Kira").join()
        assertTrue(controller.ui.value.locked)
        assertTrue(controller.ui.value.unlockFailed)
        assertEquals(sizeBefore, dbFile.length(), "failed unlocks never touch the store")

        // The user authenticates: the same store opens with its data.
        vault.nextAnswer = FakeUserPresenceVault.Answer.AUTHENTICATE
        controller.unlockApp("Unlock Kira").join()
        withTimeout(30_000) { controller.ui.first { it.ready } }
        val unlocked = assertNotNull(controller.currentRuntime)
        assertFalse(controller.ui.value.locked)
        assertFalse(controller.ui.value.unlockFailed)
        assertTrue(unlocked.store.spaces.list().any { it.name == "Private" })
        assertEquals("Unlock Kira", vault.reasons.last())

        // Turning it off needs the user too, and puts the key back.
        vault.nextAnswer = FakeUserPresenceVault.Answer.AUTHENTICATE
        controller.setAppLockEnabled(false, "Turn off app lock").join()
        assertEquals(SettingsStatus.AppLockChanged(false), controller.ui.value.settings.status)
        assertFalse(app.koin.get<StoreKeyLock>().isOn())
        assertNotNull(secrets.get(SecretRef.STORE_KEY))
        app.koin.get<StoreSession>().close()
    }

    @Test fun backgroundPastTheTimeoutLocksAgainAndOnlyTheUserUnlocks() = runTest {
        var now = 1_000_000L
        val vault = FakeUserPresenceVault()
        val app = isolatedKira(testPlatform(directory, InMemorySecretStore(), vault, clock = KiraClock { now }))
        val controller = KiraAppController(app.koin, backgroundScope)
        assertNotNull(controller.start())
        controller.setAppLockEnabled(true, "Turn on app lock").join()
        assertFalse(controller.ui.value.locked, "turning the lock on does not lock the open app at once")

        // A short trip to the background stays unlocked.
        controller.onAppBackgrounded()
        now += 10_000
        controller.onAppForegrounded()
        assertFalse(controller.ui.value.locked)

        // Past the timeout the gate closes and only a verified prompt lifts it.
        controller.onAppBackgrounded()
        now += 61_000
        controller.onAppForegrounded()
        withTimeout(10_000) { controller.ui.first { it.locked } }
        vault.nextAnswer = FakeUserPresenceVault.Answer.FAIL
        controller.unlockApp("Unlock Kira").join()
        assertTrue(controller.ui.value.locked)
        assertTrue(controller.ui.value.unlockFailed)
        vault.nextAnswer = FakeUserPresenceVault.Answer.AUTHENTICATE
        controller.unlockApp("Unlock Kira").join()
        withTimeout(10_000) { controller.ui.first { !it.locked } }
        assertFalse(controller.ui.value.unlockFailed)
        app.koin.get<StoreSession>().close()
    }

    @Test fun platformsWithoutAPromptHideTheSwitchAndDevicesWithoutAScreenLockExplainIt() = runTest {
        val unsupported = isolatedKira(testPlatform(directory, InMemorySecretStore()))
        val plain = KiraAppController(unsupported.koin, backgroundScope)
        assertNotNull(plain.start())
        plain.refreshAll()
        assertEquals(AppLockSupport.UNSUPPORTED, plain.ui.value.settings.appLockSupport)
        plain.setAppLockEnabled(true, "Turn on app lock").join()
        assertFalse(plain.ui.value.settings.appLockEnabled, "no prompt, no lock: nothing claims an authentication")
        unsupported.koin.get<StoreSession>().close()

        val other = Files.createTempDirectory("kira-applock-nolock").toFile().apply { deleteOnExit() }
        val vault = FakeUserPresenceVault(availabilityValue = UserAuthAvailability.NO_DEVICE_CREDENTIAL)
        val app = isolatedKira(testPlatform(other, InMemorySecretStore(), vault))
        val controller = KiraAppController(app.koin, backgroundScope)
        assertNotNull(controller.start())
        controller.refreshAll()
        assertEquals(AppLockSupport.NEEDS_SCREEN_LOCK, controller.ui.value.settings.appLockSupport)
        controller.setAppLockEnabled(true, "Turn on app lock").join()
        assertEquals(SettingsStatus.AppLockUnchanged(AppLockFailure.NEEDS_SCREEN_LOCK), controller.ui.value.settings.status)
        assertFalse(controller.ui.value.settings.appLockEnabled)
        app.koin.get<StoreSession>().close()
    }
}
