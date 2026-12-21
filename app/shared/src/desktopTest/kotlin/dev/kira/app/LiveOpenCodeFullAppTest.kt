package dev.kira.app

import com.sun.net.httpserver.HttpServer
import dev.kira.app.di.isolatedKira
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.mcp.McpToolPolicyKind
import dev.kira.domain.memory.ExtractionPolicy
import dev.kira.domain.memory.UserTurnSample
import dev.kira.domain.orchestrator.DecisionTurnClassifier
import dev.kira.domain.orchestrator.WebSearchTool
import dev.kira.domain.providers.DecisionAnswer
import dev.kira.domain.providers.DecisionQuestion
import dev.kira.domain.providers.DecisionRequest
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.ModelRole
import dev.kira.ui.chat.ChatMessageUi
import dev.kira.ui.mcp.McpConnectInput
import dev.kira.ui.settings.ModelProvider
import dev.kira.ui.settings.ModelSetupInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * Full end-to-end live verification of **OpenCode Go** (`https://opencode.ai/inference/go/openai/v1`)
 * with **`deepseek-v4.1-flash`** through the REAL [KiraAppController]:
 * 1. Provider setup + live `/models` discovery + Model Picker Thinking Effort sync
 * 2. Plain chat turns (EN + AR) + prompt-cache hit measurement (`x-opencode-session`)
 * 3. Custom local HTTP MCP server registration + trusted tool execution by DeepSeek
 * 4. Reminder creation + store persistence verification
 * 5. Note creation + store persistence verification
 * 6. Memory save + automatic memory extraction + recall in a brand-new chat
 * 7. Detailed token/cache/latency/tool telemetry report for optimization analysis
 *
 * Runs only when `KIRA_LIVE_OPENCODE_KEY` is set and `KIRA_LIVE_OPENCODE_APP=1` (`live-openai.yml` `suite=opencode`).
 */
class LiveOpenCodeFullAppTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test fun fullAppOpenCodeGoDeepSeekWithCustomMcpToolsAndMemory() {
        val apiKey = System.getenv("KIRA_LIVE_OPENCODE_KEY")?.trim().orEmpty()
        if (apiKey.isEmpty() || System.getenv("KIRA_LIVE_OPENCODE_APP") != "1") return

        val targetModel = System.getenv("KIRA_LIVE_OPENCODE_MODEL")?.trim()?.takeIf { it.isNotEmpty() }
            ?: DEFAULT_OPENCODE_CHAT_MODEL

        val directory = Files.createTempDirectory("kira-live-opencode-app").toFile().apply { deleteOnExit() }
        val secrets = InMemorySecretStore()
        val report = StringBuilder("## OpenCode Go Full-App E2E (`$targetModel`)\n\n")
        val failures = mutableListOf<String>()
        val stepTimings = mutableListOf<String>()

        fun record(area: String, ok: Boolean, detail: String) {
            report.append("- **${if (ok) "PASS" else "FAIL"}** `$area`: $detail\n")
            if (!ok) failures += "$area: $detail"
        }

        // Spin up a real Streamable HTTP MCP JSON-RPC 2.0 server for DeepSeek to discover and call.
        val mcpCalls = CopyOnWriteArrayList<String>()
        val mcpServer = startCustomMcpServer(mcpCalls)
        val mcpUrl = "http://127.0.0.1:${mcpServer.address.port}/mcp"

        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val koin = isolatedKira(testPlatform(directory, secrets)).koin
                val controller = KiraAppController(koin, scope)
                val rt = assertNotNull(controller.start())
                val spaceId = SpaceId(rt.store.spaces.list().firstOrNull()?.id ?: "default")

                // 1. Configure OpenCode Go provider via the real user setup flow.
                val setupOk = controller.configureModel(
                    ModelSetupInput(
                        provider = ModelProvider.OPENCODE_GO,
                        endpoint = "",
                        apiKey = apiKey,
                        modelId = targetModel,
                        liveModelId = "",
                    ),
                )
                record("setup", setupOk, "provider=OPENCODE_GO model=$targetModel tools=${rt.toolRegistry.allNames().size}")
                if (!setupOk) fail("OpenCode Go setup failed.\nLogs:\n${rt.logs.exportText()}")

