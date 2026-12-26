package dev.kira.app

import dev.kira.app.di.isolatedKira
import dev.kira.core.database.StoreSession
import dev.kira.core.model.KiraError
import dev.kira.security.secrets.SecretStoreException
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.ui.chat.ChatIssue
import dev.kira.ui.settings.BackupFailure
import dev.kira.ui.settings.SettingsStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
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

    private fun platform(secrets: InMemorySecretStore) = testPlatform(directory, secrets)

    private fun assertUserFacing(issue: StoreIssue) {
        // The chat banner shows the ChatIssue copy from the string resources, in both languages.
        val banner = issue.chatIssue()
        for (language in listOf("en", "ar")) {
            val text = localizedText(banner.message, language)
            assertTrue(text.isNotBlank())
            for (internal in listOf("Failed(", "Storage(", "UNAVAILABLE", "secret store", "Exception")) {
                assertFalse(internal in text, "internal text '$internal' in the $banner banner ($language)")
            }
        }
    }

    @Test fun lockedKeychainIsExplainedAndRetryReopensTheSameDataAfterUnlock() = runTest {
        val secrets = InMemorySecretStore()
        val first = isolatedKira(platform(secrets))
        val createdBy = KiraAppController(first.koin, backgroundScope)
        val created = assertNotNull(createdBy.start())
        created.store.spaces.create("Work")
        createdBy.shutdown()
        val sizeBefore = dbFile.length()

        // The keychain is locked (for example a launch before the device's first unlock).
        secrets.failWith = SecretStoreException.Kind.UNAVAILABLE
        val app = isolatedKira(platform(secrets))
        val controller = KiraAppController(app.koin, backgroundScope)
        assertNull(controller.start())
        assertEquals(StoreIssue.UNAVAILABLE, controller.ui.value.storeIssue)
        assertEquals(ChatIssue.STORE_UNAVAILABLE, controller.ui.value.chat.issue, "the banner explains the locked keychain")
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
        assertNull(controller.ui.value.chat.issue)
        assertTrue(controller.ui.value.ready)
        assertEquals(false, assertIs<StoreSession.State.Ready>(app.koin.get<StoreSession>().state.value).created)
        assertTrue(rt.store.spaces.list().any { it.name == "Work" })
        controller.shutdown()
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
        controller.shutdown()
    }

    @Test fun lostKeyIsExplainedAndRetryNeverRecreatesTheStore() = runTest {
        val first = isolatedKira(platform(InMemorySecretStore()))
        val firstLaunch = KiraAppController(first.koin, backgroundScope)
        assertNotNull(firstLaunch.start())
        firstLaunch.shutdown()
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
        assertEquals(StoreIssue.entries.size, StoreIssue.entries.map { it.chatIssue() }.toSet().size, "each issue has its own banner")
        StoreIssue.entries.forEach(::assertUserFacing)
        for (language in listOf("en", "ar")) {
            val texts = StoreIssue.entries.map { localizedText(it.chatIssue().message, language) }
            assertEquals(StoreIssue.entries.size, texts.toSet().size, "each issue has its own $language text")
        }
    }

    /**
     * #128: with the key lost, a backup is restored without the old store opening. A wrong passphrase, a cancelled
     * picker or an unreadable file change nothing; a good passphrase keeps the unreadable store beside a new one.
     */
    @Test fun aLostKeyIsRecoveredFromABackupAndTheUnreadableStoreIsKept() = runTest {
        val passphrase = "correct horse battery"
        val first = isolatedKira(platform(InMemorySecretStore()))
        val firstLaunch = KiraAppController(first.koin, backgroundScope)
        val rt1 = assertNotNull(firstLaunch.start())
        rt1.store.spaces.create("Work")
        assertIs<dev.kira.core.model.Outcome.Success<*>>(rt1.backupVault.export(passphrase))
        val archive = assertIs<dev.kira.core.model.Outcome.Success<ByteArray>>(rt1.backupVault.archive()).value
        firstLaunch.shutdown()
        val original = dbFile.readBytes()

        // The key is gone: a new secret store with no key for the existing file.
        val secrets = InMemorySecretStore()
        val app = isolatedKira(platform(secrets))
        val controller = KiraAppController(app.koin, backgroundScope)
        assertNull(controller.start())
        assertEquals(StoreIssue.KEY_LOST, controller.ui.value.storeIssue)
        controller.openStoreRecovery()
        assertEquals(true, controller.ui.value.storeRecovery?.backupAvailable)

        fun unreadableCopies() = directory.listFiles().orEmpty().filter { "unreadable" in it.name && !it.name.endsWith("-wal") }
        fun assertNothingChanged() {
            assertNull(controller.currentRuntime)
            assertEquals(StoreSession.State.KeyLost, app.koin.get<StoreSession>().state.value)
            assertContentEquals(original, dbFile.readBytes())
            assertTrue(unreadableCopies().isEmpty())
        }

        assertNotNull(controller.recoverFromBackup("wrong passphrase!")).join()
        assertEquals(SettingsStatus.BackupFailed(BackupFailure.WRONG_PASSPHRASE), controller.ui.value.storeRecovery?.status)
        assertNothingChanged()
        assertNotNull(controller.recoverFromBackup(passphrase, open = { FilePickResult.Cancelled })).join()
        assertNull(controller.ui.value.storeRecovery?.status)
        assertNothingChanged()
        assertNotNull(controller.recoverFromBackup(passphrase, open = { FilePickResult.Picked(PickedFile("x", "x", "not a backup".encodeToByteArray())) })).join()
        assertIs<SettingsStatus.BackupFailed>(controller.ui.value.storeRecovery?.status)
        assertNothingChanged()

        // The right passphrase on a picked copy of the archive: a new store holds the backup.
        assertNotNull(controller.recoverFromBackup(passphrase, open = { FilePickResult.Picked(PickedFile("b", "x", archive)) })).join()
        val rt = assertNotNull(controller.currentRuntime)
        assertNull(controller.ui.value.storeIssue)
        assertNull(controller.ui.value.storeRecovery)
        assertIs<SettingsStatus.BackupRestored>(controller.ui.value.settings.status)
        assertTrue(rt.store.spaces.list().any { it.name == "Work" })
        assertTrue(assertIs<StoreSession.State.Ready>(app.koin.get<StoreSession>().state.value).created)
        // The unreadable store is kept, byte for byte, and the device's archive is untouched.
        assertContentEquals(original, unreadableCopies().single().readBytes())
        assertTrue(rt.backupVault.hasBackup())
        controller.shutdown()

        // The new store opens on the next launch with the key Kira just created.
        val again = KiraAppController(isolatedKira(platform(secrets)).koin, backgroundScope)
        assertTrue(assertNotNull(again.start()).store.spaces.list().any { it.name == "Work" })
        again.shutdown()
    }
}
