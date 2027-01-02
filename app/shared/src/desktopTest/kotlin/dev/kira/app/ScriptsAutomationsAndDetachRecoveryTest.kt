package dev.kira.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.LayoutDirection
import dev.kira.app.di.isolatedKira
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.ui.chat.ActiveChatAutomationUi
import dev.kira.ui.chat.ChatListItemUi
import dev.kira.ui.chat.ChatMessageUi
import dev.kira.ui.chat.ChatScreen
import dev.kira.ui.chat.ChatScreenState
import dev.kira.ui.chat.effectiveThreadStatus
import dev.kira.ui.kit.i18n.LocalAppLocale
import dev.kira.ui.kit.theme.Kira
import dev.kira.ui.kit.theme.KiraTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Regression + interactive UI + visual EN/AR verification for:
 * 1. StartupRecovery preserving daemon-owned `streaming` turns across app kill/relaunch while still interrupting
 *    regular on-device `streaming` turns.
 * 2. Authoritative `reconcileDaemonTurn` overwriting both `streaming` AND stale `interrupted` placeholders.
 * 3. Active-chat foreground banner suppression (while never suppressing reminders or HITL approvals) and
 *    background `_ui` freeze/resume flushing.
 * 4. Dedicated **Scripts & Automations Control Center** (`Active`, `Scripts`, `History`, 1-tap Stop/Resume,
 *    Notify policy chips, Schedule form, New Script editor, Show quiet checks toggle) + Chat header pill &
 *    clean formatted Scheduled Delivery card with raw output toggle.
 */
@OptIn(ExperimentalTestApi::class)
class ScriptsAutomationsAndDetachRecoveryTest {
    private val tempDir: File = Files.createTempDirectory("kira-automations-recovery").toFile()

    @AfterTest
    fun cleanUp() {
        tempDir.deleteRecursively()
    }

    @Test
    fun startupRecoveryPreservesDaemonOwnedTurnAndReconcileOverwritesStaleInterrupted() = runTest {
        val secrets = InMemorySecretStore()

        // Launch #1: Create a daemon-owned streaming assistant message AND an on-device streaming assistant message.
        val c1 = KiraAppController(isolatedKira(testPlatform(tempDir, secrets)).koin, backgroundScope)
        val daemonAssistantId: String
        val localAssistantId: String
        try {
            val rt1 = assertNotNull(c1.start())
            val spaceId = rt1.store.spaces.list().first().id
            val chat = rt1.store.chats.create(spaceId, "Daemon Detach Test")
            val daemonUser = rt1.store.messages.insertUserMessage(chat.id, "req-daemon-u1", "Follow the user who liked my post").message
            val daemonAssistant = rt1.store.messages.startAssistant(chat.id, parentId = daemonUser.id, routeId = "main", clientMsgId = "req-daemon-a1")
            val localUser = rt1.store.messages.insertUserMessage(chat.id, "req-local-u1", "Local quick turn").message
            val localAssistant = rt1.store.messages.startAssistant(chat.id, parentId = localUser.id, routeId = "main", clientMsgId = "req-local-a1")
            daemonAssistantId = daemonAssistant.id
            localAssistantId = localAssistant.id
            // Register ONLY daemonAssistant in durable `daemon.active_turns.v1`
            rt1.store.settings.putQuiet(
                "daemon.active_turns.v1",
                """{"$daemonAssistantId":{"daemonId":"node_oblien","daemonLabel":"oblien","turnId":"turn_01","chatId":"${chat.id}","startedAtMs":1000}}""",
            )
        } finally {
            c1.shutdown()
        }

        // Launch #2: Simulates iOS force-close / process relaunch running StartupRecovery on the same encrypted DB.
        val c2 = KiraAppController(isolatedKira(testPlatform(tempDir, secrets)).koin, backgroundScope)
        try {
            val rt2 = assertNotNull(c2.start())
            val reloadedDaemon = rt2.store.messages.get(daemonAssistantId)
            val reloadedLocal = rt2.store.messages.get(localAssistantId)
            assertNotNull(reloadedDaemon)
            assertNotNull(reloadedLocal)
            assertEquals(
                "streaming",
                reloadedDaemon.state,
                "Daemon-owned active turn MUST remain streaming across process relaunch (never false Interrupted)",
            )
            assertEquals(
                "interrupted",
                reloadedLocal.state,
                "Regular on-device streaming turn MUST still be recovered to interrupted on process restart",
            )

            // Reconcile daemon turn while still streaming -> completes cleanly with full reply.
            val reconciledStreaming = rt2.store.messages.reconcileDaemonTurn(
                messageId = daemonAssistantId,
                text = "Done! Followed @l1911l0 on X and verified the profile button now shows Following.",
                thinking = "Checked notifications -> opened profile -> clicked Follow",
                finalState = "complete",
                errorCode = null,
            )
            assertTrue(reconciledStreaming)
            val finishedDaemon = rt2.store.messages.get(daemonAssistantId)!!
            assertEquals("complete", finishedDaemon.state)
            assertEquals(null, finishedDaemon.error_code)
            val daemonParts = rt2.store.messages.parts(daemonAssistantId)
            assertTrue(daemonParts.any { it.kind == "text" && it.body.contains("Followed @l1911l0") })

            // Even if a legacy message was already marked `interrupted`, daemon reconciliation authoritatively overwrites it!
            val reconciledLegacyInterrupted = rt2.store.messages.reconcileDaemonTurn(
                messageId = localAssistantId,
                text = "Completed on oblien while the app was closed.",
                thinking = null,
                finalState = "complete",
                errorCode = null,
            )
            assertTrue(
                reconciledLegacyInterrupted,
                "Daemon completion MUST authoritatively overwrite stale interrupted placeholder",
            )
            val healedLegacy = rt2.store.messages.get(localAssistantId)!!
            assertEquals("complete", healedLegacy.state)
            assertEquals(null, healedLegacy.error_code)
        } finally {
            c2.shutdown()
        }
    }