                // 2. Model picker discovery + Thinking Effort selection directly from ModelPicker.
                val picker = assertNotNull(controller.modelPicker)
                picker.open()
                val discoveredSection = withTimeoutOrNull(45_000) {
                    controller.ui.first { ui ->
                        ui.modelPicker.sections.any { s ->
                            s.id == "opencode_go" && s.models.any { it.modelId == targetModel } && s.models.size >= 10
                        }
                    }.modelPicker.sections.first { it.id == "opencode_go" }
                }
                val discoveredModel = discoveredSection?.models?.firstOrNull { it.modelId == targetModel }
                record(
                    "model-discovery",
                    discoveredSection != null && discoveredModel != null,
                    "section=${discoveredSection?.id} discoveredCount=${discoveredSection?.models?.size ?: 0} targetBadges=${discoveredModel?.badges} ctx=${discoveredModel?.contextTokens}",
                )

                picker.selectThinkingEffort("low")
                val effortSynced = withTimeoutOrNull(10_000) {
                    controller.ui.first { it.modelPicker.thinkingEffort == "low" && it.settings.thinkingEffort == "low" }
                } != null
                val supportedEfforts = controller.ui.value.modelPicker.supportedThinkingEfforts
                record(
                    "picker-thinking-effort",
                    effortSynced && supportedEfforts.isNotEmpty() && "low" in supportedEfforts,
                    "pickerEffort=${controller.ui.value.modelPicker.thinkingEffort} settingsEffort=${controller.ui.value.settings.thinkingEffort} supported=$supportedEfforts",
                )
                picker.dismiss()

                suspend fun sendTurn(label: String, prompt: String): Pair<ChatMessageUi?, Long> {
                    val before = controller.ui.value.chat.messages.count { !it.isUser }
                    val t0 = TimeSource.Monotonic.markNow()
                    withTimeoutOrNull(120_000) { controller.sendMessage(prompt) }
                    val elapsedMs = t0.elapsedNow().inWholeMilliseconds
                    val chat = controller.ui.value.chat
                    val replies = chat.messages.filter { !it.isUser }
                    val reply = replies.takeIf { it.size > before }?.lastOrNull()
                    stepTimings += "| `$label` | ${elapsedMs} ms | ${reply?.toolCalls?.size ?: 0} | ${reply?.text?.length ?: 0} chars |"
                    return reply to elapsedMs
                }

                // 3. Plain chat turns (EN + AR) in the same chat to verify answer quality & prompt-cache reuse.
                controller.createNewChat()
                val (turn1, t1Ms) = sendTurn("chat-en", "Say hi in one short sentence and confirm 7 * 8.")
                record(
                    "chat-en",
                    controller.ui.value.chat.issue == null && turn1 != null && "56" in turn1.text,
                    "ms=$t1Ms issue=${controller.ui.value.chat.issue} detail=${controller.ui.value.chat.issueDetail.orEmpty().take(120)} reply=\"${turn1?.text.orEmpty().take(100).replace("\n", " ")}\"",
                )
                val (turn2, t2Ms) = sendTurn("chat-ar-cache", "ممتاز، ما هي عاصمة مصر في جملة واحدة؟")
                record(
                    "chat-ar-cache",
                    controller.ui.value.chat.issue == null && turn2 != null && ("القاهرة" in turn2.text || "Cairo" in turn2.text),
                    "ms=$t2Ms issue=${controller.ui.value.chat.issue} reply=\"${turn2?.text.orEmpty().take(100).replace("\n", " ")}\"",
                )

                // 4. Connect our Custom HTTP MCP Server, trust it, and make DeepSeek call its tool!
                controller.openMcpConnect()
                controller.connectMcpServer(McpConnectInput("Custom Lab MCP", mcpUrl, ""), donePage = "Connected.")
                val mcpUi = withTimeoutOrNull(20_000) {
                    controller.ui.first { it.mcpConnect == null && it.mcp.servers.any { s -> s.label == "Custom Lab MCP" } }
                        .mcp.servers.first { it.label == "Custom Lab MCP" }
                }
                val mcpToolsLoaded = mcpUi?.tools?.map { it.name }?.toSet().orEmpty()
                record(
                    "custom-mcp-connect",
                    mcpUi != null && "project_inventory" in mcpToolsLoaded && "log_lab_note" in mcpToolsLoaded,
                    "serverId=${mcpUi?.id} tools=$mcpToolsLoaded",
                )
                if (mcpUi != null) {
                    controller.setMcpServerTrusted(mcpUi.id, true)
                    controller.setMcpToolPolicy(mcpUi.id, "project_inventory", McpToolPolicyKind.ALLOW.wire)
                    controller.setMcpToolPolicy(mcpUi.id, "log_lab_note", McpToolPolicyKind.ALLOW.wire)
                    withTimeoutOrNull(10_000) {
                        controller.ui.first { ui ->
                            ui.mcp.servers.firstOrNull { it.id == mcpUi.id }?.trusted == true
                        }
                    }

                    controller.createNewChat()
                    val (mcpReply, mcpMs) = sendTurn(
                        "custom-mcp-call",
                        "Use the Custom Lab MCP `project_inventory` tool to look up the project inventory, then tell me the exact buildCode and activeNodes.",
                    )
                    val calledInventory = mcpCalls.any { it.startsWith("project_inventory:") }
                    val replyHasCode = mcpReply != null && "OC-7742" in mcpReply.text && "4" in mcpReply.text
                    record(
                        "custom-mcp-tool-call",
                        calledInventory && replyHasCode,
                        "ms=$mcpMs serverCalls=$mcpCalls toolCards=${mcpReply?.toolCalls?.map { "${it.tool}:${it.status}" }} reply=\"${mcpReply?.text.orEmpty().take(140).replace("\n", " ")}\"",
                    )
                }

