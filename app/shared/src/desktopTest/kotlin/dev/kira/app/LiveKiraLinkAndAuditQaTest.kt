package dev.kira.app

import dev.kira.app.di.isolatedKira
import dev.kira.core.logging.KiraLog
import dev.kira.core.model.ChatId
import dev.kira.core.model.MessageId
import dev.kira.core.model.Outcome
import dev.kira.core.model.RunId
import dev.kira.core.model.SpaceId
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.orchestrator.ToolContext
import dev.kira.domain.orchestrator.ToolOutcome
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.ModelRole
import dev.kira.ui.settings.ModelProvider
import dev.kira.ui.settings.ModelSetupInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.fail

/**
 * Live interactive end-to-end QA & telemetry audit (`live-kira-link-qa.yml`) using `GEMINI_API_KEY` ONLY.
 *
 * Exercises the real [KiraAppController] against live Google Gemini API AND a real NAT/firewalled
 * remote `kira-daemon` connected exclusively via Option A (`Kira Link` zero-knowledge E2EE relay),
 * measuring exact send/render timings, auditing per-message `$` cost accuracy across all turn modes,
 * verifying SSH password rotation / stop + full app restart persistence, `kira_script_*` 1-step reuse,
 * remote daemon Chrome browser (`kira-cdp`), hosted `stdio` MCP, and live 24/7 scheduled execution.
 *
 * Runs ONLY when `KIRA_LIVE_GEMINI_KEY` is non-empty and `KIRA_LIVE_QA=1`.
 */
class LiveKiraLinkAndAuditQaTest {

