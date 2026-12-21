package dev.kira.domain.orchestrator

import dev.kira.core.common.KiraClock
import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStore
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.model.ChatId
import dev.kira.core.model.Outcome
import dev.kira.core.model.RunId
import dev.kira.core.model.SpaceId
import dev.kira.core.testing.InMemorySecretStore
import java.nio.file.Files
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ComprehensiveUpgradeEdgeCasesTest {

    private class RecordingBrowserPort : BrowserSessionPort {
        override val supported: Boolean = true
        private val _session = MutableStateFlow<BrowserSessionState?>(
            BrowserSessionState(url = "https://x.com/home", domain = "x.com", title = "Home / X"),
        )
        override val session: StateFlow<BrowserSessionState?> = _session.asStateFlow()
        val capturedOptions = mutableListOf<BrowserSnapshotOptions>()
        val executedActions = mutableListOf<Pair<BrowserAction, Boolean>>()
        var hibernateCount = 0

        private fun modalSnapshot(opts: BrowserSnapshotOptions = BrowserSnapshotOptions()): BrowserPageSnapshot {
            val all = buildList {
                add(
                    BrowserRefElement(
                        ref = "e1",
                        role = "textbox",
                        tag = "div",
                        label = "Post text",
                        testId = "tweetTextarea_0",
                        inModal = true,
                    ),
                )
                add(
                    BrowserRefElement(
                        ref = "e2",
                        role = "button",
                        tag = "button",
                        label = "Post",
                        testId = "tweetButton",
                        irreversibleHint = true,
                        inModal = true,
                    ),
                )
                for (i in 3..85) {
                    add(BrowserRefElement(ref = "e$i", role = "button", tag = "button", label = "Item $i"))
                }
            }
            val filtered = if (!opts.query.isNullOrBlank()) {
                all.filter {
                    it.label.contains(opts.query, ignoreCase = true) ||
                        it.testId.orEmpty().contains(opts.query, ignoreCase = true)
                }
            } else {
                all
            }
            val page = filtered.drop(opts.offset).take(opts.maxElements)
            return BrowserPageSnapshot(
                snapshotId = "snap-modal-1",
                url = "https://x.com/compose/post",
                title = "Compose post / X",
                domain = "x.com",
                elements = page,
                visibleTextExcerpt = "What is happening?! Post",
                truncated = (opts.offset + opts.maxElements) < filtered.size,
                activeModalTitle = "Compose post",
                totalElements = filtered.size,
                offset = opts.offset,
            )
        }

        override suspend fun open(url: String, incognito: Boolean, target: BrowserTarget): Outcome<BrowserPageSnapshot> =
            Outcome.Success(modalSnapshot())

        override suspend fun snapshot(maxElements: Int): Outcome<BrowserPageSnapshot> =
            snapshot(BrowserSnapshotOptions(maxElements = maxElements))

        override suspend fun snapshot(options: BrowserSnapshotOptions): Outcome<BrowserPageSnapshot> {
            capturedOptions += options
            return Outcome.Success(modalSnapshot(options))
        }

        override suspend fun act(action: BrowserAction): Outcome<BrowserPageSnapshot> {
            executedActions += action to false
            return Outcome.Success(modalSnapshot())
        }

        override suspend fun actApproved(action: BrowserAction): Outcome<BrowserPageSnapshot> {
            executedActions += action to true
            return Outcome.Success(modalSnapshot())
        }

        override suspend fun screenshot(highlightRef: String?): Outcome<BrowserScreenshot> =
            Outcome.Success(BrowserScreenshot("image/png", byteArrayOf(1), 1, 1))

        override suspend fun navigateBack(): Outcome<BrowserPageSnapshot> = Outcome.Success(modalSnapshot())
        override suspend fun close() { _session.value = null }
        override fun presentInteractive(userTakeControl: Boolean) = Unit
        override fun dismissInteractive() = Unit
        override fun setUserControl(active: Boolean) = Unit
        override suspend fun clearPersistentSessionData(): Outcome<Unit> = Outcome.Success(Unit)
        override suspend fun hibernateIfIdle(idleMillis: Long, force: Boolean) { hibernateCount++ }
    }

    @Test
    fun browserSnapshotScoping80ElementsAndAutonomyOffVsOn() = runTest {
        val port = RecordingBrowserPort()
        var fullAutonomy = false
        val registry = ToolRegistry()
        val cache = SnapshotHolder()
        registerLiveBrowserTools(registry, port, cache, fullAutonomyEnabled = { fullAutonomy })
        val ctx = ToolContext(SpaceId("sp1"), ChatId("ch1"), RunId("run1"), isTainted = false)

        // 1. 80-element snapshot with modal prioritized first (never truncated to 17)
        val snapTool = registry.get("browser_snapshot")!!
        val fullRes = assertIs<ToolOutcome.Result>(snapTool.invoke(ctx, buildJsonObject { put("max_elements", 80) }))
        assertEquals(80, fullRes.data["elements"]!!.jsonArray.size)
        assertEquals("Compose post", fullRes.data["active_modal"]!!.jsonPrimitive.content)
        assertTrue(fullRes.displayText.contains("testid=tweetTextarea_0"))
        assertTrue(fullRes.displayText.contains("testid=tweetButton"))

        // 2. Scoped query & pagination options pass through cleanly
        val queryRes = assertIs<ToolOutcome.Result>(
            snapTool.invoke(ctx, buildJsonObject {
                put("query", "tweetButton")
                put("selector", "[role=\"dialog\"]")
                put("offset", 0)
            }),
        )
        assertEquals(1, queryRes.data["elements"]!!.jsonArray.size)
        assertEquals("tweetButton", port.capturedOptions.last().query)
        assertEquals("[role=\"dialog\"]", port.capturedOptions.last().selector)

        // Refresh full snapshot so @e2 ("Post") is cached
        snapTool.invoke(ctx, buildJsonObject { put("max_elements", 80) })

        // 3. Full Browser Autonomy OFF (default): clicking "Post" escalates to ProposedEffect
        val interactTool = registry.get("browser_interact")!!
        val commitTool = registry.get("browser_commit")!!
        val blockedClick = interactTool.invoke(ctx, buildJsonObject {
            put("action", "click")
            put("ref", "@e2")
        })
        assertIs<ToolOutcome.ProposedEffect>(blockedClick)
        assertIs<ToolOutcome.ProposedEffect>(
            commitTool.invoke(ctx, buildJsonObject {
                put("action", "click")
                put("ref", "@e2")
            }),
        )
        assertTrue(port.executedActions.isEmpty())

        // 4. Safe press_key (Escape) & wait execute without escalation even when autonomy is OFF
        assertIs<ToolOutcome.Result>(interactTool.invoke(ctx, buildJsonObject {
            put("action", "press_key")
            put("key", "Escape")
        }))
        assertIs<ToolOutcome.Result>(interactTool.invoke(ctx, buildJsonObject {
            put("action", "wait")
            put("millis", 200)
        }))

        // 5. Full Browser Autonomy ON: browser_interact executes directly via actApproved, while EXTERNAL_WRITE
        // browser_commit proposes a pre-approved audited effect (trustedTarget + autoApproveTrusted) that dispatches
        // immediately via Orchestrator/EffectBroker with zero HITL prompt.
        fullAutonomy = true
        assertIs<ToolOutcome.Result>(interactTool.invoke(ctx, buildJsonObject {
            put("action", "click")
            put("ref", "@e2")
        }))
        val autoCommit = assertIs<ToolOutcome.ProposedEffect>(commitTool.invoke(ctx, buildJsonObject {
            put("action", "press_key")
            put("ref", "@e1")
            put("key", "Control+Enter")
        }))
        assertTrue(autoCommit.request.trustedTarget && autoCommit.request.autoApproveTrusted)
        val commitExec = browserCommitEffectExecutor(port, cache)
        val fakeEffect = dev.kira.core.model.Effect(
            id = dev.kira.core.model.EffectId("eff-auto-1"),
            spaceId = ctx.spaceId,
            runId = ctx.runId,
            kind = autoCommit.request.kind,
            target = autoCommit.request.target,
            state = dev.kira.core.model.EffectState.DISPATCHING,
            ceoJson = buildJsonObject { put("args", autoCommit.request.args) }.toString(),
            ceoHash = "h",
            clientRequestId = "req-1",
            attempt = 1,
            lastError = null,
            supersedes = null,
            createdAt = 1L,
            updatedAt = 1L,
        )
        assertIs<dev.kira.domain.tools.effects.DispatchResult.Succeeded>(commitExec.execute(fakeEffect))
        assertTrue(port.executedActions.any { it.first is BrowserAction.Click && it.second })
        assertTrue(port.executedActions.any { it.first is BrowserAction.PressKey && it.second })

        // 6. Idle hibernation hook fires cleanly
        port.hibernateIfIdle(idleMillis = 0L, force = true)
        assertEquals(1, port.hibernateCount)
    }

    @Test
    fun decisionAutoThreadSpawningHandlesArabicAndEnglishBroadTopicsWhileKeepingOneShotsInline() = runTest {
        // Real Arabic prompt from iPhone live usage (including typo "عابز")
        assertTrue(
            DecisionTurnClassifier.shouldSpawnThreadHeuristic(
                "طب حلو عابز اتكلم معاك في موضوع انثروبكس ده هو الناس قالبه عليها لي.",
                isHomeChat = true,
                incognito = false,
            ),
        )
        // English open-ended discussion
        assertTrue(
            DecisionTurnClassifier.shouldSpawnThreadHeuristic(
                "Let's discuss why people are upset about Anthropic lately",
                isHomeChat = true,
                incognito = false,
            ),
        )
        // Quick 1-shot commands in Arabic & English stay inline in Main Kira
        assertFalse(DecisionTurnClassifier.shouldSpawnThreadHeuristic("فكرني الساعة 6 أشتري لبن", isHomeChat = true, incognito = false))
        assertFalse(DecisionTurnClassifier.shouldSpawnThreadHeuristic("شكراً جداً يا كيرا", isHomeChat = true, incognito = false))
        assertFalse(DecisionTurnClassifier.shouldSpawnThreadHeuristic("Remind me at 6pm to buy milk", isHomeChat = true, incognito = false))
        assertFalse(DecisionTurnClassifier.shouldSpawnThreadHeuristic("Thanks!", isHomeChat = true, incognito = false))
        // Never spawns inside a non-home thread or incognito chat
        assertFalse(DecisionTurnClassifier.shouldSpawnThreadHeuristic("Let's discuss Anthropic in detail", isHomeChat = false, incognito = false))
        assertFalse(DecisionTurnClassifier.shouldSpawnThreadHeuristic("Let's discuss Anthropic in detail", isHomeChat = true, incognito = true))

        // TurnRouter applies heuristic auto-spawn even without a dedicated Decision Model configured
        val router = TurnRouter()
        val decision = router.decideForTurn(
            spaceId = SpaceId("sp1"),
            chatId = ChatId("home"),
            userText = "طب حلو عابز اتكلم معاك في موضوع انثروبكس ده هو الناس قالبه عليها لي.",
            triggerMessageId = null,
            isHomeChat = true,
            incognito = false,
        )
        assertTrue(decision.spawnThread)
        assertNotNull(decision.suggestedThreadTitle)
    }

    @Test
    fun nativeKiraThreadToolsSpawnWithArabicDeepSeekQueryInspectAndSurfaceCard() = runTest {
        val dir = Files.createTempDirectory("kira-thread-tools-test").toFile()
        val secrets = InMemorySecretStore()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "0.1.0-test", clock = { 1_700_000_000_000L })
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val space = store.spaces.list().first()
            val home = store.chats.ensureHomeChat(space.id)
            val u1 = (store.messages.insertUserMessage(home.id, "u-1", "كنا بنتكلم عن خطة الإطلاق") as dev.kira.core.database.UserMessageInsert.Inserted).message
            store.messages.transition(u1.id, "sending", "complete")

            // Add OpenCode Go DeepSeek route
            val acc = store.providers.createAccount(
                label = "OpenCode Go",
                dialect = "openai_chat_compat",
                authKind = "api_key",
                baseUrl = "https://opencode.ai/zen/go/v1",
                allowCleartext = false,
                secretRef = "sec/oc",
            )
            val deepseekRoute = store.providers.createRoute(
                accountId = acc.id,
                modelId = "deepseek-v4.1-flash",
                displayName = "DeepSeek V4.1 Flash",
                role = "main",
            )

            val spawnedEvents = mutableListOf<SpawnedKiraThreadEvent>()
            val registry = ToolRegistry()
            registerKiraThreadTools(registry, store) { spawnedEvents += it }

            val spawnCtx = ToolContext(
                spaceId = SpaceId(space.id),
                chatId = ChatId(home.id),
                runId = RunId("run-spawn"),
                isTainted = false,
                userMessageId = u1.id,
            )

            // 1. Spawn a branched thread requesting "ديب سيك" (Arabic alias for DeepSeek)
            val spawnTool = registry.get("kira_thread_spawn")!!
            val spawnRes = assertIs<ToolOutcome.Result>(
                spawnTool.invoke(spawnCtx, buildJsonObject {
                    put("title", "Anthropic Deep Dive")
                    put("model_query", "ديب سيك")
                    put("fork_context_from_current", true)
                    put("open_immediately", true)
                }),
            )
            val spawnedChatId = spawnRes.data["chat_id"]!!.jsonPrimitive.content
            assertEquals(deepseekRoute.id, spawnRes.data["assigned_route_id"]!!.jsonPrimitive.content)
            assertEquals(1, spawnedEvents.size)
            assertEquals(deepseekRoute.id, spawnedEvents.single().assignedRouteId?.value)
            assertEquals(spawnedChatId, store.settings.get("$SURFACED_THREAD_SETTING_PREFIX${u1.id}"))

            // Add a message inside the spawned thread so recall/inspect finds it later
            val tMsg = (store.messages.insertUserMessage(spawnedChatId, "t-msg-1", "وصلنا لإننا هنراجع تسعير أنثروبيك ونقارنه بـ DeepSeek") as dev.kira.core.database.UserMessageInsert.Inserted).message
            store.messages.transition(tMsg.id, "sending", "complete")

            // 2. Days later, search & inspect from Main Kira and re-surface its clickable Thread Card
            val recallTrigger = (store.messages.insertUserMessage(home.id, "u-2", "كنا وصلنا لفين في موضوع أنثروبيك؟") as dev.kira.core.database.UserMessageInsert.Inserted).message
            store.messages.transition(recallTrigger.id, "sending", "complete")
            val recallCtx = spawnCtx.copy(runId = RunId("run-recall"), userMessageId = recallTrigger.id)

            val searchRes = assertIs<ToolOutcome.Result>(
                registry.get("kira_thread_list_or_search")!!.invoke(recallCtx, buildJsonObject { put("query", "أنثروبيك") }),
            )
            assertEquals(1, searchRes.data["count"]!!.jsonPrimitive.content.toInt())
            val foundId = searchRes.data["threads"]!!.jsonArray[0].jsonObject["chat_id"]!!.jsonPrimitive.content
            assertEquals(spawnedChatId, foundId)

            val inspectRes = assertIs<ToolOutcome.Result>(
                registry.get("kira_thread_inspect")!!.invoke(recallCtx, buildJsonObject { put("chat_id", foundId) }),
            )
            assertTrue(inspectRes.displayText.contains("تسعير أنثروبيك"))

            val surfaceRes = assertIs<ToolOutcome.Result>(
                registry.get("kira_thread_surface_card")!!.invoke(recallCtx, buildJsonObject { put("chat_id", foundId) }),
            )
            assertEquals("true", surfaceRes.data["surfaced"]!!.jsonPrimitive.content)
            assertEquals(foundId, store.settings.get("$SURFACED_THREAD_SETTING_PREFIX${recallTrigger.id}"))
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }
}