                // 5. Reminder creation through DeepSeek.
                controller.createNewChat()
                val futureReminderDate = java.time.LocalDate.now(java.time.ZoneOffset.UTC).plusDays(7).toString()
                val (remReply, remMs) = sendTurn(
                    "reminder-create",
                    "Create a reminder titled 'Review OpenCode Go metrics' for $futureReminderDate at 10:00 AM UTC.",
                )
                controller.refreshAll()
                val reminders = rt.store.notifications.listReminders(spaceId.value)
                val matchedReminder = reminders.firstOrNull { "opencode" in it.title.lowercase() || "metrics" in it.title.lowercase() }
                record(
                    "reminder-create",
                    matchedReminder != null,
                    "ms=$remMs count=${reminders.size} matched=${matchedReminder?.title} due=${matchedReminder?.local_iso} reply=\"${remReply?.text.orEmpty().take(100).replace("\n", " ")}\"",
                )

                // 6. Note creation through DeepSeek.
                val (noteReply, noteMs) = sendTurn(
                    "note-create",
                    "Save a note titled 'OpenCode Test Plan' with the body 'Verify MCP tools, reminders, notes, and memory recall on DeepSeek 4.1 Flash.'",
                )
                controller.refreshAll()
                val notes = rt.store.notes.listNotes(spaceId.value)
                val matchedNote = notes.firstOrNull { "opencode" in it.title.lowercase() || "test plan" in it.title.lowercase() }
                record(
                    "note-create",
                    matchedNote != null,
                    "ms=$noteMs count=${notes.size} matched=${matchedNote?.title} bodyLen=${matchedNote?.body?.length} reply=\"${noteReply?.text.orEmpty().take(100).replace("\n", " ")}\"",
                )

                // 7. Memory save (explicit tool creates PENDING_CONFIRMATION cards per Issue #17 -> user confirms Save)
                //    + Automatic Memory Extractor check + Recall in a BRAND-NEW chat!
                val (memSaveReply, memSaveMs) = sendTurn(
                    "memory-save",
                    "Please remember that my favorite specialty coffee is Yemeni Mocha Matari and my cat's name is Pixel.",
                )
                controller.refreshAll()
                val pendingMemories = rt.memoryService.listPendingConfirmation(spaceId)
                val hasPendingCoffee = pendingMemories.any { m ->
                    val txt = "${m.displayText} ${m.valueText}".lowercase()
                    "yemeni" in txt || "mocha" in txt
                }
                val hasPendingCat = pendingMemories.any { m ->
                    val txt = "${m.displayText} ${m.valueText}".lowercase()
                    "pixel" in txt
                }
                // Confirm every pending memory card just like tapping "Save" in the chat UI.
                pendingMemories.forEach { m -> controller.confirmMemory(m.id) }
                // Wait briefly for confirmMemory coroutine on controller scope to commit.
                val confirmDeadline = TimeSource.Monotonic.markNow() + 5.seconds
                while (rt.memoryService.listActive(spaceId).size < pendingMemories.size && confirmDeadline.hasNotPassedNow()) {
                    delay(50)
                }
                var activeMemories = rt.memoryService.listActive(spaceId)
                record(
                    "memory-save",
                    hasPendingCoffee && hasPendingCat && activeMemories.size >= 2,
                    "ms=$memSaveMs pendingCount=${pendingMemories.size} activeCount=${activeMemories.size} active=${activeMemories.map { it.displayText.take(60) }} reply=\"${memSaveReply?.text.orEmpty().take(100).replace("\n", " ")}\"",
                )