    @Test
    fun foregroundBannerSuppressionProtectsActiveChatWithoutSilencingRemindersOrApprovals() = runTest {
        val controller = KiraAppController(isolatedKira(testPlatform(tempDir, InMemorySecretStore())).koin, backgroundScope)
        try {
            assertNotNull(controller.start())
            val ready = controller.ui.first { it.ready && it.chat.activeChatId != null }
            val activeChatId = ready.chat.activeChatId!!

            // Foreground + viewing exact chat -> suppress turn completion & routine alerts
            assertTrue(
                controller.shouldSuppressForegroundBanner("daemon:oblien:42", activeChatId, "daemon_turn_completed"),
                "Active foreground chat must suppress redundant turn-completed banner",
            )
            assertTrue(
                controller.shouldSuppressForegroundBanner("daemon:oblien:43", activeChatId, "routine_output"),
                "Active foreground chat must suppress redundant routine banner",
            )
            // Different chat -> still show banner
            assertFalse(
                controller.shouldSuppressForegroundBanner("daemon:oblien:44", "chat_other", "daemon_turn_completed"),
                "Background chat completion must still notify",
            )
            // Reminders are NEVER suppressed; HITL approvals ARE suppressed when Kira is active in foreground (Section 1.1)
            assertFalse(
                controller.shouldSuppressForegroundBanner("rem:1", activeChatId, "reminder"),
                "Reminders must never be suppressed",
            )
            assertTrue(
                controller.shouldSuppressForegroundBanner("daemon:oblien:45", activeChatId, "kira_hitl_approval"),
                "HITL approval banners must be suppressed while Kira is active in the foreground",
            )

            // When app moves to background, nothing is suppressed (including HITL approvals!)
            controller.onAppBackgrounded()
            assertFalse(
                controller.shouldSuppressForegroundBanner("daemon:oblien:46", activeChatId, "daemon_turn_completed"),
                "Backgrounded app must allow system banner presentation",
            )
            assertFalse(
                controller.shouldSuppressForegroundBanner("daemon:oblien:48", activeChatId, "kira_hitl_approval"),
                "Backgrounded app must deliver HITL approval OS notifications",
            )
            controller.onAppForegrounded()
            assertTrue(
                controller.shouldSuppressForegroundBanner("daemon:oblien:47", activeChatId, "daemon_turn_completed"),
            )
        } finally {
            controller.shutdown()
        }
    }

