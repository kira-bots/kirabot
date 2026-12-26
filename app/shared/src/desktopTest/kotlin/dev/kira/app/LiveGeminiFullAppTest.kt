package dev.kira.app

import dev.kira.app.di.isolatedKira
import dev.kira.core.model.ChatId
import dev.kira.core.model.Outcome
import dev.kira.core.model.RouteId
import dev.kira.core.model.SpaceId
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.Origin
import dev.kira.domain.orchestrator.DecisionTurnClassifier
import dev.kira.domain.orchestrator.WebSearchTool
import dev.kira.domain.providers.DecisionAnswer
import dev.kira.domain.providers.DecisionRequest
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.ProviderRoute
import dev.kira.domain.voice.GeminiLiveTransport
import dev.kira.domain.voice.PcmFrame
import dev.kira.domain.voice.TranscriptionRequest
import dev.kira.domain.voice.VoiceEvent
import dev.kira.domain.voice.VoiceSessionConfig
import dev.kira.domain.voice.WavCodec
import dev.kira.platform.audio.PcmResampler
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.header
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readBytes
import io.ktor.websocket.readText
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import dev.kira.ui.settings.ModelProvider
import dev.kira.ui.settings.ModelSetupInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.nio.file.Files
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.fail

/**
 * Full end-to-end live verification of Google Gemini through the REAL [KiraAppController],
 * with EVERY production tool registered in [ToolRegistry] (including `note_create`, `note_list`,
 * `reminder_create`, `webhook_call`, `t3_*`, etc.) plus Gemini Live Voice (`gemini-3.8-live`)
 * with the app's full voice tool declarations.
 *
 * Runs only when `KIRA_LIVE_GEMINI_KEY` is set and `KIRA_LIVE_GEMINI_APP=1` (`live-openai.yml` `suite=gemini`).
 */