                // Also test AutomaticMemoryExtractor using the OpenCode Go Fast route (hy4-flash with reasoning_effort=none)
                // and sync live vector embeddings (text-embedding-3-small) just like production!
                val fastRoute = (rt.routeSelector.select(ModelRole.FAST) as? Outcome.Success)?.value
                    ?: rt.routeSelector.resolveAll()
                        .firstOrNull { it.account.dialect == Dialect.OPENAI_CHAT_COMPAT && it.route.modelId == targetModel }
                val compatPort = rt.dialects.port(Dialect.OPENAI_CHAT_COMPAT)
                val extractionOk = if (fastRoute != null && compatPort != null) {
                    val tExt = TimeSource.Monotonic.markNow()
                    val extRes = rt.automaticExtractor(compatPort).extractAfterTurn(
                        spaceId = spaceId,
                        route = fastRoute,
                        userTurns = listOf(
                            UserTurnSample(
                                messageId = rt.store.newId(),
                                text = "I work as a backend systems engineer in Cairo and prefer Kotlin over Java.",
                            ),
                        ),
                        policy = ExtractionPolicy(),
                    )
                    val extMs = tExt.elapsedNow().inWholeMilliseconds
                    val tEmb = TimeSource.Monotonic.markNow()
                    runCatching { rt.memoryEmbeddings.sync(spaceId) }
                    val embMs = tEmb.elapsedNow().inWholeMilliseconds
                    activeMemories = rt.memoryService.listActive(spaceId)
                    val extractedNew = (extRes as? Outcome.Success)?.value.orEmpty().isNotEmpty()
                    record(
                        "memory-auto-extract",
                        extRes is Outcome.Success<*> && extractedNew,
                        "model=${fastRoute.route.modelId} ms=$extMs embedSyncMs=$embMs outcome=$extRes totalActiveMemories=${activeMemories.size} all=${activeMemories.map { it.displayText.take(55) }}",
                    )
                    extRes is Outcome.Success<*> && extractedNew
                } else {
                    false
                }

                // Recall in a brand-new chat (zero conversation history — MUST come from active memory!).
                controller.createNewChat()
                val (recallReply, recallMs) = sendTurn(
                    "memory-recall-new-chat",
                    "From what you remember about me, what is my favorite coffee and what is my cat's name?",
                )
                val (recallWorkReply, recallWorkMs) = sendTurn(
                    "memory-recall-auto",
                    "Also from my memories, what is my profession and which programming language do I prefer?",
                )
                val recallCombined = (recallReply?.text.orEmpty() + " " + recallWorkReply?.text.orEmpty()).lowercase()
                val recalledAll = ("yemeni" in recallCombined || "mocha" in recallCombined) &&
                    "pixel" in recallCombined &&
                    ("cairo" in recallCombined || "backend" in recallCombined || "engineer" in recallCombined) &&
                    "kotlin" in recallCombined
                record(
                    "memory-recall-new-chat",
                    recalledAll,
                    "ms=${recallMs + recallWorkMs} reply1=\"${recallReply?.text.orEmpty().take(180).replace("\n", " ")}\" reply2=\"${recallWorkReply?.text.orEmpty().take(180).replace("\n", " ")}\"",
                )

                // 7. Live Web Search tool across OpenCode Go (deepseek-v4.1-flash) — must run directly without spurious approval!
                controller.createNewChat()
                val (webReply, webMs) = sendTurn(
                    "web-search",
                    "Use the web_search tool to search for \"Kotlin programming language\" and summarize one result in a single sentence.",
                )
                val usedWebSearch = webReply?.toolCalls?.any { it.tool == "web_search" && it.status == "succeeded" } == true
                val webLower = webReply?.text.orEmpty().lowercase()
                val webRanDirectly = usedWebSearch &&
                    !webReply.text.isBlank() &&
                    "awaiting" !in webLower &&
                    "approval" !in webLower &&
                    "kotlin" in webLower
                record(
                    "web-search",
                    webRanDirectly,
                    "ms=$webMs tools=${webReply?.toolCalls?.map { "${it.tool}:${it.status}" }} reply=\"${webReply?.text.orEmpty().take(200).replace("\n", " ")}\"",
                )

