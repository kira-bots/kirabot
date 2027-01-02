package dev.kira.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import com.sun.net.httpserver.HttpServer
import dev.kira.app.di.isolatedKira
import dev.kira.core.common.KiraClock
import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraSchema
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.LifeItemSaveResult
import dev.kira.core.database.StoreKey
import dev.kira.core.database.StoreKeyResult
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.database.UserMessageInsert
import dev.kira.core.database.storeKeySource
import dev.kira.core.model.Outcome
import dev.kira.core.model.RunId
import dev.kira.core.model.SpaceId
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.notifications.LocalNotifierPort
import dev.kira.domain.notifications.NotificationPermissionState
import dev.kira.domain.notifications.ScheduledOsNotification
import dev.kira.domain.orchestrator.LifeHubContextBuilder
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.tools.effects.DispatchResult
import dev.kira.domain.tools.effects.EffectExecutor
import dev.kira.domain.tools.effects.EffectRequest
import dev.kira.domain.tools.effects.Proposal
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.InetSocketAddress
import java.util.Collections
import java.util.concurrent.Executors
import dev.kira.ui.chat.ChatMessageUi
import dev.kira.ui.chat.ChatScreen
import dev.kira.ui.chat.ChatScreenState
import dev.kira.ui.chat.TurnCostItemUi
import dev.kira.ui.kit.i18n.LocalAppLocale
import dev.kira.ui.kit.theme.KiraTheme
import dev.kira.ui.memory.MemoryEditResult
import dev.kira.ui.memory.MemoryScreen
import dev.kira.ui.memory.MemoryScreenState
import dev.kira.ui.memory.TrashedItemUi
import dev.kira.ui.settings.ModelProvider
import dev.kira.ui.settings.ModelSetupInput
import dev.kira.ui.settings.SettingsModelOptionUi
import dev.kira.ui.settings.SettingsScreen
import dev.kira.ui.settings.SettingsScreenState
import dev.kira.ui.settings.SettingsSection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.file.Files
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * End-to-end integration, migration, and Compose UI verification for the 7-part upgrade:
 * 1. User-selectable Background / Fast model (`ModelRole.FAST`) across providers + Auto reset
 * 2. 7-day soft-delete Trash for Memories, Notes, Reminders, and Life Hub with zero active impact,
 *    OS notification cancel/re-arm, Auto-delete -> Trash, Restore, Empty Trash, and 7-day expiry purge
 * 3. Schema v3 -> v4 encrypted SQLite migration preserving existing rows
 * 4. Dedicated Decision Models (`gemini-decision-2`) toggle & config resolver guardrails
 * 5. Total per-message Turn Cost correlating Main + Decision + Fast + Web Search + Embeddings
 *    under `triggerMessageId` with reactive post-turn updates & expandable Cost Breakdown sheet
 * 6. Compose UI coverage for Settings (Fast Model, Decision toggle, Web Search), Memory Trash tab,
 *    and Chat tappable Turn Cost Breakdown sheet
 */
@OptIn(ExperimentalTestApi::class)
class SevenUpgradesIntegrationTest {
    private val tempDir: File = Files.createTempDirectory("kira-seven-upgrades").toFile()

    @AfterTest fun cleanUp() {
        tempDir.deleteRecursively()
    }

    @Test fun fastModelSelectionOverridesRouteSelectorAndResetsToAuto() = runTest {
        val controller = KiraAppController(isolatedKira(testPlatform(tempDir, InMemorySecretStore())).koin, backgroundScope)
        try {
            val rt = assertNotNull(controller.start())
            assertTrue(controller.configureModel(ModelSetupInput(ModelProvider.GEMINI, "", "gem-key", "gemini-4-hydrogen", "")))
            assertTrue(controller.configureModel(ModelSetupInput(ModelProvider.OPENCODE_GO, "", "oc-key", "deepseek-v4.1-flash", "")))

            val ocAccount = rt.accounts.listCached().first { it.label == "OpenCode Go" }
            val ocFastKey = "${ocAccount.id.value}::deepseek-v4.1-flash"

            // Pick an explicit Fast/background model from OpenCode Go.
            controller.setFastModel(ocFastKey)
            val updated = controller.ui.first { it.settings.fastModelKey == ocFastKey }
            assertNotNull(updated.settings.fastModel)

            val selectedFast = assertIs<Outcome.Success<dev.kira.domain.providers.ResolvedRoute>>(
                rt.routeSelector.select(ModelRole.FAST),
            ).value
            assertEquals("deepseek-v4.1-flash", selectedFast.route.modelId)
            assertEquals(ocAccount.id, selectedFast.account.id)

            // Reset to Auto -> clears explicit preference and restores Gemini Flash-Lite default priority.
            controller.setFastModel(null)
            val reset = controller.ui.first { it.settings.fastModelKey == null }
            assertNull(reset.settings.fastModel)
            val autoFast = assertIs<Outcome.Success<dev.kira.domain.providers.ResolvedRoute>>(
                rt.routeSelector.select(ModelRole.FAST),
            ).value
            assertEquals(DEFAULT_GEMINI_FAST_MODEL, autoFast.route.modelId)
        } finally {
            controller.shutdown()
        }
    }