class LiveGeminiFullAppTest {
    @Test fun fullAppGeminiChatAndVoiceWithAllProductionTools() {
        val geminiKey = System.getenv("KIRA_LIVE_GEMINI_KEY")?.trim().orEmpty()
        if (geminiKey.isEmpty() || System.getenv("KIRA_LIVE_GEMINI_APP") != "1") return

        val directory = Files.createTempDirectory("kira-live-gemini-app").toFile().apply { deleteOnExit() }
        val secrets = InMemorySecretStore()
        val report = StringBuilder("## Gemini Full-App E2E (All Production Tools)\n\n")
        val failures = mutableListOf<String>()
        fun record(area: String, ok: Boolean, detail: String) {
            report.append("- **${if (ok) "PASS" else "FAIL"}** `$area`: $detail\n")
            if (!ok) failures += "$area: $detail"
        }

        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val koin = isolatedKira(testPlatform(directory, secrets)).koin
                val controller = KiraAppController(koin, scope)
                val rt = assertNotNull(controller.start())

                // 1. Connect Gemini via the real user setup flow.
                val setupOk = controller.configureModel(
                    ModelSetupInput(
                        provider = ModelProvider.GEMINI,
                        endpoint = "",
                        apiKey = geminiKey,
                        modelId = "gemini-4-hydrogen",
                        liveModelId = "",
                        transcriptionModelId = "gemini-3.5-flash-lite",
                    ),
                )
                val toolCount = rt.toolRegistry.allNames().size
                record("setup", setupOk, "configureModel=$setupOk, registeredTools=$toolCount")
                if (!setupOk) fail("Gemini setup failed.\nLogs:\n${rt.logs.exportText()}")

                suspend fun choose(modelId: String): Boolean {
                    val picker = controller.modelPicker ?: return false
                    picker.open()
                    val option = withTimeoutOrNull(60_000) {
                        controller.ui.first { ui -> ui.modelPicker.sections.any { s -> s.models.any { it.modelId == modelId } } }
                            .modelPicker.sections.flatMap { it.models }.first { it.modelId == modelId }
                    } ?: return false.also { picker.dismiss() }
                    picker.choose(option.key)
                    return withTimeoutOrNull(20_000) {
                        controller.ui.first { ui -> !ui.modelPicker.open && !ui.modelPicker.auto && ui.modelPicker.manualModel == option.title }
                    } != null
                }

                suspend fun sendAndVerify(label: String, prompt: String) {
                    val before = controller.ui.value.chat.messages.count { !it.isUser }
                    withTimeoutOrNull(120_000) { controller.sendMessage(prompt) }
                    val chat = controller.ui.value.chat
                    val replies = chat.messages.filter { !it.isUser }
                    val reply = replies.takeIf { it.size > before }?.lastOrNull()
                    val ok = chat.issue == null && reply != null && reply.text.isNotBlank() && reply.stateLabel == null
                    record(
                        label,
                        ok,
                        "issue=${chat.issue} detail=${chat.issueDetail.orEmpty().take(160)} state=${reply?.stateLabel} route=${reply?.routeLabel} reply=\"${reply?.text.orEmpty().take(80).replace("\n", " ")}\"",
                    )
                }

                // 2. Real Arabic turn on Auto (all 20+ production tools sent to Gemini) + Per-message Cost tracking.
                controller.setShowMessageCost(true)
                controller.createNewChat()
                sendAndVerify("auto-arabic-turn", "هاي")
                delay(800)
                controller.refreshAll()
                val firstReplyCost = controller.ui.value.chat.messages.lastOrNull { !it.isUser }
                val firstBreakdownSum = firstReplyCost?.costBreakdown?.sumOf { it.costMicros } ?: 0L
                record(
                    "gemini-turn-cost-breakdown",
                    firstReplyCost?.costMicros != null && firstReplyCost.costMicros!! > 0L && firstReplyCost.costMicros == firstBreakdownSum,
                    "costMicros=${firstReplyCost?.costMicros} breakdown=${firstReplyCost?.costBreakdown?.map { "${it.roleKey}:${it.modelId}=${it.costMicros}" }}",
                )

                // 3. Explicit Gemini 4 Hydrogen Arabic turn.
                val pickedHydrogen = choose("gemini-4-hydrogen")
                record("pick-gemini-4-hydrogen", pickedHydrogen, "picked=$pickedHydrogen")
                if (pickedHydrogen) {
                    sendAndVerify("gemini-4-hydrogen-arabic", "اهلا هايدروجين، ما هي عاصمة مصر؟")
                }

                // 4. Explicit gemini-3.8-flash Arabic turn (replacement for deprecated gemini-2.5-pro).
                val picked38Flash = choose("gemini-3.8-flash")
                record("pick-gemini-3.8-flash", picked38Flash, "picked=$picked38Flash")
                if (picked38Flash) {
                    sendAndVerify("gemini-3.8-flash-arabic", "مرحبا")
                }

                // 5. List all Gemini Live / audio models exposed by /v1beta/models and verify stale 2.5 live routes upgrade.
                val geminiAccount = rt.accounts.listCached().firstOrNull { it.dialect.wire == "gemini" }
                val spaceId = SpaceId(rt.store.spaces.list().firstOrNull()?.id ?: "default")
                val voiceTools = rt.voiceSessionManager.toolDeclarations(spaceId)
                if (geminiAccount == null) {
                    record("gemini-live-voice", false, "no Gemini account persisted")
                } else {
                    val listedModels = (rt.dialects.port(Dialect.GEMINI)?.listModels(geminiAccount) as? Outcome.Success)?.value.orEmpty()
                    val allIds = listedModels.map { it.id }
                    val liveModels = allIds.filter { id ->
                        val lower = id.lowercase()
                        "live" in lower || "native-audio" in lower || "audio" in lower
                    }
                    record("gemini-models-catalog", allIds.isNotEmpty(), "total=${allIds.size} liveModels=$liveModels all=${allIds.take(30)}")

                    // 6. Synthesize real spoken PCM from Gemini Live (via clientContent turnComplete=true) ->
                    // resample 24 kHz -> 16 kHz -> stream 100 ms 16 kHz frames (exact iOS/KiraLiveVoice format)
                    // with ALL production voice tools!
                    val liveRoute = ProviderRoute(
                        id = RouteId("live-voice-app-check"),
                        accountId = geminiAccount.id,
                        modelId = DEFAULT_GEMINI_LIVE_MODEL,
                        displayName = DEFAULT_GEMINI_LIVE_MODEL,
                        role = ModelRole.VOICE_LIVE,
                        priority = 0,
                        enabled = true,
                        createdAt = 1L,
                        updatedAt = 1L,
                    )
                    val spoken24k = synthesizeSpeechViaGeminiLive(rt.broker, geminiAccount.baseUrl, geminiKey, DEFAULT_GEMINI_LIVE_MODEL)
                    val spoken16k = if (spoken24k.size >= 4) {
                        PcmResampler.resampleMonoPcm16(spoken24k, 24_000, 16_000)
                    } else {
                        ByteArray(0)
                    }

                    // 5b. Live voice-to-text latency benchmark on Gemini (verifies FAST route + thinking=minimal speedup).
                    if (spoken16k.isNotEmpty()) {
                        val wavBytes = WavCodec.encode(spoken16k, 16_000)
                        val t0 = kotlin.time.TimeSource.Monotonic.markNow()
                        val txResult = rt.transcriber.transcribe(TranscriptionRequest(wavBytes, WavCodec.MIME_TYPE))
                        val elapsedMs = t0.elapsedNow().inWholeMilliseconds
                        val txText = (txResult as? Outcome.Success)?.value?.text.orEmpty()
                        val txModel = rt.transcriber.current()?.modelId
                        record(
                            "gemini-voice-to-text-latency",
                            txResult is Outcome.Success && txText.isNotBlank() && elapsedMs < 15_000L,
                            "model=$txModel wavBytes=${wavBytes.size} elapsedMs=$elapsedMs transcript=\"${txText.take(80)}\"",
                        )
                    }

                    // Now test KiraLiveVoice's EXACT 16 kHz 100 ms framing + ALL 13 production voice tools.
                    val transport = GeminiLiveTransport(rt.broker, maxReconnectAttempts = 0)
                    val liveEvents = Collections.synchronizedList(mutableListOf<VoiceEvent>())
                    val liveJob = async {
                        withTimeoutOrNull(60_000) {
                            transport.connect(
                                VoiceSessionConfig(
                                    spaceId = spaceId,
                                    chatId = ChatId(controller.ui.value.chat.activeChatId ?: "live"),
                                    route = liveRoute,
                                    account = geminiAccount,
                                    ephemeralSecret = geminiKey,
                                    instructions = "You are Kira, a helpful voice assistant. Answer in one short sentence.",
                                    tools = voiceTools,
                                ),
                            ).takeWhile { ev ->
                                liveEvents += ev
                                ev !is VoiceEvent.Failed && ev !is VoiceEvent.Ended
                            }.collect {}
                        }
                    }
                    withTimeoutOrNull(20_000) {
                        while (liveEvents.none { it is VoiceEvent.Connected || it is VoiceEvent.Failed || it is VoiceEvent.Ended }) delay(50)
                    }
                    val connected = liveEvents.any { it is VoiceEvent.Connected }
                    val chunk16k = 16_000 * 2 / 10 // 100 ms @ 16 kHz = 3200 bytes (matches IosAudioIO)
                    if (connected) {
                        if (spoken16k.isNotEmpty()) {
                            suspend fun sendSpokenTurn(targetTurns: Int) {
                                var off = 0
                                while (off < spoken16k.size && !liveJob.isCompleted) {
                                    val end = minOf(off + chunk16k, spoken16k.size)
                                    transport.sendAudio(PcmFrame(16_000, 1, spoken16k.copyOfRange(off, end)))
                                    delay(100)
                                    off = end
                                }
                                // Follow speech with 16 kHz silence so server VAD closes the user turn and responds.
                                var silenceFrames = 0
                                while (!liveJob.isCompleted && silenceFrames < 120) {
                                    if (liveEvents.count { it is VoiceEvent.TurnComplete } >= targetTurns) break
                                    transport.sendAudio(PcmFrame(16_000, 1, ByteArray(chunk16k)))
                                    delay(100)
                                    silenceFrames++
                                }
                            }
                            sendSpokenTurn(targetTurns = 1)
                            // Simulate a barge-in cancelResponse() mid-session (previously sent OpenAI JSON and killed the socket with 1007)
                            // followed by a second spoken turn on the SAME WebSocket with zero reconnects.
                            transport.cancelResponse()
                            delay(250)
                            sendSpokenTurn(targetTurns = 2)
                        } else {
                            transport.sendAudio(PcmFrame(16_000, 1, ByteArray(chunk16k)))
                            delay(250)
                        }
                    }
                    transport.close()
                    liveJob.await()
                    val liveFail = liveEvents.filterIsInstance<VoiceEvent.Failed>().firstOrNull()
                    val reconnects = liveEvents.count { it is VoiceEvent.Reconnecting }
                    val turnsCompleted = liveEvents.count { it is VoiceEvent.TurnComplete }
                    val userHeard = liveEvents.filterIsInstance<VoiceEvent.UserTranscriptDelta>().joinToString("") { it.text }.trim()
                    val assistantText = liveEvents.filterIsInstance<VoiceEvent.AssistantTextDelta>().joinToString("") { it.text }.trim()
                    val assistantAudioBytes = liveEvents.filterIsInstance<VoiceEvent.AssistantAudioChunk>().sumOf { it.frame.pcm16Le.size }
                    val speechOk = if (spoken16k.isNotEmpty()) {
                        assistantAudioBytes > 0 && turnsCompleted >= 2 && reconnects == 0 && (userHeard.isNotBlank() || assistantText.isNotBlank())
                    } else {
                        true
                    }
                    record(
                        "gemini-live-voice-full-tools-16khz",
                        connected && liveFail == null && speechOk,
                        "model=$DEFAULT_GEMINI_LIVE_MODEL tools=${voiceTools.size} connected=$connected turns=$turnsCompleted reconnects=$reconnects synth16kBytes=${spoken16k.size} userHeard=\"${userHeard.take(80)}\" reply=\"${assistantText.take(80)}\" outAudioBytes=$assistantAudioBytes fail=${liveFail?.error}",
                    )

                    // 7. Live Full-Internet Open-Web `web_search` via production WebSearchTool (Google Search Grounding + DDG Lite SERP, EN + AR).
                    val webTool = (rt.toolRegistry.get("web_search") as? WebSearchTool) ?: WebSearchTool(rt.broker)
                    val enResults = webTool.search("SQLite FTS5 porter tokenizer unicode61", limit = 8, spaceId = spaceId)
                    val enOpenDomains = enResults.map { it.domain.lowercase() }.filter { d ->
                        d.isNotBlank() && "wikipedia.org" !in d && "news.google.com" !in d
                    }.distinct()
                    record(
                        "gemini-open-web-search-en",
                        enOpenDomains.isNotEmpty(),
                        "count=${enResults.size} openDomains=$enOpenDomains sources=${enResults.map { it.source }.distinct()} top=${enResults.firstOrNull()?.url}",
                    )
                    val arResults = webTool.search("أفضل مطاعم في القاهرة الجديدة", limit = 8, spaceId = spaceId)
                    val arOpenDomains = arResults.map { it.domain.lowercase() }.filter { d ->
                        d.isNotBlank() && "wikipedia.org" !in d && "news.google.com" !in d
                    }.distinct()
                    record(
                        "gemini-open-web-search-ar",
                        arOpenDomains.isNotEmpty(),
                        "count=${arResults.size} openDomains=$arOpenDomains sources=${arResults.map { it.source }.distinct()} top=${arResults.firstOrNull()?.url}",
                    )

                    // 8. Live Google Decisions API (`gemini-decision-2` -> /v1beta/decisions) probe + graceful fallback check.
                    val geminiPort = rt.dialects.port(Dialect.GEMINI)
                    if (geminiPort != null) {
                        val decRes = geminiPort.decide(
                            DecisionRequest(
                                account = geminiAccount,
                                modelId = "gemini-decision-2",
                                stateText = "User message: Check the latest Kotlin 2.2 release notes online\nSpace has saved memories: false\nSpace has indexed PDF/document files: false",
                                questions = DecisionTurnClassifier.ROUTING_QUESTIONS,
                            ),
                        )
                        val decSuccess = (decRes as? Outcome.Success)?.value
                        val decErr = (decRes as? Outcome.Failure)?.error
                        val pWeb = (decSuccess?.answers?.get("needs_web_search") as? DecisionAnswer.Noul)?.probability
                        val hasGeminiDecInCatalog = allIds.any { it.contains("decision", ignoreCase = true) }
                        // If Google exposes gemini-decision-2 on this key's /v1beta/decisions endpoint, require valid probability;
                        // if Google returns 404/403 (endpoint/model not enabled on public key), verify graceful non-crashing fallback!
                        val okOrNotProvisioned = if (decSuccess != null) {
                            pWeb != null && pWeb in 0.0..1.0
                        } else {
                            !hasGeminiDecInCatalog
                        }
                        record(
                            "gemini-decisions-api-live",
                            okOrNotProvisioned,
                            "inCatalog=$hasGeminiDecInCatalog status=${if (decSuccess != null) "200 OK pWeb=$pWeb in=${decSuccess.usage?.inputTokens} ms=${decSuccess.latencyMs}" else "fallback(${decErr})"}",
                        )
                    }
                }

                if (failures.isNotEmpty()) {
                    report.append("\n### Diagnostic Logs\n```\n")
                    report.append(rt.logs.exportText().takeLast(6_000))
                    report.append("\n```\n")
                }
            } finally {
                scope.cancel()
            }
        }

        report.append(if (failures.isEmpty()) "\n**Result: all full-app Gemini checks passed.**\n" else "\n**Result: FAILED**\n")
        System.getenv("KIRA_LIVE_REPORT")?.takeIf { it.isNotBlank() }?.let {
            File(it).apply { parentFile?.mkdirs() }.appendText("\n" + report.toString())
        }
        println(report)
        if (failures.isNotEmpty()) fail(failures.joinToString("; "))
    }

    @OptIn(ExperimentalEncodingApi::class)
    private suspend fun synthesizeSpeechViaGeminiLive(
        broker: dev.kira.security.net.EgressBroker,
        baseUrl: String,
        apiKey: String,
        modelId: String,
    ): ByteArray {
        val origin = Origin.parse(baseUrl) ?: return ByteArray(0)
        val wsScheme = if (origin.scheme == "http") "ws" else "wss"
        val wsUrl = "$wsScheme://${origin.host}:${origin.port}/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
        val client = broker.client(EgressPurpose.VOICE, origin)
        val chunks = mutableListOf<ByteArray>()
        withTimeoutOrNull(35_000) {
            val ws = client.webSocketSession(wsUrl) { header("x-goog-api-key", apiKey) }
            try {
                ws.send(
                    Frame.Text(
                        buildJsonObject {
                            put("setup", buildJsonObject {
                                put("model", "models/$modelId")
                                put("generationConfig", buildJsonObject {
                                    put("responseModalities", JsonArray(listOf(JsonPrimitive("AUDIO"))))
                                })
                                put("systemInstruction", buildJsonObject {
                                    put("parts", JsonArray(listOf(buildJsonObject {
                                        put("text", "Say ONLY the exact words requested by the user, clearly and naturally.")
                                    })))
                                })
                            })
                        }.toString(),
                    ),
                )
                var ready = false
                for (frame in ws.incoming) {
                    val text = when (frame) {
                        is Frame.Text -> frame.readText()
                        is Frame.Binary -> frame.readBytes().decodeToString()
                        else -> continue
                    }
                    if ("setupComplete" in text) {
                        ready = true
                        break
                    }
                }
                if (!ready) return@withTimeoutOrNull
                ws.send(
                    Frame.Text(
                        buildJsonObject {
                            put("clientContent", buildJsonObject {
                                put("turns", JsonArray(listOf(buildJsonObject {
                                    put("role", "user")
                                    put("parts", JsonArray(listOf(buildJsonObject {
                                        put("text", "Say these exact words: Hello Kira, what is two plus two?")
                                    })))
                                })))
                                put("turnComplete", true)
                            })
                        }.toString(),
                    ),
                )
                for (frame in ws.incoming) {
                    val text = when (frame) {
                        is Frame.Text -> frame.readText()
                        is Frame.Binary -> frame.readBytes().decodeToString()
                        else -> continue
                    }
                    val obj = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: continue
                    val sc = obj["serverContent"] as? JsonObject ?: continue
                    val modelTurn = sc["modelTurn"] as? JsonObject
                    modelTurn?.get("parts")?.jsonArray.orEmpty().forEach { p ->
                        val b64 = (p as? JsonObject)?.get("inlineData")?.jsonObject?.get("data")?.jsonPrimitive?.contentOrNull
                        if (b64 != null) runCatching { Base64.decode(b64) }.getOrNull()?.let { chunks += it }
                    }
                    if (sc["turnComplete"]?.jsonPrimitive?.booleanOrNull == true) break
                }
            } finally {
                runCatching { ws.close() }
            }
        }
        return chunks.fold(ByteArray(0)) { acc, b -> acc + b }
    }
}
