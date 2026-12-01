package dev.kira.testing.fixtures

import dev.kira.core.model.ChatId
import dev.kira.core.model.ProviderAccountId
import dev.kira.core.model.RouteId
import dev.kira.core.model.SpaceId
import dev.kira.core.net.AllowedDestination
import dev.kira.core.net.DestinationPolicy
import dev.kira.core.net.EgressBroker
import dev.kira.core.net.EgressPurpose
import dev.kira.core.net.InMemoryEgressLog
import dev.kira.core.net.Origin
import dev.kira.core.secrets.SecretRef
import dev.kira.domain.providers.AuthKind
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.ProviderAccount
import dev.kira.domain.providers.ProviderRoute
import dev.kira.domain.voice.GeminiLiveTransport
import dev.kira.domain.voice.PcmFrame
import dev.kira.domain.voice.VoiceEvent
import dev.kira.domain.voice.VoiceSessionConfig
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.net.URI
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlin.test.Test
import kotlin.test.fail

/**
 * Opt-in live probe of Kira's Gemini Live transport against the real Gemini API (AT-LIVE-01 protocol half for
 * Gemini, T-R1-VOICE-04). Hosted runners have no microphone, so the speech is synthesized (with OpenAI speech, as
 * test setup only) and streamed as 24 kHz PCM in real-time 100 ms frames, followed by silence as the app's
 * microphone would send. The model must take the setup, transcribe the user, and answer with audio and a
 * transcript. Time from the end of speech to the first audio is an indicative runner-network number, never the
 * device latency target.
 *
 * Runs only when `KIRA_LIVE_GEMINI_KEY`, `KIRA_LIVE_OPENAI_KEY` and `KIRA_LIVE_VOICE=1` are set, which only the
 * `gemini-voice` suite of `live-openai.yml` does. Spend: a few seconds of audio.
 */
