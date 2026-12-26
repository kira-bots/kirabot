package dev.kira.app

import dev.kira.app.di.isolatedKira
import dev.kira.core.model.PartKind
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.Origin
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.voice.AudioIOPort
import dev.kira.domain.voice.AudioRoute
import dev.kira.domain.voice.PcmFrame
import dev.kira.platform.audio.PcmResampler
import dev.kira.ui.chat.ChatIssue
import dev.kira.ui.settings.ModelProvider
import dev.kira.ui.settings.ModelSetupInput
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.header
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readBytes
import io.ktor.websocket.readText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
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
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.Collections
import javax.imageio.ImageIO
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.fail

/**
 * Real OpenCode Go and Gemini through the app controller, as a user drives them:
 * - chat: provider switching mid-chat with the history carried across, the model picker's choice reaching that
 *   provider (the usage ledger records the provider's own usage for the chat and model), streaming, Arabic, a bad
 *   key refused at setup, and everything still there after a restart;
 * - attachments: an image, a PDF, a text file and a recording reach the model and are answered from; an unsupported
 *   type, a file over the limit and a recording sent to a model that cannot hear are refused with the right message;
 * - voice messages: English and Egyptian Arabic speech recorded through the app's microphone port, transcribed by
 *   Gemini, sent, stored encrypted and played back.
 *
 * Hosted runners have no microphone, so the test inputs are synthesized directly via Gemini Live (zero OpenAI
 * dependency), resampled from 24 kHz to 16 kHz, and fed to the app's audio port. Gemini Live is also covered by
 * `GeminiLiveSmokeTest` (suite `gemini-voice`). Runs only when `KIRA_LIVE_GEMINI_KEY`, `KIRA_LIVE_OPENCODE_KEY`,
 * and `KIRA_LIVE_APP=1` are set (`live-openai.yml` suite `providers-app`). Times come from a GitHub runner and
 * are indicative.
 */
class LiveProvidersAppTest {
    private class Check(val area: String, val name: String, val ok: Boolean, val detail: String)

    /** The app's microphone: plays [next] once per recording at 16 kHz, then silence until capture stops. */
    private class SpeechAudio : AudioIOPort {
        override val route = MutableStateFlow(AudioRoute.SYSTEM_DEFAULT)
        override val micActive = MutableStateFlow(false)
        val played: MutableList<PcmFrame> = Collections.synchronizedList(mutableListOf())
        @Volatile var next: ByteArray = ByteArray(0)
        @Volatile var finished = false

        override fun startCapture(sampleRateHz: Int): Flow<PcmFrame> = flow {
            micActive.value = true
            finished = false
            val pcm = next
            val frameBytes = sampleRateHz * 2 / 10
            var at = 0
            while (at < pcm.size) {
                val end = minOf(pcm.size, at + frameBytes)
                emit(PcmFrame(sampleRateHz, 1, pcm.copyOfRange(at, end)))
                at = end
                delay(20)
            }
            finished = true
            while (true) {
                emit(PcmFrame(sampleRateHz, 1, ByteArray(frameBytes)))
                delay(100)
            }
        }

        override suspend fun playPcm(frame: PcmFrame) {
            played += frame
        }

        override fun stopPlaybackNow() = Unit
        override fun stopCapture() {
            micActive.value = false
        }
    }