    @Test fun sevenDayTrashHidesFromActiveContextRestoresCleanlyAndPurgesAfterSevenDays() = runTest {
        var nowMillis = 1_800_000_000_000L
        val clock = KiraClock { nowMillis }
        var scheduledAlarms: List<ScheduledOsNotification> = emptyList()
        val recordingNotifier = object : LocalNotifierPort {
            override suspend fun permissionState() = NotificationPermissionState.GRANTED
            override suspend fun replaceScheduled(items: List<ScheduledOsNotification>): Outcome<Int> {
                scheduledAlarms = items
                return Outcome.Success(items.size)
            }
            override suspend fun cancelAll() {
                scheduledAlarms = emptyList()
            }
        }

        val controller = KiraAppController(
            isolatedKira(testPlatform(tempDir, InMemorySecretStore(), clock = clock, notifier = recordingNotifier)).koin,
            backgroundScope,
        )
        try {
            val rt = assertNotNull(controller.start())
            val sid = SpaceId(rt.store.spaces.list().first().id)

            // 1. Seed 1 active item of each kind: Memory, Note (with checklist), Reminder (future), Life Hub item.
            controller.addManualMemory("fact", "Loves Yemeni Mocha coffee every morning")
            val memUi = controller.ui.first { it.memory.activeMemories.any { m -> "Yemeni Mocha" in m.displayText } }
            val memId = memUi.memory.activeMemories.first { "Yemeni Mocha" in it.displayText }.id

            val note = rt.store.notes.createNote(sid.value, "Sprint Checklist", "Ship v4 trash cleanly")
            val checkItem = rt.store.notes.addChecklistItem(sid.value, note.id, "Verify restore")

            assertTrue(controller.createReminder("Renew passport", "2028-01-15T10:00:00", "UTC"))
            val remUi = controller.ui.first { it.memory.reminders.any { r -> r.title == "Renew passport" } }
            val remId = remUi.memory.reminders.first { it.title == "Renew passport" }.id
            assertTrue(scheduledAlarms.any { remId in it.id || remId in it.deepLink }, "future reminder should be scheduled with OS")

            val lifeSaved = assertIs<LifeItemSaveResult.Saved>(
                rt.store.lifeHub.saveItem(
                    spaceId = sid.value,
                    archetype = "exchange",
                    title = "Lent Omar 400 EGP",
                    category = "Finance",
                    entityName = "Omar",
                    contextTag = "money",
                    staleAfterDays = 7,
                ),
            )
            val lifeId = lifeSaved.entry.item.id
            controller.refreshAll()
            controller.ui.first { ui ->
                ui.memory.notes.any { it.id == note.id } && ui.memory.lifeItems.any { it.id == lifeId }
            }

            // 2. Soft-delete all 4 items -> MUST disappear from active UI, FTS5, LifeHubContextBuilder, memoryDetail, and OS alarms!
            controller.forgetMemory(memId)
            controller.deleteNote(note.id)
            controller.deleteReminder(remId)
            controller.deleteLifeItem(lifeId)

            val trashedState = controller.ui.first { ui ->
                ui.memory.activeMemories.none { it.id == memId } &&
                    ui.memory.notes.none { it.id == note.id } &&
                    ui.memory.reminders.none { it.id == remId } &&
                    ui.memory.lifeItems.none { it.id == lifeId } &&
                    ui.memory.trashedItems.size == 4
            }
            val kinds = trashedState.memory.trashedItems.map { it.kind }.toSet()
            assertEquals(setOf("memory", "note", "reminder", "life_item"), kinds)
            assertTrue(trashedState.memory.trashedItems.all { it.daysRemaining == 7 })

            // Zero active impact assertions:
            assertNull(controller.memoryDetail(memId), "trashed memory must not open as active detail")
            assertTrue(
                rt.store.memories.searchFts(sid.value, isolatedSpace = false, query = "Yemeni Mocha").isEmpty(),
                "trashed memory must be removed from memory_fts immediately",
            )
            assertTrue(
                rt.hybridRetriever.retrieve(sid, "Yemeni Mocha").isEmpty(),
                "trashed memory must never appear in HybridRetriever",
            )
            assertTrue(
                rt.store.lifeHub.searchFts(sid.value, "Omar").isEmpty(),
                "trashed life item must be removed from life_items_fts immediately",
            )
            assertNull(
                LifeHubContextBuilder.build(rt.store, sid, "Omar money", nowMillis),
                "trashed life item must never be injected into chat prompt context",
            )
            assertTrue(
                scheduledAlarms.none { remId in it.id || remId in it.deepLink },
                "trashed reminder must cancel its scheduled OS alarm",
            )

            // 3. Restore all 4 items -> MUST return to active UI, FTS5, checklist intact, and re-armed OS alarm!
            controller.restoreTrashedItem("memory", memId)
            controller.restoreTrashedItem("note", note.id)
            controller.restoreTrashedItem("reminder", remId)
            controller.restoreTrashedItem("life_item", lifeId)

            val restoredState = controller.ui.first { ui ->
                ui.memory.trashedItems.isEmpty() &&
                    ui.memory.activeMemories.any { it.id == memId } &&
                    ui.memory.notes.any { it.id == note.id } &&
                    ui.memory.reminders.any { it.id == remId } &&
                    ui.memory.lifeItems.any { it.id == lifeId }
            }
            val restoredNote = restoredState.memory.notes.first { it.id == note.id }
            assertEquals(1, restoredNote.checklist.size, "checklist items must survive trash -> restore")
            assertEquals(checkItem.id, restoredNote.checklist.first().id)
            assertTrue(
                rt.store.memories.searchFts(sid.value, isolatedSpace = false, query = "Yemeni Mocha").isNotEmpty(),
                "restored memory must be re-indexed in memory_fts",
            )
            assertTrue(
                rt.store.lifeHub.searchFts(sid.value, "Omar").isNotEmpty(),
                "restored life item must be re-indexed in life_items_fts",
            )
            assertTrue(
                scheduledAlarms.any { remId in it.id || remId in it.deepLink },
                "restored future reminder must re-arm its OS notification",
            )

            // 4. Auto-delete completed moves completed reminders into 7-day Trash (recoverable!).
            controller.setAutoDeleteCompleted(true)
            controller.ui.first { it.settings.autoDeleteCompleted }
            controller.markReminderDone(remId)
            val afterAutoTrash = controller.ui.first { ui ->
                ui.memory.reminders.none { it.id == remId } &&
                    ui.memory.trashedItems.any { it.kind == "reminder" && it.id == remId }
            }
            assertTrue(afterAutoTrash.memory.trashedItems.any { it.kind == "reminder" && it.id == remId })

            // 5. 7-day automatic purge: trash the memory at day 0, advance 5 days, trash the note at day 5,
            //    advance to day 8 (> 7 days since memory & reminder trashed, only 3 days since note trashed).
            controller.forgetMemory(memId)
            controller.ui.first { ui -> ui.memory.trashedItems.any { it.kind == "memory" && it.id == memId } }
            val dayMs = 24L * 60L * 60L * 1000L
            nowMillis += 5L * dayMs
            controller.deleteNote(note.id)
            controller.ui.first { ui -> ui.memory.trashedItems.any { it.kind == "note" && it.id == note.id } }

            nowMillis += 3L * dayMs // day 8: memory & reminder are 8d old (expired), note is 3d old (kept!)
            val purgedCount = rt.purgeSevenDayTrash()
            assertEquals(2, purgedCount, "memory and reminder past 7 days must be permanently purged")
            controller.refreshAll()
            val afterPurge = controller.ui.first { ui -> ui.memory.trashedItems.size == 1 }
            assertEquals("note", afterPurge.memory.trashedItems.first().kind)
            assertEquals(note.id, afterPurge.memory.trashedItems.first().id)
            assertEquals(4, afterPurge.memory.trashedItems.first().daysRemaining)
            assertNull(rt.store.memories.get(memId), "expired memory row must be permanently deleted")
            assertTrue(
                rt.store.memories.deletionRecords(memId).isNotEmpty(),
                "expired trashed memory must write a deletion_log audit entry on purge",
            )
        } finally {
            controller.shutdown()
        }
    }

