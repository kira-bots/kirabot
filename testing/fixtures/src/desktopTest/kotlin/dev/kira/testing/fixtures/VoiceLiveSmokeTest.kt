package dev.kira.testing.fixtures

import dev.kira.core.model.ChatId
import dev.kira.core.model.Outcome
import dev.kira.core.model.ProviderAccountId
import dev.kira.core.model.RouteId
import dev.kira.core.model.SpaceId
import dev.kira.security.net.AllowedDestination
import dev.kira.security.net.DestinationPolicy
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.InMemoryEgressLog
import dev.kira.security.net.Origin
import dev.kira.security.secrets.SecretRef
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.providers.AuthKind
import dev.kira.domain.providers.CredentialResolver
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.ProviderAccount
import dev.kira.domain.providers.ProviderRoute
import dev.kira.domain.voice.OpenAiRealtimeTransport
import dev.kira.domain.voice.PcmFrame
import dev.kira.domain.voice.VoiceEvent
import dev.kira.domain.voice.VoiceSessionConfig
import dev.kira.domain.providers.OpenAiRealtimeSecrets
import dev.kira.domain.providers.OpenAiTranscription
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
 * Opt-in live probe of Kira's voice provider paths against the real OpenAI API (AT-VMSG-01/02 provider half,
 * AT-LIVE-01 protocol half). Hosted runners have no microphone, so the test speaks with synthesized audio:
 *
 * 1. `OpenAiTranscription`: a spoken WAV clip is transcribed through Kira's egress broker.
 * 2. `OpenAiRealtimeSecrets`: Kira mints a short-lived client secret; the long-lived key never reaches the socket.
 * 3. `OpenAiRealtimeTransport`: the same speech as 24 kHz PCM goes over Kira's WebSocket transport, and the model
 *    must answer with audio and a transcript. Time from the end of speech to the first audio is reported as an
 *    indicative runner-network number, never as the device latency target (that stays a hardware row).
 *
 * Runs only when `KIRA_LIVE_OPENAI_KEY` and `KIRA_LIVE_VOICE=1` are set, which only the `openai-voice` suite of `live-openai.yml` does. The
 * speech synthesis used to make the test input is test setup, not a Kira code path. Spend: a few seconds of audio.
 */