    @Test fun providersThroughTheApp() {
        val openCodeKey = System.getenv("KIRA_LIVE_OPENCODE_KEY")?.trim().orEmpty()
        val geminiKey = System.getenv("KIRA_LIVE_GEMINI_KEY")?.trim().orEmpty()
        if (openCodeKey.isEmpty() || geminiKey.isEmpty() || System.getenv("KIRA_LIVE_APP") != "1") return
        System.setProperty("java.awt.headless", "true")
        val openCodeModel = System.getenv("KIRA_LIVE_OPENCODE_MODEL")?.trim().takeUnless { it.isNullOrEmpty() } ?: DEFAULT_OPENCODE_CHAT_MODEL
        val geminiModel = System.getenv("KIRA_LIVE_GEMINI_MODEL")?.trim().takeUnless { it.isNullOrEmpty() } ?: "gemini-3.5-flash-lite"
        val checks = mutableListOf<Check>()
        fun check(area: String, name: String, ok: Boolean, detail: String) {
            checks += Check(area, name, ok, detail.replace("|", "/").replace("\n", " "))
        }

        val directory = Files.createTempDirectory("kira-live-providers").toFile().apply { deleteOnExit() }
        val secrets = InMemorySecretStore()
        val audio = SpeechAudio()
        val english = "Please remind me to call the plumber on Thursday at five."
        val egyptian = "فكرني أشتري عيش وجبنة بكرة الصبح."
        val meeting = "The team meeting has moved to Thursday afternoon."

        var chatId: String? = null
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val koin = isolatedKira(testPlatform(directory, secrets, audio = audio)).koin
                val controller = KiraAppController(koin, scope)
                val rt = assertNotNull(controller.start())

                // Setup: both providers through the same entry point as Settings (zero OpenAI dependency).
                val openCodeOk = controller.configureModel(ModelSetupInput(ModelProvider.OPENCODE_GO, "", openCodeKey, openCodeModel, ""))
                val geminiOk = controller.configureModel(ModelSetupInput(ModelProvider.GEMINI, "", geminiKey, geminiModel, "", geminiModel))
                check("Chat", "OpenCode Go and Gemini accounts added", openCodeOk && geminiOk, "OpenCode Go $openCodeOk, Gemini $geminiOk")
                if (!openCodeOk || !geminiOk) fail("setup failed: ${checks.joinToString { it.detail }}")

                // Synthesize spoken test inputs via Gemini Live (24 kHz -> 16 kHz PCM16, zero OpenAI dependency).
                val geminiBase = "https://generativelanguage.googleapis.com"
                val englishPcm = speechViaGeminiLive16k(rt.broker, geminiBase, geminiKey, english)
                val egyptianPcm = speechViaGeminiLive16k(rt.broker, geminiBase, geminiKey, egyptian)
                val meetingPcm = speechViaGeminiLive16k(rt.broker, geminiBase, geminiKey, meeting)
                if (englishPcm.isEmpty() || egyptianPcm.isEmpty() || meetingPcm.isEmpty()) {
                    fail("Gemini Live speech synthesis returned empty audio (en=${englishPcm.size}, eg=${egyptianPcm.size}, mtg=${meetingPcm.size})")
                }

                suspend fun choose(modelId: String): Boolean {
                    val picker = controller.modelPicker ?: return false
                    picker.open()
                    val option = withTimeoutOrNull(60_000) {
                        controller.ui.first { ui -> ui.modelPicker.sections.any { s -> s.models.any { it.modelId == modelId } } }
                            .modelPicker.sections.flatMap { it.models }.first { it.modelId == modelId }
                    } ?: return false.also { picker.dismiss() }
                    picker.choose(option.key)
                    // Choosing closes the sheet (its model list is then empty), so read the chip: Manual, on this model.
                    return withTimeoutOrNull(20_000) {
                        controller.ui.first { ui -> ui.modelPicker.let { !it.open && !it.auto && it.manualModel == option.title } }
                    } != null
                }

                /** Sends [text] and returns the reply, its "Answered by" label and the models the usage ledger billed. */
                suspend fun turn(text: String): Triple<String, String?, Set<String>> {
                    val since = System.currentTimeMillis()
                    val before = controller.ui.value.chat.messages.count { !it.isUser }
                    withTimeoutOrNull(120_000) { controller.sendMessage(text) }
                    val replies = controller.ui.value.chat.messages.filter { !it.isUser }
                    val reply = replies.takeIf { it.size > before }?.lastOrNull()
                    val cid = controller.ui.value.chat.activeChatId
                    val billed = rt.store.usage.listSince(since).filter { it.chat_id == cid }.map { it.model_id }.toSet()
                    return Triple(reply?.text.orEmpty(), reply?.routeLabel, billed)
                }

                // Chat: switch providers in one chat; each choice reaches its provider and the history carries over.
                controller.createNewChat()
                val (r1, _, _) = turn("Remember this codeword for this chat: PELICAN-47. Reply with just OK.")
                check("Chat", "first turn answered (Auto)", r1.isNotBlank(), "\"${r1.take(60)}\"")
                chatId = controller.ui.value.chat.activeChatId
                check("Chat", "OpenCode Go chosen in the picker", choose(openCodeModel), openCodeModel)
                val (r2, label2, billed2) = turn("Reply with the single word: ready")
                check("Chat", "the chosen OpenCode Go model answered", openCodeModel in billed2 && r2.isNotBlank(), "billed $billed2; label $label2; \"${r2.take(40)}\"")
                check("Chat", "Gemini chosen in the picker", choose(geminiModel), geminiModel)
                val (r3, label3, billed3) = turn("What codeword did I give you earlier in this chat? Reply with the codeword only.")
                check("Chat", "the chosen Gemini model answered", geminiModel in billed3 && r3.isNotBlank(), "billed $billed3; label $label3")
                check("Chat", "history carried from OpenCode Go turns to Gemini", "PELICAN-47" in r3.uppercase(), "\"${r3.take(60)}\"")
                check("Chat", "the reply shows which model answered", label3 != null && (geminiModel in label3 || "Gemini" in label3), "label $label3")

                // Streaming: the reply grows on screen before it completes.
                val lengths = Collections.synchronizedList(mutableListOf<Int>())
                val watcher = scope.launch {
                    controller.ui.collect { ui ->
                        if (ui.chat.streaming) ui.chat.messages.lastOrNull { !it.isUser }?.text?.length?.let { if (lengths.lastOrNull() != it) lengths += it }
                    }
                }
                val streamStart = System.nanoTime()
                val (r4, _, _) = turn("Write the numbers from one to forty in English words, separated by commas.")
                watcher.cancel()
                val growth = lengths.zipWithNext().count { (a, b) -> b > a }
                check("Chat", "Gemini streams the reply", growth >= 2 && r4.length > 100, "${lengths.size} partial lengths, $growth increases, ${r4.length} chars, ${(System.nanoTime() - streamStart) / 1_000_000} ms")

                // Arabic.
                val (r5, _, _) = turn("ما هي عاصمة مصر؟ أجب بكلمة واحدة.")
                check("Chat", "Gemini answers in Arabic", "القاهرة" in r5 || "القاهره" in r5, "\"${r5.take(40)}\"")

                // Attachments to Gemini.
                suspend fun attach(name: String, mime: String, bytes: ByteArray): ChatIssue? {
                    controller.addAttachment(PickedFile(name, mime, bytes)).join()
                    return controller.ui.value.chat.issue
                }
                controller.createNewChat()
                check("Attachments", "Gemini chosen for a new chat", choose(geminiModel), geminiModel)
                attach("number.png", "image/png", png("731"))
                val (a1, _, _) = turn("What number is written in the attached image? Reply with the number only.")
                check("Attachments", "Gemini reads an image", "731" in a1, "\"${a1.take(40)}\"")
                attach("brief.pdf", "application/pdf", pdf("The secret fruit is mango."))
                val (a2, _, _) = turn("According to the attached PDF, what is the secret fruit? One word.")
                check("Attachments", "Gemini reads a PDF", "mango" in a2.lowercase(), "\"${a2.take(40)}\"")
                attach("notes.txt", "text/plain", "Project code name: ORCHID. Launch week: 12.".toByteArray())
                val (a3, _, _) = turn("What is the project code name in the attached notes? One word.")
                check("Attachments", "Gemini reads a text file", "orchid" in a3.lowercase(), "\"${a3.take(40)}\"")
                attach("meeting.wav", "audio/wav", wav(meetingPcm))
                val (a4, _, _) = turn("Listen to the attached recording. Which day was the meeting moved to? Answer with the day only.")
                check("Attachments", "Gemini hears an audio file", "thursday" in a4.lowercase(), "\"${a4.take(40)}\"")
                val attachmentChat = controller.ui.value.chat.activeChatId

                // OpenCode Go reads the image too; a recording sent to a model that cannot hear is refused honestly.
                check("Attachments", "OpenCode Go chosen", choose(openCodeModel), openCodeModel)
                attach("number.png", "image/png", png("508"))
                val (a5, _, billed5) = turn("What number is written in the attached image? Reply with the number only.")
                check("Attachments", "OpenCode Go reads an image", "508" in a5 && openCodeModel in billed5, "\"${a5.take(40)}\"; billed $billed5")
                attach("meeting.wav", "audio/wav", wav(meetingPcm))
                withTimeoutOrNull(60_000) { controller.sendMessage("What day is the meeting?") }
                val audioIssue = controller.ui.value.chat.issue
                check("Attachments", "audio to a model that cannot hear says so", audioIssue == ChatIssue.ATTACHMENT_MODEL, "issue $audioIssue")

                // Refusals before anything is sent.
                val typeIssue = attach("setup.exe", "application/x-msdownload", ByteArray(64) { it.toByte() })
                check("Attachments", "an unsupported type is refused", typeIssue == ChatIssue.ATTACHMENT_TYPE, "issue $typeIssue")
                val sizeIssue = attach("huge.png", "image/png", ByteArray(MAX_IMAGE_BYTES + 1))
                check("Attachments", "an image over 10 MB is refused", sizeIssue == ChatIssue.ATTACHMENT_TOO_LARGE, "issue $sizeIssue")

                // Voice messages: record through the app's microphone port, transcribe, send, play back.
                suspend fun voice(pcm: ByteArray, expect: List<String>, label: String) {
                    controller.createNewChat()
                    audio.next = pcm
                    val egressBefore = rt.store.egressLog.listRecent(1).firstOrNull()?.at ?: 0L
                    audio.finished = false // the previous recording left it set; capture resets it only once it starts
                    controller.startVoiceRecording()
                    withTimeoutOrNull(60_000) { while (!audio.finished) delay(50) }
                    delay(300)
                    controller.stopVoiceRecording().join()
                    val draft = withTimeoutOrNull(90_000) { controller.ui.first { it.chat.voice.draft != null || it.chat.issue != null } }?.chat?.voice?.draft
                    val transcript = draft?.transcript.orEmpty()
                    val via = rt.store.egressLog.listRecent(10).filter { it.at > egressBefore && it.purpose == "PROVIDER" }.map { it.origin }.distinct()
                    check("Voice messages", "$label speech is transcribed", expect.any { it in transcript.lowercase() }, "\"$transcript\" via $via; ${draft?.durationMillis} ms recorded")
                    controller.sendVoiceMessage(transcript.ifBlank { "(empty)" }).join()
                    withTimeoutOrNull(120_000) { controller.ui.first { !it.chat.streaming && it.chat.messages.any { m -> !m.isUser } } }
                    controller.refreshAll()
                    val sent = controller.ui.value.chat.messages.lastOrNull { it.isUser }
                    val stored = sent?.let { rt.store.messages.parts(it.id).any { p -> p.kind == PartKind.AUDIO.wire && p.ref != null } } == true
                    check("Voice messages", "$label message keeps its recording", stored && (sent?.voiceDurationMillis ?: 0) > 0, "duration ${sent?.voiceDurationMillis} ms")
                    audio.played.clear()
                    sent?.let { controller.playVoiceMessage(it.id).join() }
                    withTimeoutOrNull(30_000) { controller.ui.first { it.chat.voice.playingMessageId == null } }
                    val playedMs = audio.played.sumOf { it.pcm16Le.size } * 1000L / (16_000 * 2)
                    check("Voice messages", "$label recording plays back", playedMs > 500, "$playedMs ms played")
                }
                voice(englishPcm, listOf("plumber", "thursday"), "English")
                voice(egyptianPcm, listOf("عيش", "جبن"), "Egyptian Arabic")

                // The recording is stored encrypted: no RIFF header in any blob on disk.
                val plainWav = File(directory, "blobs").walkTopDown().filter { it.isFile }.any { f -> f.readBytes().let { b -> b.size > 4 && String(b, 0, 4) == "RIFF" } }
                check("Voice messages", "recordings are encrypted at rest", !plainWav, if (plainWav) "a plain WAV is on disk" else "no plain WAV among the stored blobs")

                // Restart: chats, the per-chat model choice, the "Answered by" labels and attachments are still there.
                controller.shutdown()
                val koin2 = isolatedKira(testPlatform(directory, secrets, audio = audio)).koin
                val again = KiraAppController(koin2, scope)
                val rt2 = assertNotNull(again.start())
                val firstChat = chatId
                if (firstChat != null) {
                    again.selectChat(firstChat)
                    withTimeoutOrNull(20_000) { again.ui.first { it.chat.activeChatId == firstChat && it.chat.messages.isNotEmpty() } }
                    val messages = again.ui.value.chat.messages
                    check("Restart", "the switched chat is intact", messages.size >= 10 && messages.any { "PELICAN-47" in it.text }, "${messages.size} messages")
                    check("Restart", "answer labels survive", messages.count { !it.isUser && it.routeLabel != null } >= 4, "${messages.count { !it.isUser && it.routeLabel != null }} labelled replies")
                    val selected = again.ui.value.modelPicker.let { p -> p.auto to p.manualModel }
                    check("Restart", "the chat's model choice survives", !selected.first && selected.second?.contains(geminiModel.substringBefore('-'), ignoreCase = true) == true, "auto ${selected.first}, manual ${selected.second}")
                }
                if (attachmentChat != null) {
                    again.selectChat(attachmentChat)
                    withTimeoutOrNull(20_000) { again.ui.first { it.chat.activeChatId == attachmentChat && it.chat.messages.isNotEmpty() } }
                    val files = again.ui.value.chat.messages.flatMap { it.attachments }
                    check("Restart", "attachments survive", files.size >= 5, "$files")
                }
                again.shutdown()
                rt2.hashCode()

                // A bad key: setup works offline and stores it; the first send says the provider settings need
                // attention, and no reply pretends to answer.
                val badDir = Files.createTempDirectory("kira-live-badkey").toFile().apply { deleteOnExit() }
                val bad = KiraAppController(isolatedKira(testPlatform(badDir, InMemorySecretStore(), audio = audio)).koin, scope)
                assertNotNull(bad.start())
                bad.configureModel(ModelSetupInput(ModelProvider.GEMINI, "", "AIza-not-a-real-key-000000000000000", geminiModel, ""))
                bad.createNewChat()
                withTimeoutOrNull(60_000) { bad.sendMessage("Hello") }
                val badIssue = bad.ui.value.chat.issue
                val badReply = bad.ui.value.chat.messages.lastOrNull { !it.isUser }
                check("Chat", "a bad Gemini key is reported as a settings problem", badIssue == ChatIssue.PROVIDER_SETTINGS, "issue $badIssue; reply state ${badReply?.stateLabel}; text \"${badReply?.text?.take(40)}\"")
                bad.shutdown()
            } catch (e: Exception) {
                check("Run", "the run finished", false, "${e::class.simpleName}: ${e.message}")
            } finally {
                scope.cancel()
            }
        }

        val failed = checks.filter { !it.ok }
        val report = buildString {
            append("## Providers through the app (OpenCode Go `$openCodeModel`, Gemini `$geminiModel`)\n\n")
            append("| Area | Check | Result | Detail |\n| --- | --- | --- | --- |\n")
            checks.forEach { append("| ${it.area} | ${it.name} | ${if (it.ok) "PASS" else "FAIL"} | ${it.detail} |\n") }
            append("\n**Result: ${if (failed.isEmpty()) "PASSED" else "FAILED (${failed.size} of ${checks.size})"}**\n")
        }
        System.getenv("KIRA_LIVE_REPORT")?.takeIf { it.isNotBlank() }?.let { File(it).apply { parentFile?.mkdirs() }.writeText(report) }
        println(report)
        if (failed.isNotEmpty()) fail(failed.joinToString("; ") { "${it.area}: ${it.name} (${it.detail})" })
    }

    /** Test setup only: synthesize speech for [text] via Gemini Live (24 kHz -> 16 kHz PCM16, zero OpenAI dependency). */
    private suspend fun speechViaGeminiLive16k(
        broker: EgressBroker,
        baseUrl: String,
        apiKey: String,
        text: String,
    ): ByteArray {
        val pcm24k = synthesizeSpeechViaGeminiLive(broker, baseUrl, apiKey, DEFAULT_GEMINI_LIVE_MODEL, text)
        return if (pcm24k.size >= 4) PcmResampler.resampleMonoPcm16(pcm24k, 24_000, 16_000) else ByteArray(0)
    }

    @OptIn(ExperimentalEncodingApi::class)
    private suspend fun synthesizeSpeechViaGeminiLive(
        broker: EgressBroker,
        baseUrl: String,
        apiKey: String,
        modelId: String,
        phrase: String,
    ): ByteArray {
        val origin = Origin.parse(baseUrl) ?: return ByteArray(0)
        val wsScheme = if (origin.scheme == "http") "ws" else "wss"
        val wsUrl = "$wsScheme://${origin.host}:${origin.port}/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
        val client = broker.client(EgressPurpose.VOICE, origin)
        val chunks = mutableListOf<ByteArray>()
        withTimeoutOrNull(45_000) {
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
                                        put("text", "Say these exact words: $phrase")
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

    private fun wav(pcm: ByteArray, rate: Int = 16_000): ByteArray {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + pcm.size); put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1); putInt(rate); putInt(rate * 2); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(pcm.size)
        }
        return header.array() + pcm
    }

    private fun png(text: String): ByteArray {
        val image = BufferedImage(480, 240, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.color = Color.WHITE
        g.fillRect(0, 0, image.width, image.height)
        g.color = Color.BLACK
        g.font = Font(Font.SANS_SERIF, Font.BOLD, 120)
        g.drawString(text, 90, 170)
        g.dispose()
        return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    }

    /** A one-page PDF with [line] in Helvetica. */
    private fun pdf(line: String): ByteArray {
        val content = "BT /F1 28 Tf 72 700 Td ($line) Tj ET"
        val objects = listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>",
            "<< /Length ${content.length} >>\nstream\n$content\nendstream",
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
        )
        val out = StringBuilder("%PDF-1.4\n")
        val offsets = objects.mapIndexed { i, body ->
            val at = out.length
            out.append("${i + 1} 0 obj\n$body\nendobj\n")
            at
        }
        val xref = out.length
        out.append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
        offsets.forEach { out.append("%010d 00000 n \n".format(it)) }
        out.append("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        return out.toString().toByteArray(Charsets.ISO_8859_1)
    }
}