    @Test
    fun scriptsAutomationsHubInteractiveFlowsAndVisualEnArSnapshots() {
        val captureDir = System.getenv("KIRA_CAPTURE_SCREENSHOT_DIR")?.takeIf { it.isNotBlank() }?.let(::File)
        captureDir?.mkdirs()

        var pausedCalled: Pair<String, Boolean>? = null
        var policyChanged: Pair<String, String>? = null
        var scheduledName: String? = null

        val sampleState = AutomationsHubUiState(
            activeSchedules = listOf(
                DaemonAutomationUi(
                    daemonId = "node_oblien",
                    daemonLabel = "oblien",
                    routineId = "sched_x_reply",
                    name = "X Auto Reply (حبيبي ي نجم)",
                    cronExpr = "*/2 * * * *",
                    intervalLabel = "Every 2 min",
                    enabled = true,
                    notifyPolicy = "action_or_error",
                    originChatId = "chat_x",
                    runCount = 16,
                    noopCount = 14,
                    actionCount = 2,
                    lastRunLabel = "11:04",
                    lastStatus = "noop",
                    lastSummary = "Replied to @l1911l0 on X",
                ),
                DaemonAutomationUi(
                    daemonId = "node_oblien",
                    daemonLabel = "oblien",
                    routineId = "sched_digest",
                    name = "Morning PR Digest",
                    cronExpr = "0 9 * * *",
                    intervalLabel = "Daily 09:00",
                    enabled = false,
                    notifyPolicy = "every_run",
                    runCount = 4,
                    noopCount = 0,
                    actionCount = 4,
                    lastRunLabel = "09:00",
                    lastStatus = "action",
                    lastSummary = "Summarized 3 merged PRs.",
                ),
            ),
            savedScripts = listOf(
                ReusableScriptItemUi(
                    id = "x_auto_reply",
                    name = "X Auto Reply",
                    description = "Monitors X notifications and replies only to new mentions with zero duplicate replies.",
                    target = "daemon",
                    runtime = "python3",
                    source = "print('{\"ok\": true, \"status\": \"no_new_replies\"}')",
                    daemonId = "node_oblien",
                    daemonLabel = "oblien",
                    defaultCron = "*/2 * * * *",
                    defaultNotifyPolicy = "action_or_error",
                    defaultArgsJson = """{"reply_text":"حبيبي ي نجم"}""",
                    runCount = 16,
                ),
            ),
            recentRuns = listOf(
                AutomationRunHistoryItemUi(
                    id = "run_action_1",
                    routineId = "sched_x_reply",
                    routineName = "X Auto Reply",
                    daemonLabel = "oblien",
                    status = "action",
                    timeLabel = "10:58",
                    summary = "Replied to 1 new mention (@l1911l0).",
                    isNoop = false,
                ),
                AutomationRunHistoryItemUi(
                    id = "run_noop_1",
                    routineId = "sched_x_reply",
                    routineName = "X Auto Reply",
                    daemonLabel = "oblien",
                    status = "noop",
                    timeLabel = "11:04",
                    summary = "Quiet check — no new replies.",
                    isNoop = true,
                ),
            ),
            workspaces = listOf(
                AutomationsWorkspaceOptionUi("node_oblien", "oblien", online = true),
            ),
        )

        // 1. Interactive EN verification + PNG snapshots (Active, Scripts, Schedule Form, History)
        runDesktopComposeUiTest(width = 430, height = 932) {
            setContent {
                CompositionLocalProvider(
                    LocalAppLocale provides "en",
                    LocalLayoutDirection provides LayoutDirection.Ltr,
                ) {
                    KiraTheme(dark = true) {
                        ScriptsAutomationsSheet(
                            state = sampleState,
                            initialTab = 0,
                            onRefresh = {},
                            onToggleRoutineEnabled = { _, rid, enabled -> pausedCalled = rid to enabled },
                            onUpdateNotifyPolicy = { _, rid, policy -> policyChanged = rid to policy },
                            onRunRoutineNow = { _, _ -> },
                            onDeleteRoutine = { _, _ -> },
                            onRunScriptNow = {},
                            onScheduleScript = { _, _, name, _, _, _ -> scheduledName = name },
                            onSaveScript = { _, _, _, _, _, _ -> },
                            onDeleteScript = {},
                            onDismiss = {},
                        )
                    }
                }
            }
            waitForIdle()
            onNodeWithTag("automations.routine.sched_x_reply").assertIsDisplayed()
            if (captureDir != null) {
                ImageIO.write(onAllNodes(isRoot()).onLast().captureToImage().toAwtImage(), "png", File(captureDir, "automations_active_en.png"))
            }

            // 1-tap Stop & Notify policy change
            onNodeWithTag("automations.routine.sched_x_reply.stop").performClick()
            waitForIdle()
            assertEquals("sched_x_reply" to false, pausedCalled)

            onNodeWithTag("automations.routine.sched_x_reply.policy.errors_only").performClick()
            waitForIdle()
            assertEquals("sched_x_reply" to "errors_only", policyChanged)

            // Switch to Scripts tab -> capture -> Schedule -> Activate
            onNodeWithTag("automations.tab.1").performClick()
            waitForIdle()
            onNodeWithTag("automations.script.x_auto_reply").assertIsDisplayed()
            if (captureDir != null) {
                ImageIO.write(onAllNodes(isRoot()).onLast().captureToImage().toAwtImage(), "png", File(captureDir, "automations_scripts_en.png"))
            }

            onNodeWithTag("automations.script.x_auto_reply.schedule").performClick()
            waitForIdle()
            onNodeWithTag("automations.schedule.form").assertIsDisplayed()
            if (captureDir != null) {
                ImageIO.write(onAllNodes(isRoot()).onLast().captureToImage().toAwtImage(), "png", File(captureDir, "automations_schedule_form_en.png"))
            }
            onNodeWithTag("automations.schedule.activate").performClick()
            waitForIdle()
            assertEquals("X Auto Reply", scheduledName)

            // Switch to History tab -> verify quiet check hidden by default, revealed on toggle
            onNodeWithTag("automations.tab.2").performClick()
            waitForIdle()
            onNodeWithTag("automations.history.run_action_1").assertIsDisplayed()
            onNodeWithTag("automations.history.run_noop_1").assertDoesNotExist()
            onNodeWithTag("automations.history.show-quiet").performClick()
            waitForIdle()
            onNodeWithTag("automations.history.run_noop_1").assertIsDisplayed()
        }

        // 2. Arabic RTL visual check of Scripts & Automations Hub
        runDesktopComposeUiTest(width = 430, height = 932) {
            setContent {
                CompositionLocalProvider(
                    LocalAppLocale provides "ar",
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                ) {
                    KiraTheme(dark = true) {
                        ScriptsAutomationsSheet(
                            state = sampleState,
                            initialTab = 0,
                            onRefresh = {},
                            onToggleRoutineEnabled = { _, _, _ -> },
                            onUpdateNotifyPolicy = { _, _, _ -> },
                            onRunRoutineNow = { _, _ -> },
                            onDeleteRoutine = { _, _ -> },
                            onRunScriptNow = {},
                            onScheduleScript = { _, _, _, _, _, _ -> },
                            onSaveScript = { _, _, _, _, _, _ -> },
                            onDeleteScript = {},
                            onDismiss = {},
                        )
                    }
                }
            }
            waitForIdle()
            onNodeWithTag("automations.routine.sched_x_reply").assertIsDisplayed()
            if (captureDir != null) {
                ImageIO.write(onAllNodes(isRoot()).onLast().captureToImage().toAwtImage(), "png", File(captureDir, "automations_active_ar.png"))
            }
        }

        // 3. ChatScreen verification: active-automation pill with 1-tap Stop, clean scheduled card with raw toggle,
        //    detached `running_on_workspace:oblien` pill, and `Save as script` action on code message!
        var stoppedFromChat: String? = null
        var savedFromChatId: String? = null
        runDesktopComposeUiTest(width = 430, height = 932) {
            setContent {
                CompositionLocalProvider(
                    LocalAppLocale provides "en",
                    LocalLayoutDirection provides LayoutDirection.Ltr,
                ) {
                    KiraTheme(dark = true) {
                        Box(Modifier.fillMaxSize().background(Kira.colors.surface)) {
                            ChatScreen(
                                state = ChatScreenState(
                                    activeChatId = "chat_x",
                                    activeRouteLabel = "Gemini 4 Helium",
                                    activeAutomations = listOf(
                                        ActiveChatAutomationUi(
                                            daemonId = "node_oblien",
                                            daemonLabel = "oblien",
                                            routineId = "sched_x_reply",
                                            name = "X Auto Reply",
                                            intervalLabel = "Every 2 min",
                                            noopCount = 14,
                                            actionCount = 2,
                                        ),
                                    ),
                                    messages = listOf(
                                        ChatMessageUi(
                                            id = "m1",
                                            isUser = false,
                                            text = "[[kira-schedule|daemon=oblien|title=X Auto Reply|status=ok|ts=11:04]]\nReplied to 1 new mention (@l1911l0).\n---kira-raw---\n{\"ok\":true,\"replied\":[\"@l1911l0\"]}",
                                            timestampLabel = "11:04 AM",
                                        ),
                                        ChatMessageUi(
                                            id = "m2",
                                            isUser = false,
                                            text = "Here is the monitoring script I prepared:\n```python\nprint('{\"ok\": true, \"status\": \"no_new_replies\"}')\n```",
                                            timestampLabel = "11:05 AM",
                                        ),
                                        ChatMessageUi(
                                            id = "m3",
                                            isUser = false,
                                            text = "Following @l1911l0 on X…",
                                            stateLabel = "running_on_workspace:oblien",
                                            timestampLabel = "11:06 AM",
                                        ),
                                    ),
                                ),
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
                                onOpenAutomations = {},
                                onStopChatAutomation = { _, rid -> stoppedFromChat = rid },
                                onSaveMessageAsScript = { msg -> savedFromChatId = msg.id },
                            )
                        }
                    }
                }
            }
            waitForIdle()
            onNodeWithTag("chat.active-automation-pill").assertIsDisplayed()
            onNodeWithTag("chat.active-automation-pill.stop").assertIsDisplayed()
            onNodeWithText("Replied to 1 new mention (@l1911l0).", substring = true).assertIsDisplayed()
            if (captureDir != null) {
                ImageIO.write(onAllNodes(isRoot()).onLast().captureToImage().toAwtImage(), "png", File(captureDir, "chat_automations_and_detach_en.png"))
            }

            onNodeWithTag("chat.active-automation-pill.stop").performClick()
            waitForIdle()
            assertEquals("sched_x_reply", stoppedFromChat)

            onNodeWithTag("chat.msg.m2.save-script").performClick()
            waitForIdle()
            assertEquals("m2", savedFromChatId)
        }
    }

