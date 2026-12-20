package dev.kira.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.runComposeUiTest
import dev.kira.app.di.isolatedKira
import dev.kira.core.model.SpaceId
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.providers.ModelRole
import dev.kira.ui.chat.ChatMessageUi
import dev.kira.ui.chat.ChatScreen
import dev.kira.ui.chat.ChatScreenState
import dev.kira.ui.chat.formatMessageCost
import dev.kira.ui.designsystem.files.FileSaveOutcome
import dev.kira.ui.designsystem.files.FileSaver
import dev.kira.ui.designsystem.i18n.LocalAppLocale
import dev.kira.ui.designsystem.theme.KiraTheme
import dev.kira.ui.memory.KnowledgeDocUi
import dev.kira.ui.memory.LifeItemUi
import dev.kira.ui.memory.MemoryEditResult
import dev.kira.ui.memory.MemoryItemUi
import dev.kira.ui.memory.MemoryReminderUi
import dev.kira.ui.memory.MemoryScreen
import dev.kira.ui.memory.MemoryScreenState
import dev.kira.ui.memory.NoteItemUi
import dev.kira.ui.settings.ModelProvider
import dev.kira.ui.settings.ModelSetupInput
import dev.kira.ui.settings.SettingsScreen
import dev.kira.ui.settings.SettingsScreenState
import dev.kira.ui.settings.SettingsSection
import dev.kira.ui.settings.SettingsStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * End-to-end verification for:
 * - Backup save error recovery (never hangs with `backupBusy = true`)
 * - Deleting Space documents + Notes + Reminders + Life Hub items with immediate UI updates
 * - Auto-delete completed reminders & checklists
 * - Per-message cost formatting & toggleable Chat UI display
 * - Redesigned 5-tab Memory Hub UI + Space doc delete confirmation
 * - Settings UI model-aware thinking effort, Decision Model selector, Auto-delete, and Cost toggles
 * - OpenCode Go FAST route priority preserving faster existing Gemini Flash-Lite route
 */
@OptIn(ExperimentalTestApi::class)
class FeatureUpgradeVerificationTest {
    private val tempDir: File = Files.createTempDirectory("kira-upgrade-verify").toFile()

    @AfterTest fun cleanUp() {
        tempDir.deleteRecursively()
    }

    @Test fun backupSaveThrowingExceptionAlwaysClearsBusyAndReportsFailure() = runTest {
        val controller = KiraAppController(isolatedKira(testPlatform(tempDir, InMemorySecretStore())).koin, backgroundScope)
        try {
            assertNotNull(controller.start())
            controller.exportEncryptedBackup("correct-horse-battery-staple")
            controller.ui.first { !it.settings.backupBusy && it.settings.backupAvailable }

            // Simulate a platform picker crash/throw during saveBackupToFile.
            controller.saveBackupToFile(FileSaver { _, _, _ -> throw IllegalStateException("UIKit presenter error") })
            val settled = controller.ui.first { !it.settings.backupBusy && it.settings.status != null }
            assertFalse(settled.settings.backupBusy, "backupBusy must ALWAYS reset to false")
            assertEquals(SettingsStatus.BackupFileSaveFailed, settled.settings.status)
        } finally {
            controller.shutdown()
        }
    }

