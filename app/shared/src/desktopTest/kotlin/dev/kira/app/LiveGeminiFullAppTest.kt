package dev.kira.app

import dev.kira.app.di.isolatedKira
import dev.kira.core.model.ChatId
import dev.kira.core.model.RouteId
import dev.kira.core.model.SpaceId
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.ProviderRoute
import dev.kira.domain.voice.GeminiLiveTransport
import dev.kira.domain.voice.PcmFrame
import dev.kira.domain.voice.VoiceEvent
import dev.kira.domain.voice.VoiceSessionConfig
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

                // 2. Real Arabic turn on Auto (all 20+ production tools sent to Gemini).
                controller.createNewChat()
                sendAndVerify("auto-arabic-turn", "هاي")

                // 3. Explicit Gemini 4 Hydrogen Arabic turn.
                val pickedHydrogen = choose("gemini-4-hydrogen")
                record("pick-gemini-4-hydrogen", pickedHydrogen, "picked=$pickedHydrogen")
                if (pickedHydrogen) {
                    sendAndVerify("gemini-4-hydrogen-arabic", "اهلا هايدروجين، ما هي عاصمة مصر؟")
                }

                // 4. Explicit gemini-2.5-pro Arabic turn (if available on this API key).
                val picked25Pro = choose("gemini-2.5-pro")
                if (picked25Pro) {
                    sendAndVerify("gemini-2.5-pro-arabic", "مرحبا")
                } else {
                    report.append("- **INFO** `pick-gemini-2.5-pro`: not listed by this key's /v1beta/models (skipped)\n")
                }

                // 5. Gemini Live Voice WebSocket with the app's FULL production voice tool declarations.
                val geminiAccount = rt.accounts.listCached().firstOrNull { it.dialect.wire == "gemini" }
                val spaceId = SpaceId(rt.store.spaces.list().firstOrNull()?.id ?: "default")
                val voiceTools = rt.voiceSessionManager.toolDeclarations(spaceId)
                if (geminiAccount == null) {
                    record("gemini-live-voice", false, "no Gemini account persisted")
                } else {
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
                    val transport = GeminiLiveTransport(rt.broker, maxReconnectAttempts = 0)
                    val liveEvents = Collections.synchronizedList(mutableListOf<VoiceEvent>())
                    val liveJob = async {
                        withTimeoutOrNull(30_000) {
                            transport.connect(
                                VoiceSessionConfig(
                                    spaceId = spaceId,
                                    chatId = ChatId(controller.ui.value.chat.activeChatId ?: "live"),
                                    route = liveRoute,
                                    account = geminiAccount,
                                    ephemeralSecret = geminiKey,
                                    instructions = "You are Kira.",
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
                    if (connected) {
                        transport.sendAudio(PcmFrame(24_000, 1, ByteArray(24_000 * 2 / 10)))
                        delay(250)
                    }
                    transport.close()
                    liveJob.await()
                    val liveFail = liveEvents.filterIsInstance<VoiceEvent.Failed>().firstOrNull()
                    record(
                        "gemini-live-voice-full-tools",
                        connected && liveFail == null,
                        "model=$DEFAULT_GEMINI_LIVE_MODEL tools=${voiceTools.size} connected=$connected fail=${liveFail?.error}",
                    )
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
}