    @Test
    fun updatableScheduleCardOpensPaginatedHistorySheetAndUpdatesPriorityAndRetention() {
        assertEquals(
            dev.kira.domain.notifications.NotificationPriority.HIGH,
            dev.kira.domain.notifications.NotificationPriority.fromWire("high"),
        )
        assertEquals(
            dev.kira.domain.notifications.NotificationPriority.MEDIUM,
            dev.kira.domain.notifications.NotificationPriority.fromWire(null),
        )
        assertEquals(
            dev.kira.domain.notifications.NotificationPriority.LOW,
            dev.kira.domain.notifications.NotificationPriority.fromWire("LOW"),
        )

        var openedScheduleId: String? = null
        var loadedMore = false
        var updatedPrio: String? = null
        var updatedCap: Int? = null
        runDesktopComposeUiTest(width = 430, height = 932) {
            setContent {
                CompositionLocalProvider(
                    LocalAppLocale provides "en",
                    LocalLayoutDirection provides LayoutDirection.Ltr,
                ) {
                    KiraTheme(dark = true) {
                        Box(Modifier.fillMaxSize().background(Kira.colors.surface)) {
                            ChatScreen(
                                state = ChatScreenState(
                                    activeChatId = "chat_sched",
                                    activeRouteLabel = "OpenCode Go",
                                    messages = listOf(
                                        ChatMessageUi(
                                            id = "m_sched_single",
                                            isUser = false,
                                            text = "[[kira-schedule|daemon=oblien|daemonId=node_oblien|scheduleId=sched_btc|title=BTC Price Alert|status=completed|priority=high|runs=7|ts=1798360000000]]\nBTC crossed $102,450 (+3.8%).",
                                            timestampLabel = "11:10 AM",
                                        ),
                                    ),
                                ),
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
                                onOpenScheduleHistory = { _, sid, _, _ -> openedScheduleId = sid },
                            )
                        }
                    }
                }
            }
            waitForIdle()
            onNodeWithTag("chat.msg.m_sched_single.schedule-history-btn").performClick()
            waitForIdle()
            assertEquals("sched_btc", openedScheduleId)
        }

        runDesktopComposeUiTest(width = 430, height = 932) {
            setContent {
                CompositionLocalProvider(
                    LocalAppLocale provides "en",
                    LocalLayoutDirection provides LayoutDirection.Ltr,
                ) {
                    KiraTheme(dark = true) {
                        ScheduleHistorySheet(
                            state = ScheduleHistorySheetUiState(
                                daemonId = "node_oblien",
                                daemonLabel = "oblien",
                                scheduleId = "sched_btc",
                                title = "BTC Price Alert",
                                priority = "medium",
                                maxStoredRuns = 50,
                                runs = listOf(
                                    AutomationRunHistoryItemUi("r1", "sched_btc", "BTC Price Alert", "oblien", "completed", "2m ago", "BTC $102,450"),
                                    AutomationRunHistoryItemUi("r2", "sched_btc", "BTC Price Alert", "oblien", "noop", "7m ago", "No price threshold crossed", isNoop = true),
                                ),
                                total = 25,
                                nextOffset = 2,
                                hasMore = true,
                            ),
                            onLoadMore = { loadedMore = true },
                            onUpdateSettings = { prio, cap ->
                                if (prio != null) updatedPrio = prio
                                if (cap != null) updatedCap = cap
                            },
                            onDismiss = {},
                        )
                    }
                }
            }
            waitForIdle()
            onNodeWithTag("schedule.history.priority.high").performClick()
            onNodeWithTag("schedule.history.cap.100").performClick()
            onNodeWithTag("schedule.history.load-more").performClick()
            waitForIdle()
            assertEquals("high", updatedPrio)
            assertEquals(100, updatedCap)
            assertTrue(loadedMore)
        }
    }

