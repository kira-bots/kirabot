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
import kotlinx.coroutines.coroutineScope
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
 * transcript. Three sessions: an English turn, an Egyptian Arabic turn, and a barge-in where the user talks over a
 * long answer and asks something new. Times from the end of speech to the first audio are indicative runner-network
 * numbers, never the device latency target.
 *
 * Runs only when `KIRA_LIVE_GEMINI_KEY`, `KIRA_LIVE_OPENAI_KEY` and `KIRA_LIVE_VOICE=1` are set, which only the
 * `gemini-voice` suite of `live-openai.yml` does. Spend: a few seconds of audio.
 */
class GeminiLiveSmokeTest {
    /** What one live session saw: events with their arrival time (ns), and when each utterance finished sending. */
    private class Timeline(val events: List<Pair<Long, VoiceEvent>>, val utteranceEnds: List<Long>) {
        val connected get() = events.any { it.second is VoiceEvent.Connected }
        val failed get() = events.map { it.second }.filterIsInstance<VoiceEvent.Failed>().firstOrNull()
        fun userText(after: Long = 0L, before: Long = Long.MAX_VALUE) =
            events.filter { it.first in after until before }.map { it.second }.filterIsInstance<VoiceEvent.UserTranscriptDelta>().joinToString("") { it.text }
        fun assistantText(after: Long = 0L, before: Long = Long.MAX_VALUE) =
            events.filter { it.first in after until before }.map { it.second }.filterIsInstance<VoiceEvent.AssistantTextDelta>().joinToString("") { it.text }
        fun audio(after: Long = 0L, before: Long = Long.MAX_VALUE) =
            events.filter { it.first in after until before && it.second is VoiceEvent.AssistantAudioChunk }
        fun firstAudioAfter(at: Long) = audio(after = at).firstOrNull()?.first
    }

