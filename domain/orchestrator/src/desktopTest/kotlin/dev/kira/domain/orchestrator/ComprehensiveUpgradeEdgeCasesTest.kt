package dev.kira.domain.orchestrator

import dev.kira.browser.core.BrowserAction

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
            val query = opts.query
            val filtered = if (!query.isNullOrBlank()) {
                all.filter {
                    it.label.contains(query, ignoreCase = true) ||
                        it.testId.orEmpty().contains(query, ignoreCase = true)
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

    @Test fun nestedThreadHierarchyPreservesParentLineageAndRelayAndMcpScriptExecution() = runTest {
        val dir = Files.createTempDirectory("kira-nested-relay-script").toFile()
        val secrets = InMemorySecretStore()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val space = store.spaces.list().first()
            val chat1 = store.chats.ensureHomeChat(space.id)
            val relayLog = mutableListOf<KiraThreadRelayRequest>()
            val registry = ToolRegistry()
            registerKiraThreadTools(
                registry = registry,
                store = store,
                agentRelay = { req ->
                    relayLog += req
                    KiraThreadRelayResult(delivered = true, replyText = "Specialist reply from ${req.targetChatId.value}")
                },
            )

            // 1. Chat 1 spawns Chat 2 -> parent_chat_id must be Chat 1
            val ctx1 = ToolContext(SpaceId(space.id), ChatId(chat1.id), RunId("r1"), isTainted = false)
            val spawn2 = assertIs<ToolOutcome.Result>(
                registry.get("kira_thread_spawn")!!.invoke(ctx1, buildJsonObject { put("title", "Chat 2") }),
            )
            val chat2Id = spawn2.data["chat_id"]!!.jsonPrimitive.content
            assertEquals(chat1.id, store.chats.get(chat2Id)!!.parent_chat_id)

            // 2. Chat 2 spawns Chat 3 -> parent_chat_id must be Chat 2 (NOT flattened to Chat 1!)
            val ctx2 = ToolContext(SpaceId(space.id), ChatId(chat2Id), RunId("r2"), isTainted = false)
            val spawn3 = assertIs<ToolOutcome.Result>(
                registry.get("kira_thread_spawn")!!.invoke(ctx2, buildJsonObject { put("title", "Chat 3") }),
            )
            val chat3Id = spawn3.data["chat_id"]!!.jsonPrimitive.content
            assertEquals(chat2Id, store.chats.get(chat3Id)!!.parent_chat_id)

            // 3. Chat 2 asks Chat 3 synchronously via kira_thread_ask; self-calls are blocked
            val askRes = assertIs<ToolOutcome.Result>(
                registry.get("kira_thread_ask")!!.invoke(
                    ctx2,
                    buildJsonObject {
                        put("chat_id", chat3Id)
                        put("message", "Summarize PR #808")
                    },
                ),
            )
            assertTrue(askRes.displayText.contains("Specialist reply from $chat3Id"))
            assertEquals(1, relayLog.size)
            assertTrue(relayLog.single().synchronous)

            val selfAsk = assertIs<ToolOutcome.Error>(
                registry.get("kira_thread_ask")!!.invoke(
                    ctx2,
                    buildJsonObject {
                        put("chat_id", chat2Id)
                        put("message", "Loop")
                    },
                ),
            )
            assertEquals("self_relay_blocked", selfAsk.code)

            // 4. Register a fake MCP read tool and execute it inside ScriptToolService via short name "t3_thread_read"
            val fakeMcpRead = object : KiraTool {
                override val name = "mcp_t3srv_t3_thread_read"
                override val description = "Read a thread"
                override val inputSchema = buildJsonObject { put("type", "object") }
                override val effectClass = EffectClass.EXTERNAL_READ
                override val scope = ToolScope.MCP
                override suspend fun invoke(ctx: ToolContext, args: kotlinx.serialization.json.JsonObject): ToolOutcome {
                    val tid = args["threadId"]?.jsonPrimitive?.content.orEmpty()
                    return ToolOutcome.Result(
                        data = buildJsonObject { put("threadId", tid); put("latest", "All checks green") },
                        displayText = """{"threadId":"$tid","latest":"All checks green"}""",
                    )
                }
            }
            registry.register(fakeMcpRead)

            val broker = dev.kira.security.net.EgressBroker(
                dev.kira.security.net.DestinationPolicy(),
                dev.kira.security.net.EgressLogSink { _ -> },
            )
            val scriptService = ScriptToolService(
                store = store,
                broker = broker,
                toolLookup = { registry.get(it) },
                allToolsLookup = { registry.allTools() },
            )
            val saved = scriptService.saveScript(
                id = "read_pos_thread",
                name = "read_pos_thread",
                description = "Reads latest message from a T3 thread via MCP",
                target = "mcp",
                stepsJson = """[{"kind":"mcp_call","tool":"t3_thread_read","args":{"threadId":"{{thread_id}}"}},{"kind":"extract","json_path":"latest"}]""",
                inputSchemaJson = """{"type":"object","properties":{"thread_id":{"type":"string"}}}""",
            ).let { assertIs<dev.kira.core.model.Outcome.Success<dev.kira.domain.orchestrator.SavedScriptTool>>(it).value }

            val scriptOut = scriptService.executeScript(
                script = saved,
                args = buildJsonObject { put("thread_id", "pos-42") },
                ctx = ctx2,
            )
            assertTrue(scriptOut.ok, "MCP script step failed: ${scriptOut.error}")
            assertEquals("All checks green", scriptOut.output)

            // 3. Attaching a generated image onto an assistant message BEFORE streaming TEXT checkpoints must NEVER collide with idx 0 or 1
            val imgUser = (store.messages.insertUserMessage(ctx2.chatId.value, "u-img-test", "generate an icon") as dev.kira.core.database.UserMessageInsert.Inserted).message
            val asst = store.messages.startAssistant(
                chatId = ctx2.chatId.value,
                parentId = imgUser.id,
                routeId = null,
                clientMsgId = "asst-img-test",
            )
            val attIdx = store.messages.attachPart(asst.id, "attachment", "kira-image-deadbeef.png", "sha256-deadbeef")
            assertTrue(attIdx >= 2L, "assistant attachment idx must stay >= 2 to avoid TEXT(0)/REASONING(1) checkpoint overwrite, got $attIdx")
            store.messages.checkpoint(asst.id, 0L, "text", "Here is your generated icon.")
            store.messages.checkpoint(asst.id, 1L, "reasoning_summary", "Called image_generate")
            val parts = store.messages.parts(asst.id)
            assertTrue(parts.any { it.kind == "text" && it.body == "Here is your generated icon." }, "text part missing: $parts")
            assertTrue(parts.any { it.kind == "attachment" && it.ref == "sha256-deadbeef" }, "attachment part was overwritten: $parts")
            broker.close()
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun explicitNewChatNeverDuplicatesHiddenParentContextAndParentDeletePromoteVsCascade() = runTest {
        // 1. Explicit EN & AR new-chat creation requests MUST NOT trigger Decision auto-spawn heuristic
        assertTrue(DecisionTurnClassifier.isExplicitNewChatRequest("عايزك تكريت شات جديد علشان اتكلم معاك في موضوع عن البيزنس"))
        assertFalse(
            DecisionTurnClassifier.shouldSpawnThreadHeuristic(
                "عايزك تكريت شات جديد علشان اتكلم معاك في موضوع عن البيزنس",
                isHomeChat = true,
                incognito = false,
            ),
        )
        assertTrue(DecisionTurnClassifier.isExplicitNewChatRequest("Please create a new chat so we can discuss business"))
        assertFalse(
            DecisionTurnClassifier.shouldSpawnThreadHeuristic(
                "Please create a new chat so we can discuss business",
                isHomeChat = true,
                incognito = false,
            ),
        )

        val dir = Files.createTempDirectory("kira-spawn-tree-edge-cases").toFile()
        val secrets = InMemorySecretStore()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val space = store.spaces.list().first()
            val home = store.chats.ensureHomeChat(space.id)
            val u1 = (store.messages.insertUserMessage(home.id, "u-explicit-1", "عايزك تكريت شات جديد عن البيزنس") as dev.kira.core.database.UserMessageInsert.Inserted).message
            store.messages.transition(u1.id, "sending", "complete")

            val registry = ToolRegistry()
            registerKiraThreadTools(registry, store)
            val spawnTool = registry.get("kira_thread_spawn")!!
            val ctx = ToolContext(SpaceId(space.id), ChatId(home.id), RunId("r-spawn"), isTainted = false, userMessageId = u1.id)

            // 2. Calling kira_thread_spawn twice on the same triggering user message MUST deduplicate (max 1 child chat per turn)
            val first = assertIs<ToolOutcome.Result>(spawnTool.invoke(ctx, buildJsonObject { put("title", "موضوع بيزنس") }))
            val second = assertIs<ToolOutcome.Result>(spawnTool.invoke(ctx, buildJsonObject { put("title", "موضوع بيزنس ثاني") }))
            val bizChatId = first.data["chat_id"]!!.jsonPrimitive.content
            assertEquals(bizChatId, second.data["chat_id"]!!.jsonPrimitive.content, "duplicate chat created for same user message")
            assertEquals("true", second.data["reused_existing"]!!.jsonPrimitive.content)
            assertEquals("false", first.data["open_immediately"]!!.jsonPrimitive.content)

            // 3. Parent context carryover is stored invisibly in settings (ZERO visible 'Branched thread context:' message!)
            val bizMsgs = store.messages.list(bizChatId)
            assertTrue(bizMsgs.isEmpty(), "branched chat must not contain a visible context seed message, found $bizMsgs")
            val hiddenCtx = store.settings.get("$THREAD_PARENT_CONTEXT_PREFIX$bizChatId")
            assertNotNull(hiddenCtx, "hidden parent context carryover must be saved for LLM system-prompt injection")
            assertTrue(hiddenCtx.contains("البيزنس"))

            // 4. Parent deletion rules: build tree home -> A -> B -> C
            val chatA = store.chats.create(space.id, title = "A", parentChatId = home.id)
            val chatB = store.chats.create(space.id, title = "B", parentChatId = chatA.id)
            val chatC = store.chats.create(space.id, title = "C", parentChatId = chatB.id)
            assertEquals(2, store.chats.descendantIds(space.id, chatA.id).size)

            // 4a. Delete B only (cascadeChildren = false) -> C is promoted to A, zero orphans!
            store.chats.trash(chatB.id, cascadeChildren = false)
            assertEquals("trashed", store.chats.get(chatB.id)!!.state)
            assertEquals("active", store.chats.get(chatC.id)!!.state)
            assertEquals(chatA.id, store.chats.get(chatC.id)!!.parent_chat_id)

            // 4b. Delete A with cascade (cascadeChildren = true) -> both A and promoted child C are trashed!
            store.chats.trash(chatA.id, cascadeChildren = true)
            assertEquals("trashed", store.chats.get(chatA.id)!!.state)
            assertEquals("trashed", store.chats.get(chatC.id)!!.state)
            assertEquals("active", store.chats.get(home.id)!!.state)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }
}