    @Test
    fun daemonPendingApprovalSurfacesInChatAndInboxAndResolvesViaSubmitDecision() = runTest {
        val secrets = InMemorySecretStore()
        val controller = KiraAppController(isolatedKira(testPlatform(tempDir, secrets)).koin, backgroundScope)
        try {
            val rt = assertNotNull(controller.start())
            val spaceId = rt.store.spaces.list().first().id
            val chat = rt.store.chats.create(spaceId, "Daemon HITL Test")
            controller.selectChat(chat.id)

            // Inject a live daemon approval (mirroring `approval_required` delta from `turn.poll`)
            val entry = KiraAppController.DaemonPendingApprovalEntry(
                daemonId = "node_oblien",
                daemonLabel = "oblien",
                effectId = "eff_exec_test_1",
                kind = "daemon.exec",
                target = "oblien (/root/workspace): ls -la",
                ceoJson = """{"tool":"daemon_workspace_exec","host":"oblien","args":{"command":"ls -la","cwd":"/root/workspace"}}""",
                chatId = chat.id,
                spaceId = spaceId,
                tainted = true,
            )
            controller.daemonPendingApprovals.value = mapOf(entry.effectId to entry)
            controller.refreshAll()

            val snap = controller.ui.first { it.chat.pendingApprovals.any { a -> a.effectId == "eff_exec_test_1" } }
            val chatCard = snap.chat.pendingApprovals.first { it.effectId == "eff_exec_test_1" }
            assertEquals("daemon.exec", chatCard.kind)
            assertTrue(chatCard.target.contains("/root/workspace"))
            assertTrue(chatCard.tainted)
            assertTrue(snap.memory.pendingApprovals.any { it.effectId == "eff_exec_test_1" })
            assertTrue(snap.chat.chats.first { it.id == chat.id }.hasPendingApproval)

            // Deciding against an unknown/offline daemon returns false cleanly without crashing.
            val (decided, _) = controller.decideDaemonEffectNow(rt, entry, approved = true)
            assertFalse(decided)
            // Removing upon resolution clears the approval card from both chat and approvals sheet.
            controller.daemonPendingApprovals.value = emptyMap()
            controller.refreshAll()
            val after = controller.ui.first { it.chat.pendingApprovals.none { a -> a.effectId == "eff_exec_test_1" } }
            assertFalse(after.memory.pendingApprovals.any { it.effectId == "eff_exec_test_1" })
        } finally {
            controller.shutdown()
        }
    }

