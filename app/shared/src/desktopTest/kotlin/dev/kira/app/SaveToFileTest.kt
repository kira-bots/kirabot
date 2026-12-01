package dev.kira.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import dev.kira.app.di.isolatedKira
import dev.kira.core.model.SpaceId
import dev.kira.core.model.Outcome
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.ui.chat.ChatActions
import dev.kira.ui.chat.ChatActionsSheet
import dev.kira.ui.chat.ChatExportUi
import dev.kira.ui.chat.ChatOrganizeUi
import dev.kira.ui.designsystem.files.FileSaveOutcome
import dev.kira.ui.designsystem.files.FileSaver
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.chat_actions_save_failed
import dev.kira.ui.designsystem.resources.chat_actions_saved
import dev.kira.ui.designsystem.theme.KiraTheme
import dev.kira.ui.settings.BackupFailure
import dev.kira.ui.settings.SettingsStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Chat exports and the encrypted backup saved to a file the user picks, and a backup file restored on another
 * device (C-11, AT-BACKUP-01). The host's dialogs are replaced by recording savers and pickers; that the platform
 * dialogs themselves write the file is a device check.
 */
@OptIn(ExperimentalTestApi::class)
class SaveToFileTest {
    private val firstDevice: File = Files.createTempDirectory("kira-save-a").toFile()
    private val secondDevice: File = Files.createTempDirectory("kira-save-b").toFile()

    @AfterTest fun cleanUp() {
        firstDevice.deleteRecursively()
        secondDevice.deleteRecursively()
    }

    /** Waits for the backup action that was just started and returns its result line. */
    private suspend fun settled(app: KiraAppController): SettingsStatus? =
        app.ui.first { !it.settings.backupBusy }.settings.status

    @Test fun aBackupSavedToAFileRestoresOnAnotherDeviceAndAWrongPassphraseChangesNothing() = runTest {
        val a = KiraAppController(isolatedKira(testPlatform(firstDevice, InMemorySecretStore())).koin, backgroundScope)
        val b = KiraAppController(isolatedKira(testPlatform(secondDevice, InMemorySecretStore())).koin, backgroundScope)
        try {
            val rtA = assertNotNull(a.start())
            rtA.store.memories.create(
                spaceId = rtA.store.spaces.list().first().id,
                scope = "space",
                type = "fact",
                subject = "user",
                predicate = "home_city",
                valueText = "Cairo",
                displayText = "Lives in Cairo.",
            )

            // No backup yet: the dialog never opens and the reason is shown.
            var dialogs = 0
            a.saveBackupToFile(FileSaver { _, _, _ -> dialogs++; FileSaveOutcome.SAVED })
            assertEquals(SettingsStatus.BackupFailed(BackupFailure.NO_BACKUP), settled(a))
            assertEquals(0, dialogs)

            a.exportEncryptedBackup(PASSPHRASE)
            assertIs<SettingsStatus.BackupExported>(settled(a))

            // A cancelled dialog leaves no result line; a failed write says so.
            a.saveBackupToFile(FileSaver { _, _, _ -> FileSaveOutcome.CANCELLED })
            assertNull(settled(a))
            a.saveBackupToFile(FileSaver { _, _, _ -> FileSaveOutcome.FAILED })
            assertEquals(SettingsStatus.BackupFileSaveFailed, settled(a))

            var saved: Triple<String, String, ByteArray>? = null
            a.saveBackupToFile(FileSaver { name, mime, bytes -> saved = Triple(name, mime, bytes); FileSaveOutcome.SAVED })
            assertEquals(SettingsStatus.BackupSavedToFile, settled(a))
            val (name, mime, bytes) = assertNotNull(saved)
            assertEquals(BACKUP_FILE_NAME, name)
            assertEquals(BACKUP_MIME_TYPE, mime)
            assertContentEquals(assertIs<Outcome.Success<ByteArray>>(rtA.backupVault.archive()).value, bytes, "the file is the encrypted archive")
            assertFalse("Lives in Cairo" in bytes.decodeToString(), "the file must not hold plaintext")

            // Another device restores that file.
            val rtB = assertNotNull(b.start())
            val file = PickedFile(name, mime, bytes)
            b.restoreBackupFromFile(PASSPHRASE, { FilePickResult.Cancelled })
            assertNull(settled(b))
            b.restoreBackupFromFile(PASSPHRASE, { FilePickResult.Unreadable })
            assertEquals(SettingsStatus.BackupFailed(BackupFailure.UNREADABLE_FILE), settled(b))
            b.restoreBackupFromFile(PASSPHRASE, { FilePickResult.Picked(file) }, maxBytes = 16)
            assertEquals(SettingsStatus.BackupFailed(BackupFailure.FILE_TOO_LARGE), settled(b))
            b.restoreBackupFromFile("wrong passphrase!", { FilePickResult.Picked(file) })
            assertEquals(SettingsStatus.BackupFailed(BackupFailure.WRONG_PASSPHRASE), settled(b))
            val spaceB = SpaceId(rtB.store.spaces.list().first().id)
            assertEquals(0, rtB.memoryService.listActive(spaceB).count { it.displayText == "Lives in Cairo." }, "a wrong passphrase restores nothing")

            b.restoreBackupFromFile(PASSPHRASE, { FilePickResult.Picked(file) })
            val restored = assertIs<SettingsStatus.BackupRestored>(settled(b))
            assertEquals(1, restored.memories)
            assertFalse(b.ui.value.settings.backupAvailable, "restoring from a file keeps no copy as this device's backup")
        } finally {
            a.shutdown()
            b.shutdown()
        }
    }