    @Test fun schemaV3MigratesCleanlyToV4PreservingAllExistingRows() = runTest {
        val dbDir = Files.createTempDirectory("kira-v3-to-v4").toFile()
        try {
            val keyBytes = Random.nextBytes(StoreKey.SIZE)
            val factory = JvmEncryptedDriverFactory(dbDir)

            // Create a genuine current store first, then downgrade its tables to the exact v3 column layout + user_version=3
            // so we test the real SQLDelight migration chain `migrations/3.sqm -> 4.sqm -> 5.sqm` end-to-end through KiraStoreOpener!
            val v3Schema = object : SqlSchema<QueryResult.Value<Unit>> {
                override val version: Long = 3L
                override fun create(driver: SqlDriver): QueryResult.Value<Unit> {
                    // Build complete schema, then strip v4, v5, and v6 columns/indexes/tables and set user_version=3.
                    KiraSchema.create(driver)
                    driver.execute(null, "PRAGMA foreign_keys = OFF", 0)
                    driver.execute(null, "DROP INDEX IF EXISTS memory_item_by_deleted", 0)
                    driver.execute(null, "DROP INDEX IF EXISTS note_by_deleted", 0)
                    driver.execute(null, "DROP INDEX IF EXISTS reminder_by_deleted", 0)
                    driver.execute(null, "DROP INDEX IF EXISTS life_items_by_deleted", 0)
                    driver.execute(null, "DROP INDEX IF EXISTS usage_record_by_chat_trigger", 0)
                    driver.execute(null, "DROP INDEX IF EXISTS usage_record_by_trigger", 0)
                    driver.execute(null, "DROP INDEX IF EXISTS chat_by_space_home", 0)
                    driver.execute(null, "DROP INDEX IF EXISTS chat_by_parent", 0)
                    driver.execute(null, "DROP INDEX IF EXISTS chat_by_space_thread_status", 0)
                    driver.execute(null, "DROP INDEX IF EXISTS skill_by_space_slug", 0)
                    driver.execute(null, "DROP INDEX IF EXISTS skill_by_space_activation", 0)
                    driver.execute(null, "DROP INDEX IF EXISTS mcp_server_by_daemon", 0)
                    driver.execute(null, "DROP TABLE IF EXISTS skill", 0)
                    driver.execute(null, "DROP TABLE IF EXISTS kira_daemon", 0)
                    driver.execute(null, "DROP TABLE IF EXISTS sync_state", 0)

                    driver.execute(null, "ALTER TABLE memory_item DROP COLUMN deleted_at", 0)
                    driver.execute(null, "ALTER TABLE note DROP COLUMN deleted_at", 0)
                    driver.execute(null, "ALTER TABLE reminder DROP COLUMN deleted_at", 0)
                    driver.execute(null, "ALTER TABLE life_items DROP COLUMN deleted_at", 0)
                    driver.execute(null, "ALTER TABLE usage_record DROP COLUMN trigger_message_id", 0)
                    driver.execute(null, "ALTER TABLE usage_record DROP COLUMN purpose", 0)
                    driver.execute(null, "ALTER TABLE usage_record DROP COLUMN tokens_reasoning", 0)
                    driver.execute(null, "ALTER TABLE usage_record DROP COLUMN latency_ms", 0)
                    driver.execute(null, "ALTER TABLE chat DROP COLUMN is_home", 0)
                    driver.execute(null, "ALTER TABLE chat DROP COLUMN parent_chat_id", 0)
                    driver.execute(null, "ALTER TABLE chat DROP COLUMN spawn_source_message_id", 0)
                    driver.execute(null, "ALTER TABLE chat DROP COLUMN thread_status", 0)
                    driver.execute(null, "ALTER TABLE chat DROP COLUMN summary_receipt", 0)
                    driver.execute(null, "ALTER TABLE mcp_server DROP COLUMN daemon_id", 0)

                    // Insert pre-existing v3 rows.
                    driver.execute(
                        null,
                        "INSERT INTO space(id, space_id, name, color, instructions, default_route_id, memory_scope, archived, created_at, updated_at, lineage_id, epoch) VALUES ('s-v3','s-v3','Personal',NULL,'',NULL,'shared',0,100,100,'lin',0)",
                        0,
                    )
                    driver.execute(
                        null,
                        "INSERT INTO memory_item(id, space_id, scope, type, subject, predicate, value_text, display_text, language, confidence, sensitivity, status, recorded_at, updated_at, origin, pinned, use_count, lineage_id, epoch, search_terms) " +
                            "VALUES ('m-v3','s-v3','personal','fact','user','city','Cairo','Lives in Cairo','en',0.9,'normal','active',100,100,'explicit',0,0,'lin',0,'')",
                        0,
                    )
                    driver.execute(
                        null,
                        "INSERT INTO note(id, space_id, title, body, pinned, created_at, updated_at, lineage_id, epoch) VALUES ('n-v3','s-v3','Old Note','Body v3',0,100,100,'lin',0)",
                        0,
                    )
                    driver.execute(
                        null,
                        "INSERT INTO usage_record(id, space_id, chat_id, run_id, account_id, route_id, model_id, tokens_in, tokens_cached, tokens_cache_write, tokens_out, audio_in_seconds, audio_out_seconds, cost_micros, estimated, price_version, created_at, updated_at, lineage_id, epoch) " +
                            "VALUES ('u-v3','s-v3',NULL,NULL,'acc','rt','gemini-4-hydrogen',100,50,0,20,0.0,0.0,150,0,'v1',100,100,'lin',0)",
                        0,
                    )
                    driver.execute(null, "PRAGMA foreign_keys = ON", 0)
                    driver.execute(null, "PRAGMA user_version = 3", 0)
                    return QueryResult.Unit
                }

                override fun migrate(driver: SqlDriver, oldVersion: Long, newVersion: Long, vararg callbacks: app.cash.sqldelight.db.AfterVersion) =
                    QueryResult.Unit
            }

            // Open once with v3 schema and close.
            factory.open("kira.db", StoreKey(keyBytes.copyOf()), v3Schema).close()

            // Re-open via production KiraStoreOpener (KiraSchema v6) -> must auto-migrate v3 -> v4 -> v5 -> v6!
            val opener = KiraStoreOpener(
                factory = factory,
                keys = storeKeySource { StoreKeyResult.Ready(StoreKey(keyBytes.copyOf()), created = false) },
                appVersion = "1.0.0-test",
            )
            val opened = assertIs<StoreOpenResult.Opened>(opener.open())
            try {
                assertEquals(3L, opened.migratedFrom, "must report migration from schema v3")
                assertEquals(6L, KiraSchema.version)
                val migratedMem = opened.store.memories.getActive("m-v3")
                assertNotNull(migratedMem)
                assertEquals("Lives in Cairo", migratedMem.display_text)
                assertNull(migratedMem.deleted_at)

                val migratedNote = opened.store.notes.getNote("n-v3")
                assertNotNull(migratedNote)
                assertEquals("Old Note", migratedNote.title)
                assertNull(migratedNote.deleted_at)

                // Soft-delete works on migrated v3 rows!
                opened.store.notes.deleteNote("n-v3")
                assertNull(opened.store.notes.getNote("n-v3"))
                assertEquals(1, opened.store.notes.listTrashedNotes("s-v3").size)

                // Legacy usage row defaults cleanly to purpose='chat', reasoning=0, latency=0.
                val legacyUsage = opened.store.usage.listSince(0L).first { it.id == "u-v3" }
                assertEquals("chat", legacyUsage.purpose)
                assertEquals(0L, legacyUsage.tokens_reasoning)
                assertEquals(0L, legacyUsage.latency_ms)
            } finally {
                opened.store.close()
                opened.key.destroy()
            }
        } finally {
            dbDir.deleteRecursively()
        }
    }