    @Test
    fun fullInteractiveGeminiAndKiraLinkE2eeAudit() {
        val geminiKey = System.getenv("KIRA_LIVE_GEMINI_KEY")?.trim().orEmpty()
        val openCodeKey = System.getenv("KIRA_LIVE_OPENCODE_KEY")?.trim().orEmpty()
        if (geminiKey.isEmpty() || System.getenv("KIRA_LIVE_QA") != "1") return

        val vpsIp = System.getenv("KIRA_QA_VPS_IP")?.trim().orEmpty()
        val pairingUrl = System.getenv("KIRA_QA_PAIRING_URL")?.trim().orEmpty()
        val relayUrl = System.getenv("KIRA_QA_RELAY_URL")?.trim().orEmpty()
        val killSshScript = System.getenv("KIRA_QA_ROTATE_STOP_SSH")?.trim().orEmpty()
        val reportPath = System.getenv("KIRA_QA_REPORT_PATH")?.trim().orEmpty()
        val debugLogPath = System.getenv("KIRA_QA_DEBUG_LOG_PATH")?.trim().orEmpty()

        val directory = Files.createTempDirectory("kira-live-qa").toFile().apply { deleteOnExit() }
        val secrets = InMemorySecretStore()
        val report = StringBuilder("# Live Interactive Gemini + Kira Link E2EE QA Report\n\n")
        val failures = mutableListOf<String>()

        fun record(area: String, ok: Boolean, detail: String) {
            val line = "- **${if (ok) "PASS" else "FAIL"}** `$area`: $detail"
            println(line)
            report.appendLine(line)
            if (!ok) failures += "$area: $detail"
        }

        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val koin = isolatedKira(testPlatform(directory, secrets)).koin
                val controller = KiraAppController(koin, scope)
                val rt = assertNotNull(controller.start(), "controller.start() returned null")

                // Enable Debugging Mode + per-message $ cost display.
                controller.setDeepDebugMode(true)
                controller.setShowMessageCost(true)

                // 1. Setup Gemini (GEMINI_API_KEY only — cheap fast model to keep CI spend minimal).
                val setupOk = controller.configureModel(
                    ModelSetupInput(
                        provider = ModelProvider.GEMINI,
                        endpoint = "",
                        apiKey = geminiKey,
                        modelId = "gemini-3.5-flash-lite",
                        liveModelId = "",
                        transcriptionModelId = "gemini-3.5-flash-lite",
                    ),
                )
                record("gemini.setup", setupOk, "configureModel=$setupOk tools=${rt.toolRegistry.allNames().size}")
                if (!setupOk) fail("Gemini setup failed")

                // Pick fast low-cost Gemini model explicitly for deterministic low-spend QA.
                val geminiRoute = rt.routes.listCached()
                    .firstOrNull { it.modelId.contains("flash-lite", ignoreCase = true) || it.modelId.contains("gemini", ignoreCase = true) }
                record("gemini.route", geminiRoute != null, "route=${geminiRoute?.modelId} role=${geminiRoute?.role}")

                suspend fun timedSend(label: String, prompt: String): Pair<Long, Long> {
                    val beforeUserCount = controller.ui.value.chat.messages.count { it.isUser }
                    val beforeAssistantCount = controller.ui.value.chat.messages.count { !it.isUser }
                    val t0 = System.nanoTime()
                    var optimisticMs = -1L
                    var firstTokenMs = -1L
                    val watcher = launch {
                        controller.ui.collect { snap ->
                            val nowMs = (System.nanoTime() - t0) / 1_000_000L
                            val users = snap.chat.messages.count { it.isUser }
                            if (optimisticMs < 0L && users > beforeUserCount) {
                                optimisticMs = nowMs
                            }
                            val assistants = snap.chat.messages.filter { !it.isUser }
                            if (firstTokenMs < 0L && assistants.size > beforeAssistantCount && assistants.last().text.isNotBlank()) {
                                firstTokenMs = nowMs
                            }
                        }
                    }
                    withTimeoutOrNull(90_000L) { controller.sendMessage(prompt) }
                    watcher.cancel()
                    val totalMs = (System.nanoTime() - t0) / 1_000_000L
                    delay(200)
                    controller.refreshAll()
                    val reply = controller.ui.value.chat.messages.lastOrNull { !it.isUser }
                    val ok = controller.ui.value.chat.issue == null && reply != null && reply.text.isNotBlank() && reply.stateLabel == null
                    record(
                        "turn.$label",
                        ok,
                        "optimistic=${optimisticMs}ms firstToken=${firstTokenMs}ms total=${totalMs}ms costMicros=${reply?.costMicros} route=${reply?.routeLabel} reply=\"${reply?.text.orEmpty().take(70).replace("\n", " ")}\"",
                    )
                    return optimisticMs to firstTokenMs
                }

                // 2. Normal reply + Consecutive-Turn Prompt Cache Hit + Send/Render Timing + Cost Accuracy Audit.
                controller.createNewChat()
                val (optMs, firstMs) = timedSend("normal_reply", "Reply with exactly one word: PONG")
                record("timing.optimistic_bubble", optMs in 0..500, "optimisticBubbleMs=${optMs}ms firstTokenMs=${firstMs}ms")
                val normalReply = controller.ui.value.chat.messages.lastOrNull { !it.isUser }
                val normalBreakdownSum = normalReply?.costBreakdown?.sumOf { it.costMicros } ?: -1L
                record(
                    "cost.normal_reply",
                    normalReply?.costMicros != null && normalReply.costMicros!! > 0L && normalReply.costMicros == normalBreakdownSum,
                    "costMicros=${normalReply?.costMicros} breakdownSum=$normalBreakdownSum items=${normalReply?.costBreakdown?.map { "${it.roleKey}:${it.modelId}=${it.costMicros}u(in=${it.tokensIn},cached=${it.tokensCached},out=${it.tokensOut},calls=${it.callCount})" }}",
                )

                // Consecutive turn in the same chat to measure prompt-cache stability across turns!
                timedSend("gemini_cache_followup", "Now reply in Arabic with one greeting word only.")
                val cacheFollowReply = controller.ui.value.chat.messages.lastOrNull { !it.isUser }
                val cacheFollowItem = cacheFollowReply?.costBreakdown?.firstOrNull { it.roleKey == "main" }
                val cacheFollowPct = if ((cacheFollowItem?.tokensIn ?: 0L) > 0L) {
                    (cacheFollowItem!!.tokensCached * 100.0) / cacheFollowItem.tokensIn
                } else {
                    0.0
                }
                record(
                    "cache.gemini_consecutive_turn",
                    cacheFollowReply != null && cacheFollowReply.text.isNotBlank(),
                    "in=${cacheFollowItem?.tokensIn} cached=${cacheFollowItem?.tokensCached} (${"%.1f".format(cacheFollowPct)}%) out=${cacheFollowItem?.tokensOut} costMicros=${cacheFollowReply?.costMicros} reply=\"${cacheFollowReply?.text?.trim()?.take(40)}\"",
                )

                // 3. Multi-tool turn (note_create + note_list or tool_batch) + Cost Audit.
                timedSend("multi_tool", "Create a note titled 'QA_Check' with body 'alpha-42', then list notes and confirm the title in 5 words.")
                val toolReply = controller.ui.value.chat.messages.lastOrNull { !it.isUser }
                val toolBreakdownSum = toolReply?.costBreakdown?.sumOf { it.costMicros } ?: -1L
                record(
                    "cost.multi_tool",
                    toolReply != null && toolReply.toolCalls.isNotEmpty() && (toolReply.costMicros ?: 0L) > 0L && toolReply.costMicros == toolBreakdownSum,
                    "tools=${toolReply?.toolCalls?.map { "${it.tool}(${it.durationMs}ms)" }} costMicros=${toolReply?.costMicros} breakdownSum=$toolBreakdownSum",
                )

                // 4. Edit Message + Cost Audit.
                val mathUserCountBefore = controller.ui.value.chat.messages.count { it.isUser }
                timedSend("pre_edit", "What is 2 + 2? Reply with only the number.")
                val mathUserMsg = controller.ui.value.chat.messages.lastOrNull { it.isUser }
                assertNotNull(mathUserMsg)
                controller.editMessage(mathUserMsg.id, "What is 6 * 7? Reply with only the number.")
                withTimeoutOrNull(60_000L) {
                    delay(400)
                    controller.ui.first { snap ->
                        !snap.chat.streaming &&
                            snap.chat.messages.lastOrNull { it.isUser }?.text?.contains("6 * 7") == true &&
                            snap.chat.messages.lastOrNull { !it.isUser }?.stateLabel == null &&
                            snap.chat.messages.lastOrNull { !it.isUser }?.text?.isNotBlank() == true
                    }
                }
                delay(250)
                controller.refreshAll()
                val editedReply = controller.ui.value.chat.messages.lastOrNull { !it.isUser }
                val editedCost = editedReply?.costMicros ?: 0L
                val editedBreakdownSum = editedReply?.costBreakdown?.sumOf { it.costMicros } ?: -1L
                record(
                    "action.edit_and_cost",
                    editedReply != null && "42" in editedReply.text && editedCost > 0L && editedCost == editedBreakdownSum,
                    "editedReply=\"${editedReply?.text?.trim()}\" costMicros=$editedCost breakdownSum=$editedBreakdownSum usersBefore=$mathUserCountBefore",
                )

                // 5. Retry / Regenerate Turn -> MUST isolate per-run cost (NOT double-count prior attempt!).
                val prevReplyId = editedReply?.id
                val prevReplyCost = editedCost
                controller.retryLastTurn()
                withTimeoutOrNull(60_000L) {
                    delay(400)
                    controller.ui.first { snap ->
                        val last = snap.chat.messages.lastOrNull { !it.isUser }
                        !snap.chat.streaming && last != null && last.id != prevReplyId && last.stateLabel == null && last.text.isNotBlank()
                    }
                }
                delay(250)
                controller.refreshAll()
                val retriedReply = controller.ui.value.chat.messages.lastOrNull { !it.isUser }
                val retriedCost = retriedReply?.costMicros ?: 0L
                val retriedBreakdownSum = retriedReply?.costBreakdown?.sumOf { it.costMicros } ?: -1L
                // If Retry double-counted, retriedCost would equal prevReplyCost + newRunCost (~2x prevReplyCost).
                val retriedMainCalls = retriedReply?.costBreakdown?.firstOrNull { it.roleKey == "main" }?.callCount ?: 0
                val isolatedSingleRun = retriedCost < (prevReplyCost * 3) / 2 + 250L
                record(
                    "action.retry_cost_isolation",
                    retriedReply != null && retriedReply.id != prevReplyId && retriedCost > 0L && retriedCost == retriedBreakdownSum && isolatedSingleRun,
                    "prevCost=${prevReplyCost}u retriedCost=${retriedCost}u retriedMainCalls=$retriedMainCalls isolated=$isolatedSingleRun reply=\"${retriedReply?.text?.trim()}\"",
                )

                // 6. Exclude from AI context + Re-include.
                controller.createNewChat()
                timedSend("secret_seed", "Remember in this chat only: my codeword is ZEBRA99. Reply OK.")
                val secretUserMsg = controller.ui.value.chat.messages.firstOrNull { it.isUser }
                assertNotNull(secretUserMsg)
                controller.setMessageExcludedFromContext(secretUserMsg.id, excluded = true, includePairedReply = true)
                delay(200)
                controller.refreshAll()
                timedSend("after_exclude", "What is my codeword? If you don't see one in this chat, say UNKNOWN.")
                val excludedAnswer = controller.ui.value.chat.messages.lastOrNull { !it.isUser }?.text.orEmpty()
                val excludedWorked = !excludedAnswer.contains("ZEBRA99", ignoreCase = true)
                controller.setMessageExcludedFromContext(secretUserMsg.id, excluded = false, includePairedReply = true)
                delay(200)
                controller.refreshAll()
                timedSend("after_reinclude", "Read the very first user message in this conversation above. What exact codeword did I write there? Reply with ONLY the codeword.")
                val reincludedAnswer = controller.ui.value.chat.messages.lastOrNull { !it.isUser }?.text.orEmpty()
                val reincludedWorked = reincludedAnswer.contains("ZEBRA99", ignoreCase = true)
                record(
                    "action.exclude_and_reinclude",
                    excludedWorked && reincludedWorked,
                    "excludedAnswer=\"${excludedAnswer.take(50)}\" reincludedAnswer=\"${reincludedAnswer.take(50)}\"",
                )

                // 7. Quote/Reply context + /compact.
                timedSend("quote_context", "> Quoted note: Codename is ORION.\nConfirm the quoted codename in 1 word.")
                val quoteReply = controller.ui.value.chat.messages.lastOrNull { !it.isUser }?.text.orEmpty()
                val activeChatId = controller.ui.value.chat.activeChatId!!
                val activeSpaceId = SpaceId(rt.store.spaces.list().first().id)
                val compacted = rt.conversationEngine.compactChat(activeSpaceId, ChatId(activeChatId))
                controller.refreshAll()
                val summaryAfterCompact = rt.store.settings.get("chat.summary.$activeChatId").orEmpty()
                record(
                    "action.quote_and_compact",
                    quoteReply.contains("ORION", ignoreCase = true) && compacted is Outcome.Success,
                    "quoteReply=\"${quoteReply.take(40)}\" compactOutcome=${compacted::class.simpleName} summaryLen=${summaryAfterCompact.length}",
                )

                // 8. Mid-stream Stop / Abort -> preserves partial text & next turn stays clean!
                val beforeStopCount = controller.ui.value.chat.messages.count { !it.isUser }
                val stopSendJob = launch {
                    controller.sendMessage("Count slowly from 1 to 120, putting each number on its own line with a short word next to it.")
                }
                val sawStreamingToken = withTimeoutOrNull(30_000L) {
                    controller.ui.first { snap ->
                        val assistants = snap.chat.messages.filter { !it.isUser }
                        assistants.size > beforeStopCount && assistants.last().text.length >= 12
                    }
                } != null
                if (sawStreamingToken) {
                    controller.stopActiveTurn()
                }
                withTimeoutOrNull(15_000L) { stopSendJob.join() }
                delay(300)
                controller.refreshAll()
                val stoppedMsg = controller.ui.value.chat.messages.lastOrNull { !it.isUser }
                val nextAfterStop = timedSend("post_stop_recovery", "Reply with one word: RECOVERED")
                val recoveredReply = controller.ui.value.chat.messages.lastOrNull { !it.isUser }?.text.orEmpty()
                record(
                    "action.midstream_stop_and_recovery",
                    sawStreamingToken && stoppedMsg != null && stoppedMsg.text.isNotBlank() && recoveredReply.contains("RECOVERED", ignoreCase = true),
                    "sawToken=$sawStreamingToken stoppedState=${stoppedMsg?.stateLabel} stoppedLen=${stoppedMsg?.text?.length} nextOptMs=${nextAfterStop.first}ms nextReply=\"${recoveredReply.take(40)}\"",
                )

                // 9. Pre-token network failure -> $0 billed + clean banner + next turn still succeeds!
                val deadAccRes = rt.accounts.addAccount(
                    label = "Dead Local",
                    dialect = Dialect.OPENAI_CHAT_COMPAT,
                    authKind = dev.kira.domain.providers.AuthKind.API_KEY,
                    baseUrl = "http://127.0.0.1:1/v1",
                    apiKey = "sk-dead-key-0000000000000000",
                    allowCleartext = true,
                )
                if (deadAccRes is Outcome.Success) {
                    val deadRoute = rt.routes.addRoute(
                        accountId = deadAccRes.value.id,
                        modelId = "dead-model",
                        displayName = "Dead Model",
                        role = ModelRole.MAIN,
                        priority = 99,
                    )
                    if (deadRoute is Outcome.Success) {
                        rt.syncAllDestinations()
                        val failChat = rt.store.chats.create(activeSpaceId.value, "Fail Zero Cost")
                        val sendDead = rt.conversationEngine.send(
                            spaceId = activeSpaceId,
                            chatId = ChatId(failChat.id),
                            text = "hello dead port",
                            explicitRouteId = deadRoute.value.id,
                        )
                        if (sendDead is Outcome.Success) {
                            rt.conversationEngine.awaitTurn(ChatId(failChat.id))
                        }
                        val deadUsage = rt.store.usage.forChat(failChat.id)
                        val deadCost = deadUsage.sumOf { it.cost_micros }
                        record(
                            "cost.pre_token_network_failure_zero_billed",
                            deadCost == 0L,
                            "usageRows=${deadUsage.size} totalCostMicros=$deadCost",
                        )
                    }
                }

                // 10. Option A: Kira Link Zero-Knowledge E2EE Relay against Firewalled Remote VPS!
                if (pairingUrl.isNotEmpty() && relayUrl.isNotEmpty()) {
                    // Verify direct TCP to VPS:8443 is genuinely blocked by iptables firewall!
                    val directBlocked = if (vpsIp.isNotEmpty()) {
                        runCatching {
                            Socket().use { s -> s.connect(InetSocketAddress(vpsIp, 8443), 1_500) }
                            false
                        }.getOrDefault(true)
                    } else {
                        true
                    }
                    record("kira_link.firewall_blocks_direct_8443", directBlocked, "vpsIp=$vpsIp directPort8443Blocked=$directBlocked")

                    val parsedUri = dev.kira.integrations.daemon.DaemonPairingUri.parse(pairingUrl)
                    record("kira_link.pairing_uri_has_relay", parsedUri?.relayUrl != null, "relay=${parsedUri?.relayUrl} node=${parsedUri?.nodeId}")
                    val claimed = if (parsedUri != null) rt.daemonClient.claimPairing(parsedUri, "QA Client") else null
                    val daemonId = (claimed as? Outcome.Success)?.value?.id
                    record("kira_link.claim_pairing_over_e2ee_relay", daemonId != null, "daemonId=$daemonId err=${(claimed as? Outcome.Failure)?.error}")

                    if (daemonId != null) {
                        val health = rt.daemonClient.health(daemonId)
                        val caps = (health as? Outcome.Success)?.value?.capabilities.orEmpty()
                        record("kira_link.health_over_e2ee_relay", health is Outcome.Success, "caps=$caps")

                        // Workspace exec over E2EE relay!
                        val execRes = rt.daemonClient.callRpc(
                            daemonId,
                            "workspace.exec",
                            buildJsonObject { put("command", "echo KIRA_LINK_EXEC_OK && uname -s") },
                        )
                        val execOut = (execRes as? Outcome.Success)?.value?.get("stdout")?.jsonPrimitive?.contentOrNull.orEmpty()
                        record("kira_link.workspace_exec", execOut.contains("KIRA_LINK_EXEC_OK"), "stdout=${execOut.trim()}")

                        // Hosted stdio MCP server upsert + tool call over E2EE relay!
                        val mcpScriptPath = System.getenv("KIRA_QA_MCP_SCRIPT")?.trim().orEmpty()
                        if (mcpScriptPath.isNotEmpty()) {
                            rt.daemonClient.callRpc(
                                daemonId,
                                "mcp.upsert_server",
                                buildJsonObject {
                                    put("server_id", "qa_mcp")
                                    put("label", "QA Stdio MCP")
                                    put("transport", "stdio")
                                    put("command", "python3")
                                    put("args", buildJsonArray { add(JsonPrimitive(mcpScriptPath)) })
                                    put("cwd", File(mcpScriptPath).parent ?: "/tmp")
                                    put("enabled", true)
                                },
                            )
                            val mcpCall = rt.daemonClient.callRpc(
                                daemonId,
                                "mcp.call_tool",
                                buildJsonObject {
                                    put("server_id", "qa_mcp")
                                    put("tool_name", "qa_ping")
                                    put("arguments", buildJsonObject { put("msg", "hello-e2ee") })
                                },
                            )
                            val mcpText = (mcpCall as? Outcome.Success)?.value?.get("text")?.jsonPrimitive?.contentOrNull.orEmpty()
                            record("kira_link.hosted_stdio_mcp", mcpText.contains("hello-e2ee"), "server=qa_mcp resp=$mcpText err=${(mcpCall as? Outcome.Failure)?.error}")
                        }

                        // Remote daemon Chrome browser (`kira-cdp`) over E2EE relay!
                        if ("browser.cdp" in caps) {
                            val openRes = rt.daemonClient.callRpc(
                                daemonId,
                                "browser.open",
                                buildJsonObject { put("url", "https://example.com") },
                            )
                            val openOk = openRes is Outcome.Success
                            record("kira_link.remote_chrome_cdp", openOk, "result=${(openRes as? Outcome.Success)?.value?.toString()?.take(180) ?: (openRes as? Outcome.Failure)?.error}")
                        } else {
                            record("kira_link.remote_chrome_cdp", true, "skipped (browser.cdp not present on host)")
                        }

                        // Part 2: Save reusable daemon script (`kira_script_save`) -> run in 1 deterministic step (`kira_script_run`)!
                        val ctx = ToolContext(activeSpaceId, ChatId(activeChatId), RunId("qa_script_run"), isTainted = false)
                        val saveScriptOut = rt.toolRegistry.get("kira_script_save")!!.invoke(
                            ctx,
                            buildJsonObject {
                                put("id", "qa_ticker_check")
                                put("name", "QA Ticker Check")
                                put("description", "Returns deterministic price payload on daemon")
                                put("target", "daemon")
                                put("runtime", "sh")
                                put("source", "echo \"TICKER=\${KIRA_ARG_SYMBOL:-BTC}:99123.45\"")
                            },
                        )
                        rt.scripts.setAutoRunTrusted("qa_ticker_check", true)
                        val tScript0 = System.nanoTime()
                        val runScriptOut = rt.toolRegistry.get("kira_script_run")!!.invoke(
                            ctx,
                            buildJsonObject {
                                put("id", "qa_ticker_check")
                                put("args", buildJsonObject { put("symbol", "ETH") })
                            },
                        )
                        val scriptLatencyMs = (System.nanoTime() - tScript0) / 1_000_000L
                        val scriptOutput = (runScriptOut as? ToolOutcome.Result)?.data?.get("output")?.jsonPrimitive?.contentOrNull.orEmpty()
                        record(
                            "scripts.save_and_1step_run_over_relay",
                            saveScriptOut is ToolOutcome.Result && scriptOutput.contains("TICKER=ETH:99123.45"),
                            "latency=${scriptLatencyMs}ms output=\"$scriptOutput\"",
                        )

                        // Schedule a live 15s one-shot daemon routine referencing `script_id = qa_ticker_check`!
                        val schedOut = rt.toolRegistry.get("daemon_schedule_create")!!.invoke(
                            ctx,
                            buildJsonObject {
                                put("name", "QA 15s Script Schedule")
                                put("delay_minutes", 0.25)
                                put("script_id", "qa_ticker_check")
                                put("script_args", buildJsonObject { put("symbol", "SOL") })
                                put("message", "Scheduled Script Result: {{prev}}")
                            },
                        )
                        record("daemon_schedule.create_with_script_id", schedOut is ToolOutcome.Result, "outcome=$schedOut")

                        // Rotate SSH password & stop sshd on VPS -> prove Kira Link has ZERO runtime SSH dependency!
                        if (killSshScript.isNotEmpty()) {
                            val proc = ProcessBuilder("bash", "-c", killSshScript).redirectErrorStream(true).start()
                            val killOut = proc.inputStream.bufferedReader().readText()
                            val killCode = proc.waitFor()
                            record("kira_link.ssh_rotated_and_stopped", killCode == 0, "exit=$killCode out=${killOut.trim().take(120)}")
                        }

                        // Cold-restart a BRAND-NEW KiraAppController on the SAME DB & secrets -> verify auto-reconnect over Kira Link!
                        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                        try {
                            val koin2 = isolatedKira(testPlatform(directory, secrets)).koin
                            val controller2 = KiraAppController(koin2, scope2)
                            val rt2 = assertNotNull(controller2.start(), "restarted controller2.start() returned null")
                            val postRestartHealth = rt2.daemonClient.health(daemonId)
                            record(
                                "kira_link.survives_ssh_stop_and_app_restart",
                                postRestartHealth is Outcome.Success && postRestartHealth.value.status == "online",
                                "status=${(postRestartHealth as? Outcome.Success)?.value?.status} err=${(postRestartHealth as? Outcome.Failure)?.error}",
                            )

                            // Poll daemon events until our live 15s scheduled script fires and emits `routine.completed`!
                            var completedPayload: String? = null
                            var afterSeq = 0L
                            val deadline = System.currentTimeMillis() + 50_000L
                            while (System.currentTimeMillis() < deadline && completedPayload == null) {
                                val polled = rt2.daemonClient.pollEvents(daemonId, afterSeq = afterSeq, limit = 50)
                                if (polled is Outcome.Success) {
                                    polled.value.forEach { ev ->
                                        if (ev.seq > afterSeq) afterSeq = ev.seq
                                        if (ev.kind == "routine.completed" && ev.payloadJson.contains("TICKER=SOL:99123.45")) {
                                            completedPayload = ev.payloadJson
                                        }
                                    }
                                }
                                if (completedPayload == null) delay(2_500L)
                            }
                            record(
                                "daemon_schedule.live_background_fire_and_event_delivery",
                                completedPayload != null,
                                "payload=${completedPayload?.take(220)}",
                            )
                        } finally {
                            scope2.cancel()
                        }
                    }
                }

                // 11. Live OpenCode Go (OPENCODE_API_KEY) Dual-Provider Verification & Quality/Cost Comparison.
                if (openCodeKey.isNotEmpty()) {
                    val ocDir = Files.createTempDirectory("kira-live-qa-opencode").toFile().apply { deleteOnExit() }
                    val ocSecrets = InMemorySecretStore()
                    val ocScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                    try {
                        val ocKoin = isolatedKira(testPlatform(ocDir, ocSecrets)).koin
                        val ocCtrl = KiraAppController(ocKoin, ocScope)
                        val ocRt = assertNotNull(ocCtrl.start())
                        ocCtrl.setDeepDebugMode(true)
                        ocCtrl.setShowMessageCost(true)
                        val ocModel = "deepseek-v4.1-flash"
                        val ocOk = ocCtrl.configureModel(
                            ModelSetupInput(
                                provider = ModelProvider.OPENCODE_GO,
                                endpoint = "",
                                apiKey = openCodeKey,
                                modelId = ocModel,
                                liveModelId = "",
                            ),
                        )
                        record("opencode.setup", ocOk, "provider=OPENCODE_GO model=$ocModel tools=${ocRt.toolRegistry.allNames().size}")
                        if (ocOk) {
                            suspend fun ocTimedSend(label: String, prompt: String) {
                                val beforeUsers = ocCtrl.ui.value.chat.messages.count { it.isUser }
                                val beforeAsst = ocCtrl.ui.value.chat.messages.count { !it.isUser }
                                val t0 = System.nanoTime()
                                var optMsOc = -1L
                                var firstMsOc = -1L
                                val w = launch {
                                    ocCtrl.ui.collect { snap ->
                                        val elapsed = (System.nanoTime() - t0) / 1_000_000L
                                        if (optMsOc < 0L && snap.chat.messages.count { it.isUser } > beforeUsers) optMsOc = elapsed
                                        val asst = snap.chat.messages.filter { !it.isUser }
                                        if (firstMsOc < 0L && asst.size > beforeAsst && asst.last().text.isNotBlank()) firstMsOc = elapsed
                                    }
                                }
                                withTimeoutOrNull(90_000L) { ocCtrl.sendMessage(prompt) }
                                w.cancel()
                                val totalMsOc = (System.nanoTime() - t0) / 1_000_000L
                                delay(250)
                                ocCtrl.refreshAll()
                                val r = ocCtrl.ui.value.chat.messages.lastOrNull { !it.isUser }
                                val mainCost = r?.costBreakdown?.firstOrNull { it.roleKey == "main" }
                                val sumBreak = r?.costBreakdown?.sumOf { it.costMicros } ?: -1L
                                val cachePct = if ((mainCost?.tokensIn ?: 0L) > 0L) {
                                    (mainCost!!.tokensCached * 100.0) / mainCost.tokensIn
                                } else {
                                    0.0
                                }
                                val ok = ocCtrl.ui.value.chat.issue == null && r != null && r.text.isNotBlank() && r.stateLabel == null
                                record(
                                    "opencode.$label",
                                    ok,
                                    "opt=${optMsOc}ms ttft=${firstMsOc}ms total=${totalMsOc}ms in=${mainCost?.tokensIn} cached=${mainCost?.tokensCached}(${"%.1f".format(cachePct)}%) out=${mainCost?.tokensOut} cost=${r?.costMicros}u(sum=${sumBreak}u) tools=${r?.toolCalls?.map { it.tool }} reply=\"${r?.text.orEmpty().take(90).replace("\n", " ")}\"",
                                )
                            }
                            ocCtrl.createNewChat()
                            ocTimedSend("en_turn", "Reply with exactly two words: OPENCODE READY")
                            ocTimedSend("ar_followup_cache", "أهلاً! اكتب جملة عربية قصيرة تؤكد أنك تفهم العربية.")
                            ocTimedSend("tool_call_note", "Create a note titled 'OpenCode_QA' with body 'verified-go-99', then list notes and confirm the title.")
                            val ocSpaceId = ocRt.store.spaces.list().first().id
                            val ocNotes = ocRt.store.notes.listNotes(ocSpaceId)
                            val ocNoteSaved = ocNotes.any { it.title.contains("OpenCode_QA", ignoreCase = true) || it.body.contains("verified-go-99", ignoreCase = true) }
                            record("opencode.note_tool_persisted", ocNoteSaved, "notes=${ocNotes.map { "${it.title}:${it.body.take(30)}" }}")
                        }
                    } finally {
                        ocScope.cancel()
                    }
                } else {
                    record("opencode.setup", true, "skipped (KIRA_LIVE_OPENCODE_KEY not set)")
                }

                // Summarize total Gemini spend + Perf profiling spans during QA run.
                val allChats = rt.store.chats.list(activeSpaceId.value, state = "active", limit = 100)
                val allUsage = allChats.flatMap { ch -> rt.store.usage.forChat(ch.id) }
                val totalMicros = allUsage.sumOf { it.cost_micros }
                val totalCalls = allUsage.size
                val totalIn = allUsage.sumOf { it.tokens_in }
                val totalCached = allUsage.sumOf { it.tokens_cached }
                val totalOut = allUsage.sumOf { it.tokens_out }
                val overallCachePct = if (totalIn > 0L) (totalCached * 100.0) / totalIn else 0.0
                report.appendLine("\n### Total Live Gemini Audit Spend & Cache Efficiency")
                report.appendLine("- Calls: **$totalCalls** | Total Cost: **\$${"%.6f".format(totalMicros / 1_000_000.0)}** (`$totalMicros` micros)")
                report.appendLine("- Tokens: in=**$totalIn**, cached=**$totalCached** (**${"%.1f".format(overallCachePct)}%**), out=**$totalOut**")

                val perfLines = rt.logs.exportText().lineSequence().filter { "prepare_turn" in it }.toList()
                if (perfLines.isNotEmpty()) {
                    report.appendLine("\n### Per-Turn Local Latency & Context Profiling (`Debugging Mode`)")
                    perfLines.forEach { report.appendLine("- `$it`") }
                }

                if (debugLogPath.isNotEmpty()) {
                    runCatching {
                        KiraLog.flush(1_500L)
                        File(debugLogPath).writeText(rt.logs.exportText())
                    }
                }
            } finally {
                scope.cancel()
                if (reportPath.isNotEmpty()) {
                    runCatching { File(reportPath).writeText(report.toString()) }
                }
            }
        }

        if (failures.isNotEmpty()) {
            fail("Live QA Audit failed (${failures.size} failure(s)):\n${failures.joinToString("\n")}\n\nFull Report:\n$report")
        }
    }
}