    /**
     * One live session as the app runs it: each utterance is streamed in real-time 100 ms frames of 24 kHz PCM, then
     * silence, as an open microphone sends. With [bargeInAfterMillis], the next utterance starts that long after the
     * previous answer's first audio, while the model is still speaking; otherwise it waits until the answer is done.
     */
    private suspend fun session(
        key: String,
        model: String,
        instructions: String,
        utterances: List<ByteArray>,
        bargeInAfterMillis: Long? = null,
    ): Timeline = coroutineScope {
        val origin = Origin.parse(BASE_URL) ?: fail("bad base URL")
        val broker = EgressBroker(
            DestinationPolicy(listOf(AllowedDestination(origin, setOf(EgressPurpose.PROVIDER, EgressPurpose.VOICE), label = "Gemini"))),
            InMemoryEgressLog(),
        )
        val events = java.util.Collections.synchronizedList(mutableListOf<Pair<Long, VoiceEvent>>())
        val ends = mutableListOf<Long>()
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
                instructions = instructions,
            )
            val transport = GeminiLiveTransport(broker, maxReconnectAttempts = 0)
            val collector = async {
                withTimeoutOrNull(150_000) {
                    transport.connect(config).takeWhile { event ->
                        events += System.nanoTime() to event
                        event !is VoiceEvent.Failed && event !is VoiceEvent.Ended
                    }.collect {}
                }
            }
            withTimeoutOrNull(20_000) { while (events.none { it.second is VoiceEvent.Connected || it.second is VoiceEvent.Failed }) delay(50) }
            val frameBytes = 24_000 * 2 / 10
            suspend fun silence() = transport.sendAudio(PcmFrame(24_000, 1, ByteArray(frameBytes)))
            if (events.any { it.second is VoiceEvent.Connected }) {
                for ((index, pcm) in utterances.withIndex()) {
                    pcm.toList().chunked(frameBytes).forEach {
                        transport.sendAudio(PcmFrame(24_000, 1, it.toByteArray()))
                        delay(100)
                    }
                    val sentAt = System.nanoTime()
                    ends += sentAt
                    val last = index == utterances.lastIndex
                    var frames = 0
                    while (!collector.isCompleted && frames < 300) {
                        val audio = events.filter { it.first > sentAt && it.second is VoiceEvent.AssistantAudioChunk }
                        val first = audio.firstOrNull()?.first
                        val quietFor = audio.lastOrNull()?.let { System.nanoTime() - it.first } ?: 0L
                        if (!last && bargeInAfterMillis != null && first != null && System.nanoTime() - first > bargeInAfterMillis * 1_000_000) break
                        if (first != null && quietFor > 2_000_000_000L && (!last || events.any { it.first > sentAt && it.second is VoiceEvent.ProviderUsage })) break
                        silence()
                        delay(100)
                        frames++
                    }
                }
            }
            transport.close()
            collector.await()
        } finally {
            broker.close()
        }
        Timeline(events.toList(), ends)
    }

    @Test fun liveGeminiVoice() {
        val key = System.getenv("KIRA_LIVE_GEMINI_KEY")?.trim().orEmpty()
        val speechKey = System.getenv("KIRA_LIVE_OPENAI_KEY")?.trim().orEmpty()
        if (key.isEmpty() || speechKey.isEmpty() || System.getenv("KIRA_LIVE_VOICE") != "1") return
        val model = System.getenv("KIRA_LIVE_REALTIME_MODEL")?.trim().takeUnless { it.isNullOrEmpty() } ?: DEFAULT_MODEL
        val report = StringBuilder("## Gemini Live voice probe (`$model`)\n\n| Scenario | Check | Result | Detail |\n| --- | --- | --- | --- |\n")
        val failures = mutableListOf<String>()
        fun check(scenario: String, name: String, ok: Boolean, detail: String) {
            report.append("| $scenario | $name | ${if (ok) "PASS" else "FAIL"} | ${detail.replace("|", "\\|").replace("\n", " ").take(220)} |\n")
            if (!ok) failures += "$scenario: $name"
        }
        fun info(scenario: String, name: String, detail: String) = report.append("| $scenario | $name | INFO | $detail |\n")
        fun ms(from: Long, to: Long?) = to?.let { (it - from) / 1_000_000 }

        val english = speech(speechKey, "Kira, please remind me to water the plants at six this evening.")
        val arabic = speech(speechKey, "يا كيرا، فكرني أسقي الزرع الساعة ستة بالليل.")
        val longAsk = speech(speechKey, "Tell me a long story about a lighthouse keeper and his cat, with at least ten sentences.")
        val interrupt = speech(speechKey, "Stop. Sorry to interrupt. What is two plus two?")

        runBlocking {
            withTimeout(480_000) {
                // 1. One English turn: connect, transcribe, answer with audio and a transcript, report usage.
                val en = session(key, model, "You are a test probe. Answer in one short English sentence.", listOf(english))
                check("English turn", "setup completes and the session connects", en.connected, en.failed?.error?.toString() ?: "connected after setupComplete")
                check("English turn", "the user's speech is transcribed", listOf("water", "plants").all { it in en.userText().lowercase() }, "\"${en.userText().take(120)}\"")
                check("English turn", "assistant answers with audio", en.audio().isNotEmpty(), "${en.audio().sumOf { (it.second as VoiceEvent.AssistantAudioChunk).frame.pcm16Le.size }} bytes of 24 kHz PCM")
                check("English turn", "assistant transcript (captions) arrives", en.assistantText().isNotBlank(), "\"${en.assistantText().take(120)}\"")
                check(
                    "English turn", "usage is reported",
                    en.events.map { it.second }.filterIsInstance<VoiceEvent.ProviderUsage>().any { it.usage.inputTokens > 0 },
                    "${en.events.count { it.second is VoiceEvent.ProviderUsage }} usage events",
                )
                check("English turn", "no transport failure", en.failed == null, en.failed?.error?.toString() ?: "none")
                en.utteranceEnds.firstOrNull()?.let { end ->
                    info("English turn", "end of speech to first audio", "${ms(end, en.firstAudioAfter(end))} ms on a GitHub runner, including the server's end-of-turn wait; indicative only")
                }

                // 2. Egyptian Arabic: transcribed in Arabic and answered in Arabic.
                val ar = session(key, model, "You are a test probe. Answer in one short sentence in the language the user speaks.", listOf(arabic))
                val arUser = ar.userText()
                val arAnswer = ar.assistantText()
                check("Arabic turn", "Egyptian Arabic speech is transcribed", listOf("الزرع", "اسقي", "أسقي", "ستة", "فكرني").any { it in arUser }, "\"${arUser.take(120)}\"")
                check("Arabic turn", "the answer is spoken and captioned in Arabic", ar.audio().isNotEmpty() && arAnswer.any { it in '\u0600'..'\u06FF' }, "\"${arAnswer.take(120)}\"")
                check("Arabic turn", "no transport failure", ar.failed == null, ar.failed?.error?.toString() ?: "none")
                ar.utteranceEnds.firstOrNull()?.let { end ->
                    info("Arabic turn", "end of speech to first audio", "${ms(end, ar.firstAudioAfter(end))} ms on a GitHub runner; indicative only")
                }

                // 3. Barge-in: the user talks over a long answer. The server detects it, the old answer stops, and the
                // new question is answered in the same session (turn detection on the open microphone).
                val bi = session(key, model, "You are a test probe. Answer in English.", listOf(longAsk, interrupt), bargeInAfterMillis = 2_500)
                val firstEnd = bi.utteranceEnds.getOrNull(0)
                val secondEnd = bi.utteranceEnds.getOrNull(1)
                check("Barge-in", "the long answer had started speaking", firstEnd != null && bi.firstAudioAfter(firstEnd) != null, "first audio ${firstEnd?.let { ms(it, bi.firstAudioAfter(it)) }} ms after the question")
                val bargeStart = secondEnd?.let { it - interrupt.size / 48 * 1_000_000L }
                val detected = bargeStart?.let { start -> bi.events.firstOrNull { it.first >= start && it.second is VoiceEvent.UserSpeechStarted }?.first }
                check("Barge-in", "the server reports the interruption", detected != null, "interrupted ${bargeStart?.let { ms(it, detected) }} ms after the user started talking over the answer")
                val secondUser = bi.userText(after = bargeStart ?: Long.MAX_VALUE)
                check("Barge-in", "the interrupting question is transcribed", listOf("two", "2").any { it in secondUser.lowercase() }, "\"${secondUser.take(120)}\"")
                val secondAnswer = bi.assistantText(after = secondEnd ?: Long.MAX_VALUE)
                check("Barge-in", "the new question is answered", listOf("four", "4").any { it in secondAnswer.lowercase() } && secondEnd != null && bi.firstAudioAfter(secondEnd) != null, "\"${secondAnswer.take(120)}\"")
                check("Barge-in", "no transport failure", bi.failed == null, bi.failed?.error?.toString() ?: "none")
                if (detected != null && secondEnd != null) {
                    info("Barge-in", "old answer audio after the interruption was reported", "${bi.audio(after = detected, before = secondEnd).size} chunks until the new question ended (the app stops playback locally on the interruption)")
                }
            }
        }

        report.append("\nNot covered live: reconnect after a dropped socket (fixture-tested in `GeminiLiveTransportTest`), echo cancellation and real microphones (hardware rows).\n")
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