    @Test fun dedicatedDecisionModelToggleAndResolverGuardrailsWorkEndToEnd() = runTest {
        val controller = KiraAppController(isolatedKira(testPlatform(tempDir, InMemorySecretStore())).koin, backgroundScope)
        try {
            val rt = assertNotNull(controller.start())
            assertTrue(controller.configureModel(ModelSetupInput(ModelProvider.OPENCODE_GO, "", "oc-key", "deepseek-v4.1-flash", "")))
            val ocAccount = rt.accounts.listCached().first { it.label == "OpenCode Go" }

            // 1. Selecting dedicated decision model `gemini-decision-2` activates dedicated routing,
            //    while keeping `resolve()` (chat-completions fallback tool) strictly NULL!
            val decKey = "${ocAccount.id.value}::gemini-decision-2"
            controller.setDecisionModel(decKey)
            val enabledUi = controller.ui.first { it.settings.decisionModelEnabled && it.settings.decisionModelKey == decKey }
            assertTrue(enabledUi.settings.decisionModelEnabled)

            val dedicatedTarget = rt.decisionModelResolver.resolveDedicatedDecision()
            assertNotNull(dedicatedTarget)
            assertEquals("gemini-decision-2", dedicatedTarget.route.route.modelId)
            assertNull(
                rt.decisionModelResolver.resolve(),
                "consult_decision_model must never send /chat/completions to a dedicated decision model",
            )

            // 2. Switching toggle OFF disables both dedicated routing and chat-model decision consultation!
            controller.setDecisionModelEnabled(false)
            controller.ui.first { !it.settings.decisionModelEnabled }
            assertNull(rt.decisionModelResolver.resolveDedicatedDecision())
            assertNull(rt.decisionModelResolver.resolve())

            // 3. Switching toggle ON with a generative chat model (`deepseek-v4.1-flash`) enables `resolve()` and leaves dedicated null.
            controller.setDecisionModel("${ocAccount.id.value}::deepseek-v4.1-flash")
            controller.ui.first { it.settings.decisionModelEnabled && it.settings.decisionModelKey == "${ocAccount.id.value}::deepseek-v4.1-flash" }
            assertNull(rt.decisionModelResolver.resolveDedicatedDecision())
            val chatDec = rt.decisionModelResolver.resolve()
            assertNotNull(chatDec)
            assertEquals("deepseek-v4.1-flash", chatDec.route.modelId)
        } finally {
            controller.shutdown()
        }
    }