    @Test fun aChatExportGoesToTheSaveDialogWithASafeNameAndItsResultIsShown() = runComposeUiTest {
        val calls = mutableListOf<Triple<String, String, String>>()
        var outcome = FileSaveOutcome.SAVED
        val saver = FileSaver { name, mime, bytes ->
            calls += Triple(name, mime, bytes.decodeToString())
            outcome
        }
        var organize by mutableStateOf(ChatOrganizeUi(title = "Trip: Lisbon/Porto"))
        val actions = object : ChatActions by ChatActions.None {
            override fun export(markdown: Boolean, space: Boolean, toFile: Boolean) {
                organize = organize.copy(export = ChatExportUi(markdown, if (markdown) "# Trip" else "{\"title\":\"Trip\"}", toFile))
            }

            override fun consumeExport(export: ChatExportUi) {
                if (organize.export === export) organize = organize.copy(export = null)
            }
        }
        setContent {
            KiraTheme(dark = true) {
                ChatActionsSheet(organize = organize, actions = actions, streaming = false, onDismiss = {}, fileSaver = saver)
            }
        }

        onNodeWithTag("chat.actions.save.md").performClick()
        waitUntil(timeoutMillis = 5_000) { calls.size == 1 }
        assertEquals(Triple("Trip LisbonPorto.md", "text/markdown", "# Trip"), calls[0])
        onNodeWithText(localizedText(Res.string.chat_actions_saved)).assertExists()

        outcome = FileSaveOutcome.FAILED
        onNodeWithTag("chat.actions.save.json").performClick()
        waitUntil(timeoutMillis = 5_000) { calls.size == 2 }
        assertEquals(Triple("Trip LisbonPorto.json", "application/json", "{\"title\":\"Trip\"}"), calls[1])
        onNodeWithText(localizedText(Res.string.chat_actions_save_failed)).assertExists()

        outcome = FileSaveOutcome.CANCELLED
        onNodeWithTag("chat.actions.save.md").performClick()
        waitUntil(timeoutMillis = 5_000) { calls.size == 3 }
        waitForIdle()
        onNodeWithTag("chat.actions.saved").assertDoesNotExist()
        onNodeWithTag("chat.actions.copied").assertDoesNotExist()
    }

    private companion object {
        const val PASSPHRASE = "correct horse battery"
    }
}