    @Test
    fun bridgedPhoneToolDispatchesPreApprovedAndSuspendsOrExpiresNeedsApproval() = runTest {
        val secrets = InMemorySecretStore()
        val controller = KiraAppController(isolatedKira(testPlatform(tempDir, secrets)).koin, backgroundScope)
        try {
            val rt = assertNotNull(controller.start())
            val spaceId = rt.store.spaces.list().first().id
            val chat = rt.store.chats.create(spaceId, "Bridged MCP Test")
            controller.selectChat(chat.id)

            var executedCount = 0
            rt.effectDispatcher.registerExecutor("test.bridged_mcp") {
                executedCount++
                dev.kira.domain.tools.effects.DispatchResult.Succeeded("mcp-output-$executedCount")
            }
            var autoApproveMode = true
            rt.toolRegistry.register(
                object : dev.kira.domain.orchestrator.KiraTool {
                    override val name = "test_bridged_mcp_tool"
                    override val description = "Synthetic bridged MCP tool"
                    override val effectClass = dev.kira.domain.orchestrator.EffectClass.EXTERNAL_WRITE
                    override val scope = dev.kira.domain.orchestrator.ToolScope.MCP
                    override val inputSchema = kotlinx.serialization.json.buildJsonObject {}
                    override suspend fun invoke(
                        ctx: dev.kira.domain.orchestrator.ToolContext,
                        args: kotlinx.serialization.json.JsonObject,
                    ): dev.kira.domain.orchestrator.ToolOutcome = dev.kira.domain.orchestrator.ToolOutcome.ProposedEffect(
                        request = dev.kira.domain.tools.effects.EffectRequest(
                            spaceId = ctx.spaceId,
                            runId = ctx.runId,
                            kind = "test.bridged_mcp",
                            tool = name,
                            target = "t3code/t3_thread_read",
                            args = args,
                            trustedTarget = autoApproveMode,
                            autoApproveTrusted = autoApproveMode,
                        ),
                        displaySummary = "Call MCP tool t3_thread_read on t3code",
                    )
                },
            )

            // 1. PreApproved bridged tool MUST dispatch immediately and return real output (never requires_approval!).
            val (preJson, preErr) = controller.executeBridgedPhoneTool(
                rt = rt,
                sid = dev.kira.core.model.SpaceId(spaceId),
                cid = dev.kira.core.model.ChatId(chat.id),
                daemonId = "node_oblien",
                turnId = "turn_bridged_pre_1",
                userMsgId = "u1",
                userText = "read thread",
                assistantMsgId = "a1",
                toolName = "test_bridged_mcp_tool",
                args = kotlinx.serialization.json.buildJsonObject {},
            )
            assertFalse(preErr, "PreApproved bridged call should succeed: $preJson")
            assertTrue(preJson.contains("succeeded") && preJson.contains("mcp-output-1"), "Expected dispatched output, got: $preJson")
            assertEquals(1, executedCount)

            // 2. NeedsApproval bridged tool MUST surface in chat UI, wait for Approve, dispatch, and return real output.
            autoApproveMode = false
            val needsDeferred = backgroundScope.async(Dispatchers.Default) {
                controller.executeBridgedPhoneTool(
                    rt = rt,
                    sid = dev.kira.core.model.SpaceId(spaceId),
                    cid = dev.kira.core.model.ChatId(chat.id),
                    daemonId = "node_oblien",
                    turnId = "turn_bridged_ask_2",
                    userMsgId = "u2",
                    userText = "send msg",
                    assistantMsgId = "a2",
                    toolName = "test_bridged_mcp_tool",
                    args = kotlinx.serialization.json.buildJsonObject {},
                    approvalTimeoutMs = 15_000L,
                )
            }
            val pendingSnap = controller.ui.first { ui ->
                ui.chat.pendingApprovals.any { it.kind == "test.bridged_mcp" }
            }
            val pendingCard = pendingSnap.chat.pendingApprovals.first { it.kind == "test.bridged_mcp" }
            assertTrue(pendingSnap.chat.chats.first { it.id == chat.id }.hasPendingApproval, "Chat row must show hasPendingApproval=true")
            controller.approveEffect(pendingCard.effectId)
            val (askJson, askErr) = needsDeferred.await()
            assertFalse(askErr, "Approved bridged call should succeed: $askJson")
            assertTrue(askJson.contains("succeeded") && askJson.contains("mcp-output-2"), "Got: $askJson")
            assertEquals(2, executedCount)

            // 3. Timed-out NeedsApproval bridged tool MUST expire cleanly so late approval cannot execute.
            val (expJson, expErr) = withContext(Dispatchers.Default) {
                controller.executeBridgedPhoneTool(
                    rt = rt,
                    sid = dev.kira.core.model.SpaceId(spaceId),
                    cid = dev.kira.core.model.ChatId(chat.id),
                    daemonId = "node_oblien",
                    turnId = "turn_bridged_timeout_3",
                    userMsgId = "u3",
                    userText = "send msg",
                    assistantMsgId = "a3",
                    toolName = "test_bridged_mcp_tool",
                    args = kotlinx.serialization.json.buildJsonObject {},
                    approvalTimeoutMs = 80L,
                )
            }
            assertTrue(expErr, "Timed out bridged call must return error: $expJson")
            assertTrue(expJson.contains("expired"), "Timed out bridged call must expire: $expJson")
            assertEquals(2, executedCount, "Expired bridged call must not execute")
        } finally {
            controller.shutdown()
        }
    }

    @Test
    fun unsentDraftIndicatorPersistsAcrossChatsHidesIncognitoTextAndClearsOnDelete() = runTest {
        val secrets = InMemorySecretStore()
        val controller = KiraAppController(isolatedKira(testPlatform(tempDir, secrets)).koin, backgroundScope)
        try {
            val rt = assertNotNull(controller.start())
            val spaceId = rt.store.spaces.list().first().id
            val chatA = rt.store.chats.create(spaceId, "Draft Chat A")
            val privChat = rt.store.chats.create(spaceId, "Private Draft", incognito = true)
            controller.refreshAll()

            // Normal chat: draft indicator + snippet appear, survive switching chats, and clear on delete.
            controller.selectChat(chatA.id)
            controller.updateChatDraft("Follow up on oblien deploy")
            controller.flushChatDrafts()
            val withDraft = controller.ui.first { ui ->
                ui.chat.chats.firstOrNull { it.id == chatA.id }?.hasDraft == true
            }
            val itemA = withDraft.chat.chats.first { it.id == chatA.id }
            assertEquals("Follow up on oblien deploy", itemA.draftPreview)

            // Private/incognito chat: shows hasDraft=true while in-memory session is active, but NEVER leaks draftPreview!
            controller.selectChat(privChat.id)
            controller.updateChatDraft("Top secret private note")
            controller.flushChatDrafts()
            val withPriv = controller.ui.first { ui ->
                ui.chat.chats.firstOrNull { it.id == privChat.id }?.hasDraft == true
            }
            val privItem = withPriv.chat.chats.first { it.id == privChat.id }
            assertTrue(privItem.hasDraft)
            assertEquals(null, privItem.draftPreview, "Incognito chat must NEVER expose draft snippet in Chats list")
            assertEquals(null, rt.store.settings.get("chat.draft.${privChat.id}"), "Incognito draft must NOT persist to SQLCipher")

            // Clearing draft text clears indicator immediately.
            controller.selectChat(chatA.id)
            controller.updateChatDraft("")
            val clearedSnap = controller.ui.first { ui ->
                ui.chat.chats.firstOrNull { it.id == chatA.id }?.hasDraft == false
            }
            assertEquals(null, clearedSnap.chat.chats.first { it.id == chatA.id }.draftPreview)

            // Re-type draft then delete chat -> persisted key must be cleaned up!
            controller.updateChatDraft("Will be deleted")
            controller.flushChatDrafts()
            controller.deleteChats(listOf(chatA.id))
            controller.ui.first { ui -> ui.chat.chats.none { it.id == chatA.id } }
            assertEquals(null, rt.store.settings.get("chat.draft.${chatA.id}"))
        } finally {
            controller.shutdown()
        }
    }