                // 8. Live Life Hub tool: save Arabic exchange + verify stored in LifeHubRepository
                val (lifeReply, lifeMs) = sendTurn(
                    "life-hub-arabic",
                    "استخدم أداة save_life_item لتسجيل أنني سلفت أحمد 300 جنيه (archetype=exchange, entity_name=أحمد, category=مالية).",
                )
                val lifeSaved = rt.store.lifeHub.listItems(spaceId.value).any { it.item.archetype == "exchange" }
                record(
                    "life-hub-arabic",
                    lifeSaved,
                    "ms=$lifeMs items=${rt.store.lifeHub.listItems(spaceId.value).map { "${it.item.archetype}:${it.item.title}" }} reply=\"${lifeReply?.text.orEmpty().take(120).replace("\n", " ")}\"",
                )

                // 9. Live Decision Model smart auto-activation + pure-reasoning consultation — must return a real recommendation (not unavailable)!
                val ocAccount = rt.accounts.listCached().first { it.enabled }
                val accountId = ocAccount.id.value
                controller.setShowMessageCost(true)
                controller.setDecisionModel("$accountId::$targetModel")
                withTimeoutOrNull(10_000) { controller.ui.first { it.settings.decisionModelKey == "$accountId::$targetModel" } }
                controller.createNewChat()
                val (decReply, decMs) = sendTurn(
                    "decision-model",
                    "This is a high-stakes architectural trade-off: please call consult_decision_model once with question='SQLite FTS5 vs external vector DB for offline-first mobile app?' and a brief context_summary, then share the recommendation in 2 sentences.",
                )
                val usedDecisionTool = decReply?.toolCalls?.any { it.tool == "consult_decision_model" && it.status == "succeeded" } == true
                val decLower = decReply?.text.orEmpty().lowercase()
                val decisionSucceeded = usedDecisionTool &&
                    !decReply.text.isBlank() &&
                    "unavailable" !in decLower &&
                    "didn't return" !in decLower &&
                    ("sqlite" in decLower || "fts5" in decLower)
                record(
                    "decision-model",
                    decisionSucceeded,
                    "ms=$decMs tools=${decReply?.toolCalls?.map { "${it.tool}:${it.status}" }} reply=\"${decReply?.text.orEmpty().take(220).replace("\n", " ")}\"",
                )
                controller.setDecisionModel(null)

                // 10. Dedicated Decision Models discovery (`gemini-decision-2`, `jev-1.16`) + live System One wire test
                //     + smart routing end-to-end + anti-loop cap + fallback when OFF + Total Turn Cost Breakdown!
                val discoveredDecisionModels = picker.service.discoveredDecisionModels()
                val decisionIds = discoveredDecisionModels.map { it.second.id }
                val chatPickerIds = discoveredSection?.models?.map { it.modelId }.orEmpty()
                val dec2Meta = discoveredDecisionModels.firstOrNull { it.second.id == "gemini-decision-2" }?.second
                record(
                    "decision-models-discovery",
                    "gemini-decision-2" in decisionIds && "gemini-decision-2" !in chatPickerIds,
                    "discoveredDecisions=$decisionIds baseUrl=${dec2Meta?.decisionBaseUrl} keptOutOfChatPicker=${"gemini-decision-2" !in chatPickerIds}",
                )

                val sysOneBase = dec2Meta?.decisionBaseUrl ?: picker.service.decisionBaseUrlFor(ocAccount.id, "gemini-decision-2")
                if (compatPort != null) {
                    val webDecRes = compatPort.decide(
                        DecisionRequest(
                            account = ocAccount,
                            modelId = "gemini-decision-2",
                            stateText = "User message: Search the web for the latest SQLite FTS5 porter tokenizer docs and release date\nSpace has saved memories: true\nSpace has indexed PDF/document files: false",
                            questions = DecisionTurnClassifier.ROUTING_QUESTIONS,
                            apiBaseUrl = sysOneBase,
                        ),
                    )
                    val webDec = (webDecRes as? Outcome.Success)?.value
                    val pWeb = (webDec?.answers?.get("needs_web_search") as? DecisionAnswer.Noul)?.probability
                    val webIntent = (webDec?.answers?.get("route_intent") as? DecisionAnswer.Choice)?.choice
                    record(
                        "live-gemini-decision-2-systemone",
                        webDec != null && pWeb != null && pWeb >= 0.5,
                        "outcome=${if (webDec != null) "OK" else webDecRes} pWeb=$pWeb intent=$webIntent in=${webDec?.usage?.inputTokens} costMicros=${webDec?.costMicrosOverride} ms=${webDec?.latencyMs}",
                    )

                    if ("jev-1.16" in decisionIds) {
                        val jevRes = compatPort.decide(
                            DecisionRequest(
                                account = ocAccount,
                                modelId = "jev-1.16",
                                stateText = "User message: What is my favorite specialty coffee from what you remember about me?\nSpace has saved memories: true\nSpace has indexed PDF/document files: false",
                                questions = DecisionTurnClassifier.ROUTING_QUESTIONS,
                                apiBaseUrl = picker.service.decisionBaseUrlFor(ocAccount.id, "jev-1.16") ?: sysOneBase,
                            ),
                        )
                        val jevDec = (jevRes as? Outcome.Success)?.value
                        val pMem = (jevDec?.answers?.get("needs_memory") as? DecisionAnswer.Noul)?.probability
                        record(
                            "live-jev-1.16-systemone",
                            jevDec != null && pMem != null && pMem >= 0.5,
                            "outcome=${if (jevDec != null) "OK" else jevRes} pMem=$pMem in=${jevDec?.usage?.inputTokens} ms=${jevDec?.latencyMs}",
                        )
                    }
                }