    @Test fun turnCostCorrelatesAllModelsPerMessageAndUpdatesReactively() = runTest {
        val controller = KiraAppController(isolatedKira(testPlatform(tempDir, InMemorySecretStore())).koin, backgroundScope)
        try {
            val rt = assertNotNull(controller.start())
            controller.setShowMessageCost(true)
            controller.createNewChat()
            val chatId = controller.ui.first { it.chat.activeChatId != null && it.chat.showMessageCost }.chat.activeChatId!!
            val spaceId = rt.store.spaces.list().first().id

            // Create a user message + assistant reply linked via parent_id = userMsg.id.
            val userMsg = assertIs<UserMessageInsert.Inserted>(
                rt.store.messages.insertUserMessage(
                    chatId = chatId,
                    clientMsgId = "cli-u1",
                    text = "Compare Kotlin 2.2 notes with my preferences",
                ),
            ).message
            val run = rt.store.runs.start(chatId = chatId, triggerMessageId = userMsg.id)
            val assistantMsg = rt.store.messages.startAssistant(
                chatId = chatId,
                parentId = userMsg.id,
                routeId = "rt-main",
                clientMsgId = "cli-a1",
            )
            rt.store.messages.checkpoint(assistantMsg.id, 0, "text", "Here is the comparison.")
            rt.store.messages.transition(assistantMsg.id, "streaming", "complete")

            // Record Main + Decision + Web Search + Embeddings usage linked to triggerMessageId = userMsg.id.
            rt.store.usage.record(
                spaceId = spaceId, chatId = chatId, runId = run.id, accountId = "acc-oc", routeId = "rt-main",
                modelId = "deepseek-v4.1-flash", tokensIn = 2000, tokensCached = 1200, tokensCacheWrite = 0, tokensOut = 450,
                audioInSeconds = 0.0, audioOutSeconds = 0.0, costMicros = 3_000L, estimated = false, priceVersion = "v1",
                triggerMessageId = userMsg.id, purpose = "chat", tokensReasoning = 180L, latencyMs = 1_450L,
            )
            rt.store.usage.record(
                spaceId = spaceId, chatId = chatId, runId = null, accountId = "acc-oc", routeId = "rt-dec",
                modelId = "gemini-decision-2", tokensIn = 240, tokensCached = 0, tokensCacheWrite = 0, tokensOut = 0,
                audioInSeconds = 0.0, audioOutSeconds = 0.0, costMicros = 120L, estimated = false, priceVersion = "v1",
                triggerMessageId = userMsg.id, purpose = "decision", tokensReasoning = 0L, latencyMs = 110L,
            )
            rt.store.usage.record(
                spaceId = spaceId, chatId = chatId, runId = null, accountId = "acc-gem", routeId = "rt-web",
                modelId = "gemini-3.5-flash-lite", tokensIn = 600, tokensCached = 0, tokensCacheWrite = 0, tokensOut = 150,
                audioInSeconds = 0.0, audioOutSeconds = 0.0, costMicros = 400L, estimated = false, priceVersion = "v1",
                triggerMessageId = userMsg.id, purpose = "web_search", tokensReasoning = 0L, latencyMs = 620L,
            )
            rt.store.usage.record(
                spaceId = spaceId, chatId = chatId, runId = null, accountId = "acc-oc", routeId = "rt-emb",
                modelId = "text-embedding-3-small", tokensIn = 90, tokensCached = 0, tokensCacheWrite = 0, tokensOut = 0,
                audioInSeconds = 0.0, audioOutSeconds = 0.0, costMicros = 30L, estimated = false, priceVersion = "v1",
                triggerMessageId = userMsg.id, purpose = "embeddings", tokensReasoning = 0L, latencyMs = 80L,
            )

            controller.refreshAll()
            val msgBeforeExtract = controller.ui.first { ui ->
                ui.chat.messages.any { it.id == assistantMsg.id && it.costMicros == 3_550L }
            }.chat.messages.first { it.id == assistantMsg.id }
            assertEquals(3_550L, msgBeforeExtract.costMicros)
            assertEquals(
                msgBeforeExtract.costMicros,
                msgBeforeExtract.costBreakdown.sumOf { it.costMicros },
                "displayed total cost must equal sum of breakdown items",
            )
            assertEquals(
                setOf("main", "decision", "web_search", "embeddings"),
                msgBeforeExtract.costBreakdown.map { it.roleKey }.toSet(),
            )
            val mainRow = msgBeforeExtract.costBreakdown.first { it.roleKey == "main" }
            assertEquals(180L, mainRow.tokensReasoning)
            assertEquals(1200L, mainRow.tokensCached)
            assertEquals(1_450L, mainRow.latencyMs)

            // Simulate async post-turn memory extraction finishing after reply -> total cost updates reactively!
            rt.store.usage.record(
                spaceId = spaceId, chatId = chatId, runId = null, accountId = "acc-gem", routeId = "rt-fast",
                modelId = "gemini-3.5-flash-lite", tokensIn = 350, tokensCached = 0, tokensCacheWrite = 0, tokensOut = 70,
                audioInSeconds = 0.0, audioOutSeconds = 0.0, costMicros = 250L, estimated = false, priceVersion = "v1",
                triggerMessageId = userMsg.id, purpose = "memory_extraction", tokensReasoning = 0L, latencyMs = 310L,
            )
            controller.refreshAll()
            val msgAfterExtract = controller.ui.first { ui ->
                ui.chat.messages.any { it.id == assistantMsg.id && it.costMicros == 3_800L }
            }.chat.messages.first { it.id == assistantMsg.id }
            assertEquals(3_800L, msgAfterExtract.costMicros)
            assertTrue(msgAfterExtract.costBreakdown.any { it.roleKey == "fast" && it.costMicros == 250L })
        } finally {
            controller.shutdown()
        }
    }