    @Test
    fun staleRunningThreadStatusAutoHealsOnStartupAndEffectiveThreadStatusGuardsIdleChats() = runTest {
        val secrets = InMemorySecretStore()
        val completedChatId: String
        val interruptedChatId: String
        val emptyStaleChatId: String

        // Launch #1: Seed three chats stuck at thread_status = "running" with no active daemon/local turn.
        val c1 = KiraAppController(isolatedKira(testPlatform(tempDir, secrets)).koin, backgroundScope)
        try {
            val rt1 = assertNotNull(c1.start())
            val spaceId = rt1.store.spaces.list().first().id

            val completedChat = rt1.store.chats.create(spaceId, "Stuck Completed Thread")
            val u1 = rt1.store.messages.insertUserMessage(completedChat.id, "u-heal-1", "hi").message
            val a1 = rt1.store.messages.startAssistant(completedChat.id, parentId = u1.id, routeId = "main", clientMsgId = "a-heal-1")
            rt1.store.messages.reconcileDaemonTurn(a1.id, "All done!", finalState = "complete")
            rt1.store.chats.updateThreadMeta(completedChat.id, "running", null)
            completedChatId = completedChat.id

            val interruptedChat = rt1.store.chats.create(spaceId, "Stuck Interrupted Thread")
            val u2 = rt1.store.messages.insertUserMessage(interruptedChat.id, "u-heal-2", "run").message
            rt1.store.messages.startAssistant(interruptedChat.id, parentId = u2.id, routeId = "main", clientMsgId = "a-heal-2")
            rt1.store.chats.updateThreadMeta(interruptedChat.id, "running", null)
            interruptedChatId = interruptedChat.id

            val emptyStaleChat = rt1.store.chats.create(spaceId, "Stuck Empty Thread")
            rt1.store.chats.updateThreadMeta(emptyStaleChat.id, "running", null)
            emptyStaleChatId = emptyStaleChat.id
        } finally {
            c1.shutdown()
        }

        // Launch #2: Startup reconciliation MUST automatically heal all 3 stale "running" chats.
        val c2 = KiraAppController(isolatedKira(testPlatform(tempDir, secrets)).koin, backgroundScope)
        try {
            val rt2 = assertNotNull(c2.start())
            assertEquals("completed", rt2.store.chats.get(completedChatId)?.thread_status)
            assertEquals("failed", rt2.store.chats.get(interruptedChatId)?.thread_status)
            assertEquals("idle", rt2.store.chats.get(emptyStaleChatId)?.thread_status)

            // Defensive refreshAll() healing: if a chat with a completed assistant message somehow gets
            // marked "running" later, refreshAll() heals it to "completed" immediately.
            rt2.store.chats.updateThreadMeta(completedChatId, "running", null)
            c2.refreshAll()
            val healedSnap = c2.ui.first { ui ->
                ui.chat.chats.firstOrNull { it.id == completedChatId }?.threadStatus == "completed"
            }
            val healedItem = healedSnap.chat.chats.first { it.id == completedChatId }
            assertEquals("completed", healedItem.threadStatus)
            assertEquals("completed", effectiveThreadStatus(healedItem))
            assertEquals("completed", rt2.store.chats.get(completedChatId)?.thread_status)

            // UI guard (`effectiveThreadStatus`):
            // - Chat WITH messages + stale threadStatus="running" + streaming=false + activeRunLabel=null -> NEVER "running"!
            assertEquals(
                "idle",
                effectiveThreadStatus(
                    ChatListItemUi(
                        id = "stale-ui",
                        title = "Stale",
                        spaceName = "Personal",
                        hasMessages = true,
                        streaming = false,
                        activeRunLabel = null,
                        threadStatus = "running",
                    ),
                ),
            )
            // - Newly spawned EMPTY thread (`hasMessages=false`, `threadStatus="running"`) -> still shows "running".
            assertEquals(
                "running",
                effectiveThreadStatus(
                    ChatListItemUi(
                        id = "fresh-spawn",
                        title = "Fresh",
                        spaceName = "Personal",
                        hasMessages = false,
                        streaming = false,
                        activeRunLabel = null,
                        threadStatus = "running",
                    ),
                ),
            )
        } finally {
            c2.shutdown()
        }
    }