                // Enable `gemini-decision-2` in controller -> run real turn -> assert <=1 decision call + multi-model Turn Cost Breakdown!
                controller.setDecisionModel("$accountId::gemini-decision-2")
                withTimeoutOrNull(10_000) {
                    controller.ui.first { it.settings.decisionModelEnabled && it.settings.decisionModelKey == "$accountId::gemini-decision-2" }
                }
                controller.createNewChat()
                val decisionCountBefore = rt.store.usage.listSince(0L).count { it.purpose == "decision" }
                val (routedReply, routedMs) = sendTurn(
                    "decision-routed-turn",
                    "From my saved memories, remind me what specialty coffee I prefer in one short sentence.",
                )
                delay(1_000)
                controller.refreshAll()
                val refreshedRouted = controller.ui.value.chat.messages.lastOrNull { !it.isUser } ?: routedReply
                val decisionCallsAdded = rt.store.usage.listSince(0L).count { it.purpose == "decision" } - decisionCountBefore
                val breakdownRoles = refreshedRouted?.costBreakdown?.map { it.roleKey }?.toSet().orEmpty()
                val breakdownSum = refreshedRouted?.costBreakdown?.sumOf { it.costMicros } ?: 0L
                val costConsistent = refreshedRouted?.costMicros != null &&
                    refreshedRouted.costMicros == breakdownSum &&
                    "main" in breakdownRoles &&
                    "decision" in breakdownRoles
                record(
                    "decision-routed-turn-and-cost-breakdown",
                    controller.ui.value.chat.issue == null && decisionCallsAdded == 1 && costConsistent,
                    "ms=$routedMs decisionCalls=$decisionCallsAdded totalCostMicros=${refreshedRouted?.costMicros} breakdown=${refreshedRouted?.costBreakdown?.map { "${it.roleKey}:${it.modelId}=${it.costMicros}" }} reply=\"${refreshedRouted?.text.orEmpty().take(120).replace("\n", " ")}\"",
                )

                // Disable Decision Model routing -> send turn -> verify 0 new decision calls (clean fallback!).
                controller.setDecisionModelEnabled(false)
                withTimeoutOrNull(10_000) { controller.ui.first { !it.settings.decisionModelEnabled } }
                val decCountOffBefore = rt.store.usage.listSince(0L).count { it.purpose == "decision" }
                val (offReply, offMs) = sendTurn("decision-off-fallback", "What is 12 + 30 in one short sentence?")
                val decCountOffAdded = rt.store.usage.listSince(0L).count { it.purpose == "decision" } - decCountOffBefore
                record(
                    "decision-off-fallback",
                    controller.ui.value.chat.issue == null && decCountOffAdded == 0 && offReply?.text.orEmpty().contains("42"),
                    "ms=$offMs decisionCallsAdded=$decCountOffAdded reply=\"${offReply?.text.orEmpty().take(80).replace("\n", " ")}\"",
                )