    @Test fun spaceDocDeleteAutoDeleteCompletedLifeHubAndFastPriorityWorkThroughController() = runTest {
        val controller = KiraAppController(isolatedKira(testPlatform(tempDir, InMemorySecretStore())).koin, backgroundScope)
        try {
            val rt = assertNotNull(controller.start())
            val sid = SpaceId(rt.store.spaces.list().first().id)

            // 1. Space document indexing & immediate deletion via controller
            val indexed = rt.knowledgeIndex.indexDocument(
                spaceId = sid,
                docId = "doc-spec-1",
                title = "Architecture-Spec.pdf",
                pages = listOf(1 to "Kira local-first architecture page 1.", 2 to "SQLite encrypted storage page 2."),
            )
            controller.refreshAll()
            val withDoc = controller.ui.first { ui -> ui.memory.knowledgeDocs.any { it.docId == indexed.docId } }
            assertEquals(1, withDoc.memory.knowledgeDocs.size)

            controller.deleteKnowledgeDocument(indexed.docId)
            val afterDocDelete = controller.ui.first { ui -> ui.memory.knowledgeDocs.none { it.docId == indexed.docId } }
            assertTrue(afterDocDelete.memory.knowledgeDocs.isEmpty())
            assertFalse(rt.knowledgeIndex.hasDocuments(sid))

            // 2. Life Hub save, status update, and delete via controller
            val saved = rt.store.lifeHub.saveItem(
                spaceId = sid.value,
                archetype = "exchange",
                title = "Lent Ahmed 500 EGP",
                category = "Finance",
                entityName = "Ahmed",
                contextTag = "money",
                staleAfterDays = 7,
            )
            controller.refreshAll()
            val withLife = controller.ui.first { it.memory.lifeItems.isNotEmpty() }
            val lifeId = withLife.memory.lifeItems.first().id
            controller.updateLifeItemStatus(lifeId, "settled")
            val settledLife = controller.ui.first { ui -> ui.memory.lifeItems.firstOrNull { it.id == lifeId }?.status == "settled" }
            assertEquals("settled", settledLife.memory.lifeItems.first().status)
            controller.deleteLifeItem(lifeId)
            val deletedLife = controller.ui.first { ui -> ui.memory.lifeItems.none { it.id == lifeId } }
            assertTrue(deletedLife.memory.lifeItems.isEmpty())

            // 3. Auto-delete completed toggle: reminder + checklist note
            controller.setAutoDeleteCompleted(true)
            assertTrue(controller.ui.first { it.settings.autoDeleteCompleted }.settings.autoDeleteCompleted)

            val remCreated = controller.createReminder("Pay water bill", "2027-06-01T09:00:00", "UTC")
            assertTrue(remCreated)
            val withRem = controller.ui.first { ui -> ui.memory.reminders.any { it.title == "Pay water bill" } }
            val remId = withRem.memory.reminders.first { it.title == "Pay water bill" }.id
            controller.markReminderDone(remId)
            val afterRemDone = controller.ui.first { ui -> ui.memory.reminders.none { it.id == remId } }
            assertTrue(afterRemDone.memory.reminders.none { it.id == remId }, "completed reminder must auto-delete")

            val note = rt.store.notes.createNote(sid.value, "Errands", "")
            val check = rt.store.notes.addChecklistItem(sid.value, note.id, "Buy batteries")
            controller.refreshAll()
            controller.ui.first { ui -> ui.memory.notes.any { it.id == note.id } }
            controller.toggleChecklistItem(check.id, true)
            val afterCheckDone = controller.ui.first { ui -> ui.memory.notes.none { it.id == note.id } }
            assertTrue(afterCheckDone.memory.notes.none { it.id == note.id }, "fully-checked note must auto-delete")

            // 4. Per-message cost toggle + Decision Model setting
            controller.setShowMessageCost(true)
            val withCost = controller.ui.first { it.chat.showMessageCost && it.settings.showMessageCost }
            assertTrue(withCost.chat.showMessageCost)

            // 5. OpenCode Go FAST route does not override existing Gemini Flash-Lite FAST route priority
            assertTrue(
                controller.configureModel(
                    ModelSetupInput(ModelProvider.GEMINI, "", "gemini-key", "gemini-4-hydrogen", ""),
                ),
            )
            assertTrue(
                controller.configureModel(
                    ModelSetupInput(ModelProvider.OPENCODE_GO, "", "opencode-key", "deepseek-v4.1-flash", ""),
                ),
            )
            val fastRoutes = rt.routes.listCached().filter { it.role == ModelRole.FAST && it.enabled }.sortedBy { it.priority }
            assertTrue(fastRoutes.size >= 2)
            assertEquals(DEFAULT_GEMINI_FAST_MODEL, fastRoutes.first().modelId, "Gemini Flash-Lite must remain highest-priority FAST route")
            assertNotNull(saved)
        } finally {
            controller.shutdown()
        }
    }

    @Test fun formatMessageCostAndChatUiRenderCostOnlyWhenEnabled() = runComposeUiTest {
        assertEquals("<$0.0001", formatMessageCost(42L))
        assertEquals("$0.0004", formatMessageCost(420L))
        assertEquals("$0.015", formatMessageCost(15_200L))
        assertEquals("$1.25", formatMessageCost(1_250_000L))

        val baseState = ChatScreenState(
            activeChatId = "c1",
            messages = listOf(
                ChatMessageUi(id = "u1", isUser = true, text = "Hello"),
                ChatMessageUi(
                    id = "a1",
                    isUser = false,
                    text = "Hi there!",
                    routeLabel = "OpenCode Go · DeepSeek V4.1",
                    costMicros = 420L,
                ),
            ),
            showMessageCost = true,
        )
        setContent {
            CompositionLocalProvider(LocalAppLocale provides "en") {
                KiraTheme(dark = false) {
                    ChatScreen(
                        state = baseState,
                        onSelectSpace = {},
                        onSelectChat = {},
                        onNewChat = {},
                        onSend = {},
                        onStop = {},
                        onRetry = {},
                        onOpenVoice = {},
                        onOpenSettings = {},
                        onRemoveAttachment = {},
                        onEditMessage = { _, _ -> },
                        onRegenerate = {},
                        onSelectVersion = {},
                    )
                }
            }
        }
        onNodeWithTag("chat.msg.a1.cost").assertIsDisplayed()
        onNodeWithText("· $0.0004").assertIsDisplayed()
    }