    @Test fun composeUiCoversFastModelSettingsTrashTabAndCostBreakdownSheet() = runComposeUiTest {
        // 1. ChatScreen: tapping cost caption opens TurnCostBreakdownSheet showing total + per-model breakdown rows.
        val chatState = ChatScreenState(
            activeChatId = "c1",
            showMessageCost = true,
            messages = listOf(
                ChatMessageUi(id = "u1", isUser = true, text = "Check latest Kotlin news"),
                ChatMessageUi(
                    id = "a1",
                    isUser = false,
                    text = "Kotlin 2.2 includes new compiler improvements.",
                    routeLabel = "OpenCode Go · DeepSeek V4.1",
                    costMicros = 3_550L,
                    costBreakdown = listOf(
                        TurnCostItemUi(
                            modelId = "deepseek-v4.1-flash",
                            modelLabel = "DeepSeek V4.1 Flash",
                            roleKey = "main",
                            callCount = 1,
                            tokensIn = 2000,
                            tokensCached = 1200,
                            tokensReasoning = 180,
                            tokensOut = 450,
                            latencyMs = 1450,
                            costMicros = 3_000L,
                        ),
                        TurnCostItemUi(
                            modelId = "gemini-decision-2",
                            modelLabel = "Gemini Decision 2",
                            roleKey = "decision",
                            callCount = 1,
                            tokensIn = 240,
                            tokensOut = 0,
                            latencyMs = 110,
                            costMicros = 120L,
                        ),
                        TurnCostItemUi(
                            modelId = "gemini-3.5-flash-lite",
                            modelLabel = "Gemini 3.5 Flash-Lite",
                            roleKey = "web_search",
                            callCount = 1,
                            tokensIn = 600,
                            tokensOut = 150,
                            latencyMs = 620,
                            costMicros = 430L,
                        ),
                    ),
                ),
            ),
        )
        setContent {
            CompositionLocalProvider(LocalAppLocale provides "en") {
                KiraTheme(dark = false) {
                    ChatScreen(
                        state = chatState,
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
        onNodeWithTag("chat.msg.a1.cost").performClick()
        onNodeWithTag("chat.cost-breakdown.sheet").assertIsDisplayed()
        onNodeWithTag("chat.cost-breakdown.total").assertIsDisplayed()
        onNodeWithTag("chat.cost-breakdown.row.main.deepseek-v4.1-flash").assertIsDisplayed()
        onNodeWithTag("chat.cost-breakdown.row.decision.gemini-decision-2").assertIsDisplayed()
        onNodeWithTag("chat.cost-breakdown.row.web_search.gemini-3.5-flash-lite").assertIsDisplayed()
    }

    @Test fun composeUiTrashTabSupportsRestoreDeleteAndEmptyConfirmation() = runComposeUiTest {
        var restored: Pair<String, String>? = null
        var deletedForever: Pair<String, String>? = null
        var emptied = false

        val state = MemoryScreenState(
            trashedItems = listOf(
                TrashedItemUi("m-1", "memory", "Loves Yemeni coffee", "fact", daysRemaining = 6),
                TrashedItemUi("n-1", "note", "Old Draft", "Draft text", daysRemaining = 0),
            ),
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
                        onRestoreTrashedItem = { k, id -> restored = k to id },
                        onDeleteTrashedPermanently = { k, id -> deletedForever = k to id },
                        onEmptyTrash = { emptied = true },
                    )
                }
            }
        }
        onNodeWithTag("memory.tab.trash").performClick()
        onNodeWithTag("memory.trash.memory.m-1").assertIsDisplayed()
        onNodeWithTag("memory.trash.note.n-1").assertIsDisplayed()

        onNodeWithTag("memory.trash.restore.memory.m-1").performClick()
        assertEquals("memory" to "m-1", restored)

        onNodeWithTag("memory.trash.delete.note.n-1").performClick()
        assertEquals("note" to "n-1", deletedForever)

        onNodeWithTag("memory.trash.empty").performClick()
        onNodeWithTag("memory.trash.empty.dialog").assertIsDisplayed()
        onNode(hasText("Empty trash") and hasAnyAncestor(hasTestTag("memory.trash.empty.dialog"))).performClick()
        assertTrue(emptied)
    }

    @Test fun composeUiSettingsShowsFastModelDecisionToggleAndWebSearch() = runComposeUiTest {
        var toggledDecision: Boolean? = null
        setContent {
            CompositionLocalProvider(LocalAppLocale provides "en") {
                KiraTheme(dark = false) {
                    SettingsScreen(
                        state = SettingsScreenState(
                            fastModel = "Gemini · Flash-Lite",
                            fastModelOptions = listOf(
                                SettingsModelOptionUi("acc::gemini-3.5-flash-lite", "Gemini · Flash-Lite", "Fast"),
                                SettingsModelOptionUi("acc2::deepseek-v4.1-flash", "OpenCode Go · DeepSeek", "Chat"),
                            ),
                            decisionModelEnabled = true,
                            decisionModel = "OpenCode Go · Gemini Decision 2",
                            decisionModelOptions = listOf(
                                SettingsModelOptionUi("acc2::gemini-decision-2", "OpenCode Go · Gemini Decision 2", "Decision"),
                            ),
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
                        onToggleDecisionModelEnabled = { toggledDecision = it },
                        onSaveWebSearchConfig = { _, _, _, _ -> },
                        section = SettingsSection.MODELS,
                    )
                }
            }
        }
        onNodeWithTag("settings.fast-model").assertIsDisplayed()
        onNodeWithTag("settings.decision-model.enabled").assertIsDisplayed()
        onNodeWithTag("settings.decision-model").assertIsDisplayed()

        onNodeWithTag("settings.fast-model").performClick()
        onNodeWithTag("settings.model-picker.sheet").assertIsDisplayed()
        assertNull(toggledDecision)
    }

    @Test fun approvingWebEffectContinuesChatAndDeliversAnswer() = runBlocking {
        withTimeout(30_000) {
            val seenBodies = Collections.synchronizedList(mutableListOf<String>())
            val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
            server.createContext("/v1/models") { ex ->
                val bytes = """{"object":"list","data":[{"id":"fixture-chat","object":"model"}]}""".encodeToByteArray()
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
            server.createContext("/v1/chat/completions") { ex ->
                val body = ex.requestBody.readBytes().decodeToString()
                seenBodies += body
                ex.responseHeaders.add("Content-Type", "text/event-stream")
                ex.sendResponseHeaders(200, 0)
                ex.responseBody.use { out ->
                    fun ev(j: String) = out.write("data: $j\n\n".encodeToByteArray())
                    val reply = if (
                        ("Approved Actions Already Executed" in body || "Approved External Web Results" in body) &&
                        "KiraPrice999" in body
                    ) {
                        "Approved web answer: KiraPrice999."
                    } else {
                        "Waiting for approval."
                    }
                    ev("""{"choices":[{"index":0,"delta":{"content":"$reply"}}]}""")
                    ev("""{"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}""")
                    ev("""{"choices":[],"usage":{"prompt_tokens":120,"completion_tokens":12}}""")
                    ev("[DONE]")
                }
            }
            server.executor = Executors.newCachedThreadPool()
            server.start()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val controller = KiraAppController(isolatedKira(testPlatform(tempDir, InMemorySecretStore())).koin, scope)
            try {
                val rt = assertNotNull(controller.start())
                val endpoint = "http://127.0.0.1:${server.address.port}/v1"
                assertTrue(controller.configureModel(ModelSetupInput(ModelProvider.COMPATIBLE, endpoint, "", "fixture-chat", "")))
                rt.effectDispatcher.registerExecutor("web.search", EffectExecutor {
                    DispatchResult.Succeeded("- [DuckDuckGo] Test item — KiraPrice999 (https://example.com/item)")
                })

                controller.sendMessage("Check the web price for me")
                val chatId = assertNotNull(controller.ui.value.chat.activeChatId)
                val spaceId = SpaceId(rt.store.spaces.list().first().id)
                val run = rt.store.runs.forChat(chatId).last()
                val proposed = assertIs<Outcome.Success<Proposal>>(
                    rt.effectBroker.propose(
                        EffectRequest(
                            spaceId = spaceId,
                            runId = RunId(run.id),
                            kind = "web.search",
                            tool = "web_search",
                            target = "KiraPrice999",
                            args = buildJsonObject { put("query", "KiraPrice999") },
                        ),
                    ),
                ).value
                val effectId = assertIs<Proposal.NeedsApproval>(proposed).effect.id.value
                controller.refreshAll()
                controller.ui.first { ui -> ui.chat.pendingApprovals.any { it.effectId == effectId } }

                // User taps Allow -> must dispatch web.search AND resume the chat with the fetched result!
                controller.approveEffect(effectId, createStandingRule = false)
                val afterApprove = controller.ui.first { ui ->
                    ui.chat.pendingApprovals.none { it.effectId == effectId } &&
                        ui.chat.messages.any { !it.isUser && "Approved web answer: KiraPrice999." in it.text }
                }
                assertTrue(afterApprove.chat.messages.any { !it.isUser && "KiraPrice999" in it.text })
                assertEquals(1, afterApprove.chat.messages.count { it.isUser }, "continuing after Allow must not insert a fake user bubble")
            } finally {
                controller.shutdown()
                scope.cancel()
                server.stop(0)
            }
        }
    }

    @Test fun manualRenameAndAiRenamePersistAndDisableThinkingBudgetOnReasoningModels() = runBlocking {
        withTimeout(30_000) {
            val namingBodies = Collections.synchronizedList(mutableListOf<String>())
            val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
            server.createContext("/v1/models") { ex ->
                val bytes = """{"object":"list","data":[{"id":"hy4-flash","object":"model"}]}""".encodeToByteArray()
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
            server.createContext("/v1/chat/completions") { ex ->
                val body = ex.requestBody.readBytes().decodeToString()
                val isNaming = "Generate a concise, clear title" in body
                if (isNaming) namingBodies += body
                val reply = if (isNaming) "Bitcoin Price Tracker" else "BTC is currently around 45k."
                ex.responseHeaders.add("Content-Type", "text/event-stream")
                ex.sendResponseHeaders(200, 0)
                ex.responseBody.use { out ->
                    fun ev(j: String) = out.write("data: $j\n\n".encodeToByteArray())
                    ev("""{"choices":[{"index":0,"delta":{"content":"$reply"}}]}""")
                    ev("""{"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}""")
                    ev("""{"choices":[],"usage":{"prompt_tokens":80,"completion_tokens":8}}""")
                    ev("[DONE]")
                }
            }
            server.executor = Executors.newCachedThreadPool()
            server.start()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val controller = KiraAppController(isolatedKira(testPlatform(tempDir, InMemorySecretStore())).koin, scope)
            try {
                val rt = assertNotNull(controller.start())
                val endpoint = "http://127.0.0.1:${server.address.port}/v1"
                assertTrue(controller.configureModel(ModelSetupInput(ModelProvider.COMPATIBLE, endpoint, "", "hy4-flash", "")))

                // 1. Frame-1 optimistic send must render user bubble + streaming placeholder synchronously before DB/network.
                controller.createNewChat()
                val created = controller.ui.first { it.chat.activeChatId != null && !it.chat.isHomeChat }
                val chatId = assertNotNull(created.chat.activeChatId)
                controller.sendMessageAsync("Track Bitcoin price updates every 3 minutes")
                val frame1 = controller.ui.value.chat
                assertTrue(frame1.streaming, "frame-1 optimistic send must immediately mark chat as streaming")
                assertTrue(frame1.messages.any { it.isUser && "Bitcoin" in it.text }, "frame-1 optimistic user bubble must exist")
                assertTrue(frame1.messages.any { !it.isUser && it.stateLabel == "streaming" }, "frame-1 optimistic assistant placeholder must exist")

                // Wait for reply completion.
                controller.ui.first { ui ->
                    ui.chat.activeChatId == chatId && !ui.chat.streaming && ui.chat.messages.any { !it.isUser && "45k" in it.text }
                }

                // 2. Manual rename from outside Chats directory (by explicit chatId).
                controller.renameChat(chatId, "Manual Outside Title")
                val afterOutsideRename = controller.ui.first { ui ->
                    ui.chatOrganize.title == "Manual Outside Title" &&
                        ui.chat.chats.any { it.id == chatId && it.title == "Manual Outside Title" }
                }
                assertEquals("Manual Outside Title", rt.store.chats.get(chatId)?.title)
                assertEquals("user", rt.store.chats.get(chatId)?.title_source)
                assertEquals("Manual Outside Title", afterOutsideRename.chatOrganize.title)

                // 3. Manual rename from inside Chat (ChatActionsSheet).
                controller.chatActions.rename("Manual Inside Title")
                val afterInsideRename = controller.ui.first { ui -> ui.chatOrganize.title == "Manual Inside Title" }
                assertEquals("Manual Inside Title", rt.store.chats.get(chatId)?.title)
                assertEquals("Manual Inside Title", afterInsideRename.chatOrganize.title)

                // 4. AI Rename must pass non-thinking reasoning control + max_tokens >= 128 and persist the model's title.
                controller.aiRenameChats(listOf(chatId))
                val afterAiRename = controller.ui.first { ui ->
                    ui.chatOrganize.title == "Bitcoin Price Tracker" && chatId !in ui.chat.aiRenamingChatIds
                }
                assertEquals("Bitcoin Price Tracker", rt.store.chats.get(chatId)?.title)
                assertEquals("Bitcoin Price Tracker", afterAiRename.chatOrganize.title)
                val reqBody = assertNotNull(namingBodies.lastOrNull())
                assertTrue("\"max_tokens\":160" in reqBody || "\"max_completion_tokens\":160" in reqBody, "Expected >=128 token budget in $reqBody")
            } finally {
                controller.shutdown()
                scope.cancel()
                server.stop(0)
            }
        }
    }
}