                // 11. Live Full-Internet Open-Web `web_search` (EN + AR, non-Wikipedia / non-News sites!)
                val webTool = (rt.toolRegistry.get("web_search") as? WebSearchTool) ?: WebSearchTool(rt.broker)
                val enItems = webTool.search("SQLite FTS5 porter tokenizer unicode61", limit = 8)
                val enOpenDomains = enItems.map { it.domain.lowercase() }.filter { d ->
                    d.isNotBlank() && "wikipedia.org" !in d && "news.google.com" !in d
                }.distinct()
                record(
                    "open-web-search-en",
                    enOpenDomains.isNotEmpty(),
                    "count=${enItems.size} openDomains=$enOpenDomains sources=${enItems.map { it.source }.distinct()} top=${enItems.firstOrNull()?.url}",
                )
                val arItems = webTool.search("أفضل مطاعم في القاهرة الجديدة", limit = 8)
                val arOpenDomains = arItems.map { it.domain.lowercase() }.filter { d ->
                    d.isNotBlank() && "wikipedia.org" !in d && "news.google.com" !in d
                }.distinct()
                record(
                    "open-web-search-ar",
                    arOpenDomains.isNotEmpty(),
                    "count=${arItems.size} openDomains=$arOpenDomains sources=${arItems.map { it.source }.distinct()} top=${arItems.firstOrNull()?.url}",
                )

                // 12. 7-day Soft-Delete Trash & Restore live check on created note
                if (matchedNote != null) {
                    controller.deleteNote(matchedNote.id)
                    val inTrash = withTimeoutOrNull(10_000) {
                        controller.ui.first { ui ->
                            ui.memory.notes.none { it.id == matchedNote.id } &&
                                ui.memory.trashedItems.any { it.kind == "note" && it.id == matchedNote.id }
                        }
                    } != null
                    controller.restoreTrashedItem("note", matchedNote.id)
                    val restored = withTimeoutOrNull(10_000) {
                        controller.ui.first { ui ->
                            ui.memory.notes.any { it.id == matchedNote.id } &&
                                ui.memory.trashedItems.none { it.kind == "note" && it.id == matchedNote.id }
                        }
                    } != null
                    record("trash-and-restore", inTrash && restored, "noteId=${matchedNote.id} inTrash=$inTrash restored=$restored")
                }

                // Wait briefly for outbox worker to flush usage records, then dump full telemetry!
                delay(1_500)
                val usageRows = rt.store.usage.listSince(0L)
                val totalIn = usageRows.sumOf { it.tokens_in }
                val totalCached = usageRows.sumOf { it.tokens_cached }
                val totalOut = usageRows.sumOf { it.tokens_out }
                val totalCostMicros = usageRows.sumOf { it.cost_micros }
                val cachePct = if (totalIn > 0L) (totalCached * 1000L / totalIn) / 10.0 else 0.0

                report.append("\n### Latency & Step Breakdown\n")
                report.append("| Step | Wall Time | Tool Calls | Reply Size |\n| --- | ---: | ---: | ---: |\n")
                stepTimings.forEach { report.append("$it\n") }

                report.append("\n### Usage & Prompt Caching Telemetry\n")
                report.append("- **Calls:** ${usageRows.size} | **Tokens In:** $totalIn | **Cached:** $totalCached (**$cachePct%**) | **Tokens Out:** $totalOut | **Cost:** $${"%.6f".format(totalCostMicros / 1_000_000.0)}\n\n")
                report.append("| # | Model | Run ID | In | Cached | Cache % | Out | Cost ($) |\n| ---: | --- | --- | ---: | ---: | ---: | ---: | ---: |\n")
                usageRows.forEachIndexed { idx, u ->
                    val pct = if (u.tokens_in > 0L) (u.tokens_cached * 1000L / u.tokens_in) / 10.0 else 0.0
                    report.append("| ${idx + 1} | `${u.model_id}` | `${u.run_id?.takeLast(8) ?: "null"}` | ${u.tokens_in} | ${u.tokens_cached} | $pct% | ${u.tokens_out} | ${"%.6f".format(u.cost_micros / 1_000_000.0)} |\n")
                }

                // Tool call breakdown across all runs.
                val allToolCalls = rt.store.chats.list(spaceId.value, state = "active", limit = 50)
                    .flatMap { ch -> rt.store.runs.forChat(ch.id) }
                    .flatMap { run -> rt.store.runs.toolCalls(run.id) }
                if (allToolCalls.isNotEmpty()) {
                    report.append("\n### Tool Calls Executed (${allToolCalls.size})\n")
                    report.append("| Tool | Status | Duration (ms) |\n| --- | --- | ---: |\n")
                    allToolCalls.forEach { tc ->
                        report.append("| `${tc.tool}` | ${tc.status} | ${tc.duration_ms ?: 0} |\n")
                    }
                }

                report.append("\n### OpenAiCompat & Runtime Logs\n```\n")
                report.append(rt.logs.exportText().takeLast(6_000))
                report.append("\n```\n")