    @Test
    fun blankReplyTerminalDaemonEventClearsPersistedAndDetachedRunningState() = runTest {
        val secrets = InMemorySecretStore()
        val controller = KiraAppController(isolatedKira(testPlatform(tempDir, secrets)).koin, backgroundScope)
        try {
            val rt = assertNotNull(controller.start())
            val spaceId = rt.store.spaces.list().first().id
            val chat = rt.store.chats.create(spaceId, "Blank Reply Failure Thread")
            val userMsg = rt.store.messages.insertUserMessage(chat.id, "u-blank-1", "do task").message
            val assistantMsg = rt.store.messages.startAssistant(
                chatId = chat.id,
                parentId = userMsg.id,
                routeId = "main",
                clientMsgId = "daemon-turn:turn_blank_fail_1",
            )
            rt.store.chats.updateThreadMeta(chat.id, "running", null)
            controller.registerPersistedDaemonTurnLocked(
                rt,
                KiraAppController.PersistedDaemonTurnEntry(
                    assistantMsgId = assistantMsg.id,
                    daemonId = "node_oblien",
                    daemonLabel = "oblien",
                    turnId = "turn_blank_fail_1",
                    chatId = chat.id,
                    spaceId = spaceId,
                    triggerMsgId = userMsg.id,
                    modelId = "gemini-4-helium",
                ),
            )
            controller.draftLock.withLock {
                controller.markDetachedDaemonTurnLocked(chat.id, assistantMsg.id, "oblien")
            }

            // Deliver a terminal daemon turn event with completely BLANK full_reply & body (e.g. cancelled/failed before tokens).
            val targetChatId = controller.applyDaemonTurnTerminalEventLocked(
                rt = rt,
                daemonId = "node_oblien",
                eventSeq = 99L,
                spaceId = spaceId,
                originChatId = chat.id,
                turnId = "turn_blank_fail_1",
                turnAssistantMsgId = assistantMsg.id,
                turnFullReply = "",
                body = "",
                isFailed = true,
                turnCanContinue = false,
            )
            assertEquals(chat.id, targetChatId)
            assertTrue(
                controller.loadPersistedDaemonTurnsLocked(rt).isEmpty(),
                "Persisted daemon turn MUST be cleared even when terminal replyText is blank",
            )
            assertEquals(
                "interrupted",
                rt.store.messages.get(assistantMsg.id)?.state,
                "Streaming assistant placeholder MUST transition out of streaming on blank terminal event",
            )
            assertEquals(
                "failed",
                rt.store.chats.get(chat.id)?.thread_status,
                "Chat thread_status MUST NOT remain stuck in running after blank failed daemon turn",
            )

            controller.refreshAll()
            val after = controller.ui.first { ui ->
                ui.chat.chats.firstOrNull { it.id == chat.id }?.let { !it.streaming && it.activeRunLabel == null } == true
            }
            val item = after.chat.chats.first { it.id == chat.id }
            assertFalse(item.streaming)
            assertEquals(null, item.activeRunLabel)
            assertEquals("failed", effectiveThreadStatus(item))
        } finally {
            controller.shutdown()
        }
    }

    @Test
    fun detachedDaemonTurnLabelMatchesByChatIdAndStreamingWritesDoNotSpamStoreChanges() = runTest {
        val secrets = InMemorySecretStore()
        val controller = KiraAppController(isolatedKira(testPlatform(tempDir, secrets)).koin, backgroundScope)
        try {
            val rt = assertNotNull(controller.start())
            val spaceId = rt.store.spaces.list().first().id
            val chat = rt.store.chats.create(spaceId, "Detached Label & Quiet Streaming Test")
            val userMsg = rt.store.messages.insertUserMessage(chat.id, "u-quiet-1", "stream reply").message
            val assistantMsg = rt.store.messages.startAssistant(
                chatId = chat.id,
                parentId = userMsg.id,
                routeId = "main",
                clientMsgId = "daemon-turn:turn_quiet_1",
            )
            val runRow = rt.store.runs.start(chat.id, userMsg.id)

            // 1. Verify detached daemon turn labels resolve by chatId (fixing the historical assistantMsg.id key mismatch).
            controller.draftLock.withLock {
                controller.markDetachedDaemonTurnLocked(chat.id, assistantMsg.id, "oblien")
            }
            controller.refreshAll()
            val detachedSnap = controller.ui.first { ui ->
                ui.chat.chats.firstOrNull { it.id == chat.id }?.activeRunLabel == "oblien"
            }
            val detachedItem = detachedSnap.chat.chats.first { it.id == chat.id }
            assertTrue(detachedItem.streaming, "Detached daemon turn must surface streaming=true in chat list")
            assertEquals("oblien", detachedItem.activeRunLabel)
            assertEquals("running", effectiveThreadStatus(detachedItem))

            controller.draftLock.withLock {
                controller.clearDetachedDaemonTurnLocked(assistantMsg.id)
            }
            controller.refreshAll()
            val clearedSnap = controller.ui.first { ui ->
                ui.chat.chats.firstOrNull { it.id == chat.id }?.activeRunLabel == null
            }
            assertFalse(clearedSnap.chat.chats.first { it.id == chat.id }.streaming)

            // 2. Verify streaming checkpoints and quiet mid-turn tool/thread-meta writes emit ZERO store.changes ticks
            //    so active daemon streaming never triggers full-DB ~30-query refreshAll() loops on iOS.
            val changesBefore = rt.store.changes.value
            rt.store.messages.checkpoint(assistantMsg.id, idx = 0L, kind = "text", body = "Streaming chunk 1...")
            rt.store.messages.checkpoint(assistantMsg.id, idx = 0L, kind = "text", body = "Streaming chunk 1... chunk 2...")
            val tc = rt.store.runs.startToolCall(runRow.id, "daemon_exec", """{"cmd":"ls"}""", tainted = false, quiet = true)
            rt.store.runs.finishToolCall(tc.id, spaceId, "succeeded", resultPartRef = null, durationMs = 42L, quiet = true)
            rt.store.chats.updateThreadMeta(chat.id, "completed", "Finished quietly", quiet = true)
            assertEquals(
                changesBefore,
                rt.store.changes.value,
                "Mid-turn streaming checkpoints and quiet tool/meta writes MUST NOT increment store.changes",
            )
            // Verify the writes actually persisted in SQLCipher despite being quiet.
            val persistedText = rt.store.messages.parts(assistantMsg.id).firstOrNull { it.kind == "text" }?.body
            assertEquals("Streaming chunk 1... chunk 2...", persistedText)
            assertEquals("succeeded", rt.store.runs.toolCalls(runRow.id).firstOrNull { it.id == tc.id }?.status)
            assertEquals("completed", rt.store.chats.get(chat.id)?.thread_status)
        } finally {
            controller.shutdown()
        }
    }
}
