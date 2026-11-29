package dev.kira.app

import dev.kira.app.di.PlatformServices
import dev.kira.app.di.isolatedKira
import dev.kira.core.database.FileBlobStorage
import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.StoreSession
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.secrets.SecretStoreException
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.notifications.BackgroundJobKind
import dev.kira.domain.notifications.BackgroundSchedulerPort
import dev.kira.domain.notifications.CalendarPort
import dev.kira.domain.notifications.LocalNotifierPort
import dev.kira.domain.notifications.NotificationPermissionState
import dev.kira.domain.notifications.ScheduledOsNotification
import dev.kira.domain.voice.AudioIOPort
import dev.kira.domain.voice.AudioRoute
import dev.kira.domain.voice.PcmFrame
import dev.kira.ui.designsystem.i18n.KiraStrings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Store-open failures are explained without internal text, Retry and resume reopen the store, and recovery never
 * resets or re-keys existing data (Issue #37).
 */
class StoreRecoveryTest {
    private val directory = Files.createTempDirectory("kira-recovery").toFile().apply { deleteOnExit() }
    private val dbFile get() = File(directory, "kira.db")

    private fun platform(secrets: InMemorySecretStore) = PlatformServices(
        driverFactory = JvmEncryptedDriverFactory(directory),
        secrets = secrets,
        blobs = FileBlobStorage(File(directory, "blobs")),
        notifier = object : LocalNotifierPort {
            override suspend fun permissionState() = NotificationPermissionState.GRANTED
            override suspend fun replaceScheduled(items: List<ScheduledOsNotification>) = Outcome.Success(items.size)
            override suspend fun cancelAll() {}
        },
        backgroundScheduler = object : BackgroundSchedulerPort {
            override suspend fun schedulePeriodic(kind: BackgroundJobKind, intervalMinutes: Long) = Outcome.Success(Unit)
            override suspend fun cancel(kind: BackgroundJobKind) {}
        },
        calendar = object : CalendarPort {
            override val isSupported = false
            override suspend fun readEvents(fromEpochMillis: Long, toEpochMillis: Long) =
                Outcome.Failure(KiraError.Policy("unsupported"))
        },
        audio = object : AudioIOPort {
            override val route = MutableStateFlow(AudioRoute.SYSTEM_DEFAULT)
            override val micActive = MutableStateFlow(false)
            override fun startCapture(sampleRateHz: Int) = emptyFlow<PcmFrame>()
            override suspend fun playPcm(frame: PcmFrame) {}
            override fun stopPlaybackNow() {}
            override fun stopCapture() {}
        },
        appVersion = "test",
    )

    private fun assertUserFacing(issue: StoreIssue) {
        for (strings in listOf(KiraStrings.English, KiraStrings.Arabic)) {
            val text = issue.message(strings)
            assertTrue(text.isNotBlank())
            for (internal in listOf("Failed(", "Storage(", "UNAVAILABLE", "secret store", "Exception")) {
                assertFalse(internal in text, "internal text '$internal' in the $issue message")
            }
        }
    }

    @Test fun lockedKeychainIsExplainedAndRetryReopensTheSameDataAfterUnlock() = runTest {
        val secrets = InMemorySecretStore()
        val first = isolatedKira(platform(secrets))
        val created = assertNotNull(KiraAppController(first.koin, backgroundScope).start())
        created.store.spaces.create("Work")
        first.koin.get<StoreSession>().close()
        val sizeBefore = dbFile.length()

        // The keychain is locked (for example a launch before the device's first unlock).
        secrets.failWith = SecretStoreException.Kind.UNAVAILABLE
        val app = isolatedKira(platform(secrets))
        val controller = KiraAppController(app.koin, backgroundScope)
        assertNull(controller.start())
        assertEquals(StoreIssue.UNAVAILABLE, controller.ui.value.storeIssue)
        assertNull(controller.ui.value.chat.errorBanner, "no raw store status may reach the chat banner")
        assertFalse(controller.ui.value.ready)
        assertUserFacing(StoreIssue.UNAVAILABLE)
        val failed = assertIs<StoreSession.State.Failed>(app.koin.get<StoreSession>().state.value)
        assertEquals(SecretStoreException.Kind.UNAVAILABLE, failed.secretKind)

        // Retry while still locked: still explained, nothing touched.
        controller.retryStart().join()
        assertNull(controller.currentRuntime)
        assertEquals(StoreIssue.UNAVAILABLE, controller.ui.value.storeIssue)
        assertTrue(dbFile.exists())
        assertEquals(sizeBefore, dbFile.length())

        // After unlock, Retry opens the existing store: same data, not a new or reset one.
        secrets.failWith = null
        controller.retryStart().join()
        val rt = assertNotNull(controller.currentRuntime)
        assertNull(controller.ui.value.storeIssue)
        assertTrue(controller.ui.value.ready)
        assertEquals(false, assertIs<StoreSession.State.Ready>(app.koin.get<StoreSession>().state.value).created)
        assertTrue(rt.store.spaces.list().any { it.name == "Work" })
        app.koin.get<StoreSession>().close()
    }

    @Test fun resumeRetriesAFailedOpenAndConcurrentRetriesBuildOneRuntime() = runTest {
        val secrets = InMemorySecretStore().apply { failWith = SecretStoreException.Kind.UNAVAILABLE }
        val app = isolatedKira(platform(secrets))
        val controller = KiraAppController(app.koin, backgroundScope)
        assertNull(controller.start())
        assertEquals(StoreIssue.UNAVAILABLE, controller.ui.value.storeIssue)
        // A failed first-run open creates no store file without its key.
        assertFalse(dbFile.exists())

        // The keychain becomes available; a resume and several Retry taps race. Opens are serialized, so exactly
        // one runtime is built and every later call returns it.
        secrets.failWith = null
        controller.onAppResumed()
        List(5) { controller.retryStart() }.joinAll()
        withTimeout(30_000) { controller.ui.first { it.ready } }
        val rt = assertNotNull(controller.currentRuntime)
        assertNull(controller.ui.value.storeIssue)
        assertTrue(dbFile.exists())

        controller.onAppResumed()
        assertSame(rt, controller.start())
        assertSame(rt, controller.currentRuntime)
        app.koin.get<StoreSession>().close()
    }

    @Test fun lostKeyIsExplainedAndRetryNeverRecreatesTheStore() = runTest {
        val first = isolatedKira(platform(InMemorySecretStore()))
        assertNotNull(KiraAppController(first.koin, backgroundScope).start())
        first.koin.get<StoreSession>().close()
        val sizeBefore = dbFile.length()

        val app = isolatedKira(platform(InMemorySecretStore()))
        val controller = KiraAppController(app.koin, backgroundScope)
        assertNull(controller.start())
        assertEquals(StoreIssue.KEY_LOST, controller.ui.value.storeIssue)
        assertUserFacing(StoreIssue.KEY_LOST)

        controller.retryStart().join()
        controller.onAppResumed()
        controller.retryStart().join()
        assertNull(controller.currentRuntime)
        assertEquals(StoreIssue.KEY_LOST, controller.ui.value.storeIssue)
        assertEquals(StoreSession.State.KeyLost, app.koin.get<StoreSession>().state.value)
        assertEquals(sizeBefore, dbFile.length())
    }

    @Test fun everyOpenFailureMapsToLocalizedCopy() {
        val cases = mapOf(
            StoreSession.State.KeyLost to StoreIssue.KEY_LOST,
            StoreSession.State.NewerSchema(found = 9, supported = 3) to StoreIssue.NEWER_VERSION,
            StoreSession.State.MigrationFailed(from = 2, to = 3, restored = true) to StoreIssue.UPGRADE_FAILED,
            StoreSession.State.Failed(KiraError.Storage("secret store: UNAVAILABLE"), SecretStoreException.Kind.UNAVAILABLE) to StoreIssue.UNAVAILABLE,
            StoreSession.State.Failed(KiraError.Storage("secret store: INVALIDATED"), SecretStoreException.Kind.INVALIDATED) to StoreIssue.KEY_LOST,
            StoreSession.State.Failed(KiraError.Storage("secret store: CORRUPTED"), SecretStoreException.Kind.CORRUPTED) to StoreIssue.KEY_UNREADABLE,
            StoreSession.State.Failed(KiraError.Storage("secret store: PLATFORM"), SecretStoreException.Kind.PLATFORM) to StoreIssue.FAILED,
            StoreSession.State.Failed(KiraError.Storage("cipher unavailable")) to StoreIssue.FAILED,
        )
        for ((state, issue) in cases) assertEquals(issue, StoreIssue.from(state), "for $state")
        StoreIssue.entries.forEach(::assertUserFacing)
        for (strings in listOf(KiraStrings.English, KiraStrings.Arabic)) {
            assertEquals(StoreIssue.entries.size, StoreIssue.entries.map { it.message(strings) }.toSet().size)
        }
    }
}