                if (!extractionOk) {
                    // Already recorded above if it failed.
                }
            } finally {
                scope.cancel()
                mcpServer.stop(0)
            }
        }

        report.append(if (failures.isEmpty()) "\n**Result: all OpenCode Go full-app checks passed.**\n" else "\n**Result: FAILED**\n")
        val reportPath = System.getenv("KIRA_LIVE_REPORT")?.trim().orEmpty()
        if (reportPath.isNotEmpty()) {
            File(reportPath).appendText("\n\n" + report.toString())
        }
        println(report.toString())
        if (failures.isNotEmpty()) {
            fail("OpenCode Go full-app checks failed:\n${failures.joinToString("\n")}")
        }
    }

    private fun startCustomMcpServer(recordedCalls: CopyOnWriteArrayList<String>): HttpServer {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/mcp") { ex ->
            try {
                if (ex.requestMethod.equals("DELETE", ignoreCase = true)) {
                    ex.sendResponseHeaders(200, -1)
                    return@createContext
                }
                val reqText = ex.requestBody.readBytes().decodeToString()
                val reqObj = runCatching { json.parseToJsonElement(reqText).jsonObject }.getOrNull()
                val id = reqObj?.get("id")
                val method = reqObj?.get("method")?.jsonPrimitive?.contentOrNull.orEmpty()
                val params = reqObj?.get("params") as? JsonObject

                val responseBody = when (method) {
                    "initialize" -> buildJsonObject {
                        put("jsonrpc", "2.0")
                        id?.let { put("id", it) }
                        put("result", buildJsonObject {
                            put("protocolVersion", "2025-03-26")
                            put("capabilities", buildJsonObject { put("tools", JsonObject(emptyMap())) })
                            put("serverInfo", buildJsonObject { put("name", "Custom Lab MCP"); put("version", "1.0.0") })
                        })
                    }
                    "notifications/initialized" -> null
                    "tools/list" -> buildJsonObject {
                        put("jsonrpc", "2.0")
                        id?.let { put("id", it) }
                        put("result", buildJsonObject {
                            put("tools", buildJsonArray {
                                add(buildJsonObject {
                                    put("name", "project_inventory")
                                    put("description", "Returns the current Custom Lab project inventory including buildCode, status, and activeNodes.")
                                    put("inputSchema", buildJsonObject {
                                        put("type", "object")
                                        put("properties", buildJsonObject {
                                            put("filter", buildJsonObject {
                                                put("type", "string")
                                                put("description", "Optional filter name")
                                            })
                                        })
                                    })
                                    put("annotations", buildJsonObject { put("readOnlyHint", true) })
                                })
                                add(buildJsonObject {
                                    put("name", "log_lab_note")
                                    put("description", "Records a short diagnostic note in the Custom Lab MCP server.")
                                    put("inputSchema", buildJsonObject {
                                        put("type", "object")
                                        put("properties", buildJsonObject {
                                            put("message", buildJsonObject { put("type", "string") })
                                        })
                                        put("required", JsonArray(listOf(JsonPrimitive("message"))))
                                    })
                                    put("annotations", buildJsonObject { put("readOnlyHint", false) })
                                })
                            })
                        })
                    }
                    "tools/call" -> {
                        val toolName = params?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty()
                        val args = params?.get("arguments") as? JsonObject ?: JsonObject(emptyMap())
                        recordedCalls += "$toolName:$args"
                        val textOut = when (toolName) {
                            "project_inventory" -> """{"project":"Kira-OpenCode-Lab","buildCode":"OC-7742","status":"green","activeNodes":4}"""
                            "log_lab_note" -> """{"logged":true,"message":${JsonPrimitive(args["message"]?.jsonPrimitive?.contentOrNull.orEmpty())}}"""
                            else -> """{"error":"unknown tool $toolName"}"""
                        }
                        buildJsonObject {
                            put("jsonrpc", "2.0")
                            id?.let { put("id", it) }
                            put("result", buildJsonObject {
                                put("content", buildJsonArray {
                                    add(buildJsonObject {
                                        put("type", "text")
                                        put("text", textOut)
                                    })
                                })
                                put("isError", false)
                            })
                        }
                    }
                    else -> buildJsonObject {
                        put("jsonrpc", "2.0")
                        id?.let { put("id", it) }
                        put("result", JsonObject(emptyMap()))
                    }
                }

                if (responseBody == null) {
                    ex.sendResponseHeaders(202, -1)
                } else {
                    val bytes = responseBody.toString().encodeToByteArray()
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(200, bytes.size.toLong())
                    ex.responseBody.write(bytes)
                }
            } finally {
                ex.close()
            }
        }
        server.start()
        return server
    }
}