class VoiceLiveSmokeTest {
    @Test fun liveVoiceProviderPaths() {
        val key = System.getenv("KIRA_LIVE_OPENAI_KEY")?.trim().orEmpty()
        if (key.isEmpty() || System.getenv("KIRA_LIVE_VOICE") != "1") return
        val transcribeModel = env("KIRA_LIVE_TRANSCRIBE_MODEL", "gpt-4o-mini-transcribe")
        val realtimeModel = env("KIRA_LIVE_REALTIME_MODEL", "gpt-realtime-mini")
        val phrase = "Kira, please remind me to water the plants at six this evening."
        val report = StringBuilder("## OpenAI voice live probe\n\n| Check | Result | Detail |\n| --- | --- | --- |\n")
        val failures = mutableListOf<String>()
        fun check(name: String, ok: Boolean, detail: String) {
            report.append("| $name | ${if (ok) "PASS" else "FAIL"} | ${detail.replace("|", "\\|").replace("\n", " ").take(220)} |\n")
            if (!ok) failures += name
        }

        // Test input: the phrase as speech (WAV for transcription, raw 24 kHz PCM16 for Realtime).
        val wav = speech(key, phrase, "wav")
        val pcm = speech(key, phrase, "pcm")
        report.append("| test input | INFO | ${wav.size} bytes WAV, ${pcm.size} bytes PCM (${pcm.size / 48} ms) |\n")

        runBlocking {
            withTimeout(180_000) {
                val secrets = InMemorySecretStore().apply { put(SecretRef.provider("live"), key.encodeToByteArray()) }
                val origin = Origin.parse(BASE_URL) ?: fail("bad base URL")
                val broker = EgressBroker(
                    DestinationPolicy(listOf(AllowedDestination(origin, setOf(EgressPurpose.PROVIDER, EgressPurpose.VOICE), label = "OpenAI"))),
                    InMemoryEgressLog(),
                )
                try {
                    val credentials = CredentialResolver(secrets)
                    val account = ProviderAccount(
                        id = ProviderAccountId("live-openai-voice"),
                        label = "OpenAI (voice probe)",
                        dialect = Dialect.OPENAI_RESPONSES,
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

                    // 1. Voice message transcription.
                    val transcript = OpenAiTranscription(broker, credentials)
                        .transcribe(account, transcribeModel, wav, "probe.wav", "audio/wav", language = "en")
                    val text = (transcript as? Outcome.Success)?.value.orEmpty()
                    check(
                        "transcription ($transcribeModel) returns the spoken words",
                        // Transcribers may write numbers as digits ("6"), so the time counts either way.
                        listOf("water", "plants").all { it in text.lowercase() } && ("six" in text.lowercase() || "6" in text),
                        if (transcript is Outcome.Failure) transcript.error.toString() else "\"$text\"",
                    )

                    // 2. Ephemeral Realtime secret.
                    val minted = OpenAiRealtimeSecrets(broker, credentials).mint(account, realtimeModel)
                    val secret = (minted as? Outcome.Success)?.value
                    check(
                        "Realtime client secret is minted and is not the API key",
                        secret != null && secret.value.isNotBlank() && secret.value != key && !secret.value.startsWith("sk-"),
                        if (minted is Outcome.Failure) minted.error.toString() else "expires at ${secret?.expiresAtEpochSeconds} (value not logged)",
                    )
                    if (secret == null) return@withTimeout

                    // 3. Speech to speech over Kira's Realtime transport.
                    val transport = OpenAiRealtimeTransport(broker, maxReconnectAttempts = 0)
                    val route = ProviderRoute(
                        id = RouteId("live-voice"),
                        accountId = account.id,
                        modelId = realtimeModel,
                        displayName = realtimeModel,
                        role = ModelRole.FAST,
                        priority = 0,
                        enabled = true,
                        createdAt = 1L,
                        updatedAt = 1L,
                    )
                    val config = VoiceSessionConfig(
                        spaceId = SpaceId("probe"),
                        chatId = ChatId("probe"),
                        route = route,
                        account = account,
                        ephemeralSecret = secret.value,
                        instructions = "You are a test probe. Answer in one short English sentence.",
                    )
                    val seen = mutableListOf<VoiceEvent>()
                    var speechEndedAt = 0L
                    var firstAudioAt = 0L
                    var assistantText = ""
                    var audioBytes = 0
                    val collector = async {
                        withTimeoutOrNull(90_000) {
                            transport.connect(config).takeWhile { event ->
                                seen += event
                                when (event) {
                                    is VoiceEvent.AssistantAudioChunk -> {
                                        if (firstAudioAt == 0L) firstAudioAt = System.nanoTime()
                                        audioBytes += event.frame.pcm16Le.size
                                    }
                                    is VoiceEvent.AssistantTextDelta -> assistantText += event.text
                                    else -> Unit
                                }
                                event !is VoiceEvent.ProviderUsage && event !is VoiceEvent.Failed && event !is VoiceEvent.Ended
                            }.collect {}
                        }
                    }
                    // Wait for the socket, then stream the speech in real-time 100 ms frames and trailing silence.
                    withTimeoutOrNull(20_000) { while (seen.none { it is VoiceEvent.Connected }) delay(50) }
                    val frameBytes = 24_000 * 2 / 10
                    pcm.toList().chunked(frameBytes).forEach {
                        transport.sendAudio(PcmFrame(24_000, 1, it.toByteArray()))
                        delay(100)
                    }
                    speechEndedAt = System.nanoTime()
                    // Keep the microphone open with silence, as the app does. Server VAD measures time in received
                    // audio, so it cannot end the turn if the client stops sending (up to 15 s of silence).
                    var silentFrames = 0
                    while (firstAudioAt == 0L && !collector.isCompleted && silentFrames < 150) {
                        transport.sendAudio(PcmFrame(24_000, 1, ByteArray(frameBytes)))
                        delay(100)
                        silentFrames++
                    }
                    report.append("| trailing silence sent | INFO | ${silentFrames * 100} ms before the reply began |\n")
                    collector.await()
                    transport.close()

                    val failed = seen.filterIsInstance<VoiceEvent.Failed>().firstOrNull()
                    check("Realtime session connects", seen.any { it is VoiceEvent.Connected }, failed?.error?.toString() ?: "connected")
                    check("server VAD detects the speech", seen.any { it is VoiceEvent.UserSpeechStarted }, "speech_started events=${seen.count { it is VoiceEvent.UserSpeechStarted }}")
                    check("assistant answers with audio", audioBytes > 0, "$audioBytes bytes of 24 kHz PCM (${audioBytes / 48} ms)")
                    check("assistant transcript arrives", assistantText.isNotBlank(), "\"${assistantText.take(120)}\"")
                    check(
                        "usage is reported at response end",
                        seen.filterIsInstance<VoiceEvent.ProviderUsage>().any { it.usage.inputTokens > 0 },
                        seen.filterIsInstance<VoiceEvent.ProviderUsage>().lastOrNull()?.usage.toString(),
                    )
                    check("no transport failure", failed == null, failed?.error?.toString() ?: "none")
                    if (firstAudioAt > 0L && speechEndedAt > 0L) {
                        val ms = (firstAudioAt - speechEndedAt) / 1_000_000
                        report.append(
                            "| end of speech to first audio | INFO | $ms ms on a GitHub runner, including semantic VAD's end-of-turn wait. " +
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

    private fun env(name: String, default: String) = System.getenv(name)?.trim().takeUnless { it.isNullOrEmpty() } ?: default

    /** Test setup only: synthesize the spoken input with OpenAI speech. */
    private fun speech(key: String, text: String, format: String): ByteArray {
        val body = buildJsonObject {
            put("model", "gpt-4o-mini-tts")
            put("voice", "alloy")
            put("input", text)
            put("response_format", format)
        }.toString()
        val http = java.net.http.HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).build()
        val response = http.send(
            HttpRequest.newBuilder(URI.create("$BASE_URL/audio/speech"))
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
        const val BASE_URL = "https://api.openai.com/v1"
    }
}