class GeminiLiveSmokeTest {
    @Test fun liveGeminiVoice() {
        val key = System.getenv("KIRA_LIVE_GEMINI_KEY")?.trim().orEmpty()
        val speechKey = System.getenv("KIRA_LIVE_OPENAI_KEY")?.trim().orEmpty()
        if (key.isEmpty() || speechKey.isEmpty() || System.getenv("KIRA_LIVE_VOICE") != "1") return
        val model = System.getenv("KIRA_LIVE_REALTIME_MODEL")?.trim().takeUnless { it.isNullOrEmpty() } ?: DEFAULT_MODEL
        val phrase = "Kira, please remind me to water the plants at six this evening."
        val report = StringBuilder("## Gemini Live voice probe (`$model`)\n\n| Check | Result | Detail |\n| --- | --- | --- |\n")
        val failures = mutableListOf<String>()
        fun check(name: String, ok: Boolean, detail: String) {
            report.append("| $name | ${if (ok) "PASS" else "FAIL"} | ${detail.replace("|", "\\|").replace("\n", " ").take(220)} |\n")
            if (!ok) failures += name
        }

        val pcm = speech(speechKey, phrase)
        report.append("| test input | INFO | ${pcm.size} bytes of 24 kHz PCM (${pcm.size / 48} ms) |\n")

        runBlocking {
            withTimeout(180_000) {
                val origin = Origin.parse(BASE_URL) ?: fail("bad base URL")
                val broker = EgressBroker(
                    DestinationPolicy(listOf(AllowedDestination(origin, setOf(EgressPurpose.PROVIDER, EgressPurpose.VOICE), label = "Gemini"))),
                    InMemoryEgressLog(),
                )
                try {
                    val account = ProviderAccount(
                        id = ProviderAccountId("live-gemini-voice"),
                        label = "Gemini (voice probe)",
                        dialect = Dialect.GEMINI,
                        authKind = AuthKind.API_KEY,
                        baseUrl = BASE_URL,
                        allowCleartext = false,
                        secretRef = SecretRef.provider("live"),
                        extraHeaders = emptyMap(),
                        enabled = true,
                        validatedAt = null,
                        createdAt = 1L,
                        updatedAt = 1L,
                    )
                    val route = ProviderRoute(
                        id = RouteId("live-gemini-voice"),
                        accountId = account.id,
                        modelId = model,
                        displayName = model,
                        role = ModelRole.VOICE_LIVE,
                        priority = 0,
                        enabled = true,
                        createdAt = 1L,
                        updatedAt = 1L,
                    )
                    // As in the app, Gemini Live authenticates with the account's key in the x-goog-api-key header.
                    val config = VoiceSessionConfig(
                        spaceId = SpaceId("probe"),
                        chatId = ChatId("probe"),
                        route = route,
                        account = account,
                        ephemeralSecret = key,
                        instructions = "You are a test probe. Answer in one short English sentence.",
                    )
                    val transport = GeminiLiveTransport(broker, maxReconnectAttempts = 0)
                    val seen = mutableListOf<VoiceEvent>()
                    var speechEndedAt = 0L
                    var firstAudioAt = 0L
                    var lastAudioAt = 0L
                    var assistantText = ""
                    var userText = ""
                    var audioBytes = 0
                    val collector = async {
                        withTimeoutOrNull(90_000) {
                            transport.connect(config).takeWhile { event ->
                                seen += event
                                when (event) {
                                    is VoiceEvent.AssistantAudioChunk -> {
                                        if (firstAudioAt == 0L) firstAudioAt = System.nanoTime()
                                        lastAudioAt = System.nanoTime()
                                        audioBytes += event.frame.pcm16Le.size
                                    }
                                    is VoiceEvent.AssistantTextDelta -> assistantText += event.text
                                    is VoiceEvent.UserTranscriptDelta -> userText += event.text
                                    else -> Unit
                                }
                                event !is VoiceEvent.Failed && event !is VoiceEvent.Ended
                            }.collect {}
                        }
                    }
                    withTimeoutOrNull(20_000) { while (seen.none { it is VoiceEvent.Connected || it is VoiceEvent.Failed }) delay(50) }
                    val frameBytes = 24_000 * 2 / 10
                    if (seen.any { it is VoiceEvent.Connected }) {
                        pcm.toList().chunked(frameBytes).forEach {
                            transport.sendAudio(PcmFrame(24_000, 1, it.toByteArray()))
                            delay(100)
                        }
                        speechEndedAt = System.nanoTime()
                        // Keep the microphone open with silence until the answer has finished (no audio for 2 s).
                        var silentFrames = 0
                        while (!collector.isCompleted && silentFrames < 300) {
                            val answered = firstAudioAt > 0L && System.nanoTime() - lastAudioAt > 2_000_000_000L
                            if (answered && seen.any { it is VoiceEvent.ProviderUsage }) break
                            transport.sendAudio(PcmFrame(24_000, 1, ByteArray(frameBytes)))
                            delay(100)
                            silentFrames++
                        }
                        report.append("| silence sent after the speech | INFO | ${silentFrames * 100} ms |\n")
                    }
                    transport.close()
                    collector.await()

                    val failed = seen.filterIsInstance<VoiceEvent.Failed>().firstOrNull()
                    check("setup completes and the session connects", seen.any { it is VoiceEvent.Connected }, failed?.error?.toString() ?: "connected after setupComplete")
                    check(
                        "the user's speech is transcribed",
                        listOf("water", "plants").all { it in userText.lowercase() },
                        "\"${userText.take(120)}\"",
                    )
                    check("assistant answers with audio", audioBytes > 0, "$audioBytes bytes of 24 kHz PCM (${audioBytes / 48} ms)")
                    check("assistant transcript arrives", assistantText.isNotBlank(), "\"${assistantText.take(120)}\"")
                    check(
                        "usage is reported",
                        seen.filterIsInstance<VoiceEvent.ProviderUsage>().any { it.usage.inputTokens > 0 },
                        "${seen.count { it is VoiceEvent.ProviderUsage }} usage events, last ${seen.filterIsInstance<VoiceEvent.ProviderUsage>().lastOrNull()?.usage}",
                    )
                    check("no transport failure", failed == null, failed?.error?.toString() ?: "none")
                    if (firstAudioAt > 0L && speechEndedAt > 0L) {
                        val ms = (firstAudioAt - speechEndedAt) / 1_000_000
                        report.append(
                            "| end of speech to first audio | INFO | $ms ms on a GitHub runner, including the server's end-of-turn wait. " +
                                "Indicative only; the device target is a hardware row. |\n",
                        )
                    }
                } finally {
                    broker.close()
                }
            }
        }

        report.append(if (failures.isEmpty()) "\n**Result: all checks passed.**\n" else "\n**Result: FAILED** (${failures.joinToString()})\n")
        System.getenv("KIRA_LIVE_REPORT")?.takeIf { it.isNotBlank() }?.let { File(it).apply { parentFile?.mkdirs() }.writeText(report.toString()) }
        println(report)
        if (failures.isNotEmpty()) fail(failures.joinToString("; "))
    }

    /** Test setup only: synthesize the spoken input as raw 24 kHz PCM16 with OpenAI speech. */
    private fun speech(key: String, text: String): ByteArray {
        val body = buildJsonObject {
            put("model", "gpt-4o-mini-tts")
            put("voice", "alloy")
            put("input", text)
            put("response_format", "pcm")
        }.toString()
        val http = java.net.http.HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).build()
        val response = http.send(
            HttpRequest.newBuilder(URI.create("https://api.openai.com/v1/audio/speech"))
                .timeout(Duration.ofSeconds(60))
                .header("Authorization", "Bearer $key")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build(),
            HttpResponse.BodyHandlers.ofByteArray(),
        )
        if (response.statusCode() !in 200..299) fail("speech synthesis for the test input failed: HTTP ${response.statusCode()}")
        return response.body()
    }

    private companion object {
        const val BASE_URL = "https://generativelanguage.googleapis.com"

        /** Google's default Live API model (models page, 2026-12-01). */
        const val DEFAULT_MODEL = "gemini-3.8-live"
    }
}