    @Test fun memoryHubTabsAndSpaceDocDeletionDialogWorkInUi() = runComposeUiTest {
        var deletedDocId: String? = null
        var deletedNoteId: String? = null
        var lifeStatusUpdate: Pair<String, String>? = null
        val state = MemoryScreenState(
            activeMemories = listOf(MemoryItemUi("m1", "fact", "personal", "Lives in Cairo", "active", false)),
            lifeItems = listOf(
                LifeItemUi("l1", "exchange", "open", "Lent 500 EGP", "Finance", "Ahmed", "money", "amount:500", staleDays = 9),
            ),
            notes = listOf(NoteItemUi("n1", "Sprint Plan", "Ship v1")),
            reminders = listOf(MemoryReminderUi("r1", "Call dentist", "2026-12-20T10:00", "scheduled")),
            knowledgeDocs = listOf(KnowledgeDocUi("d1", "Spec.pdf", pageCount = 3, chunkCount = 8)),
        )
        setContent {
            CompositionLocalProvider(LocalAppLocale provides "en") {
                KiraTheme(dark = false) {
                    MemoryScreen(
                        state = state,
                        onConfirmMemory = {},
                        onForgetMemory = {},
                        onApproveEffect = {},
                        onApproveEffectAlways = {},
                        onDenyEffect = {},
                        readDetail = { null },
                        onEditMemory = { _, _ -> MemoryEditResult.FAILED },
                        onOpenSource = { _, _, _ -> },
                        onDeleteNote = { deletedNoteId = it },
                        onDeleteKnowledgeDoc = { deletedDocId = it },
                        onUpdateLifeItemStatus = { id, st -> lifeStatusUpdate = id to st },
                    )
                }
            }
        }
        // Memories tab active by default
        onNodeWithTag("memory.item.m1").assertIsDisplayed()

        // Switch to Life Hub tab -> check stale card & quick settle button
        onNodeWithTag("memory.tab.life_hub").performClick()
        onNodeWithTag("life_hub.item.l1").assertIsDisplayed()
        onNodeWithTag("life_hub.action.l1").performClick()
        assertEquals("l1" to "settled", lifeStatusUpdate)

        // Switch to Notes tab -> delete note
        onNodeWithTag("memory.tab.notes").performClick()
        onNodeWithTag("memory.note.n1").assertIsDisplayed()
        onNodeWithTag("memory.note.delete.n1").performClick()
        assertEquals("n1", deletedNoteId)

        // Switch to Reminders tab
        onNodeWithTag("memory.tab.reminders").performClick()
        onNodeWithTag("memory.reminder.r1").assertIsDisplayed()

        // Switch to Docs tab -> delete Space doc with confirmation dialog
        onNodeWithTag("memory.tab.docs").performClick()
        onNodeWithTag("memory.doc.d1").assertIsDisplayed()
        onNodeWithTag("memory.doc.delete.d1").performClick()
        onNodeWithTag("memory.doc.delete.dialog").assertIsDisplayed()
        onNodeWithText("Delete").performClick()
        assertEquals("d1", deletedDocId)
    }

    @Test fun settingsScreenHidesUnsupportedThinkingAndShowsNewControls() = runComposeUiTest {
        setContent {
            CompositionLocalProvider(LocalAppLocale provides "en") {
                KiraTheme(dark = false) {
                    SettingsScreen(
                        state = SettingsScreenState(
                            supportedThinkingEfforts = emptyList(),
                            decisionModel = null,
                            autoDeleteCompleted = true,
                            showMessageCost = true,
                        ),
                        onSelectLanguage = {},
                        onToggleDarkTheme = {},
                        onToggleAppLock = {},
                        onToggleQuietHours = {},
                        onExportBackup = {},
                        onRestoreBackup = {},
                        onExportDiagnostics = {},
                        onOpenMcp = {},
                        onOpenGallery = {},
                        onSaveModel = { false },
                        section = SettingsSection.MODELS,
                    )
                }
            }
        }
        onNodeWithTag("settings.thinking.unsupported").assertIsDisplayed()
        assertEquals(0, onAllNodesWithTag("settings.thinking.0").fetchSemanticsNodes().size)
        onNodeWithTag("settings.decision-model").assertIsDisplayed()
        onNodeWithTag("settings.list").performScrollToNode(hasTestTag("settings.context-size.1"))
        onNodeWithTag("settings.context-size.1").assertIsDisplayed()
    }
}
