package dev.kira.domain.voice

import dev.kira.core.net.DestinationPolicy
import dev.kira.core.net.EgressBroker
import dev.kira.core.net.EgressLogSink
import io.ktor.websocket.Frame
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Gemini Live server messages as the Live API reference describes them (checked 2026-12-01): `setupComplete` before
 * any client audio, input and output transcription in pieces, audio as inline PCM, `interrupted` for barge-in.
 */
@OptIn(ExperimentalEncodingApi::class)
class GeminiLiveTransportTest {
    private val transport = GeminiLiveTransport(EgressBroker(DestinationPolicy(), EgressLogSink { }))

    @Test fun onlySetupCompleteOpensTheSession() {
        assertTrue(transport.isSetupComplete("""{"setupComplete":{}}"""))
        assertFalse(transport.isSetupComplete("""{"serverContent":{"turnComplete":true}}"""))
        assertFalse(transport.isSetupComplete("not json"))
    }

    @Test fun messagesInBinaryFramesAreRead() {
        // Live run 46622048058 read no text frame in 90 s: Gemini Live sends its JSON in binary frames.
        val setup = """{"setupComplete":{}}"""
        assertEquals(setup, transport.serverText(Frame.Binary(true, setup.encodeToByteArray())))
        assertEquals(setup, transport.serverText(Frame.Text(setup)))
        assertEquals(null, transport.serverText(Frame.Ping(ByteArray(0))))
    }

    @Test fun theUsersPiecesBecomeOneFinalCaptionWhenTheModelAnswers() {
        assertEquals(emptyList(), transport.parseServerMessage("""{"serverContent":{"inputTranscription":{"text":"Remind me to"}}}"""))
        assertEquals(emptyList(), transport.parseServerMessage("""{"serverContent":{"inputTranscription":{"text":" water the plants."}}}"""))
        val pcm = byteArrayOf(1, 2, 3, 4)
        val answer = transport.parseServerMessage(
            """{"serverContent":{"modelTurn":{"parts":[{"text":"thinking about it","thought":true},""" +
                """{"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"${Base64.encode(pcm)}"}}]}}}""",
        )
        assertEquals(VoiceEvent.UserTranscriptDelta("Remind me to water the plants.", isFinal = true), answer.first())
        val audio = assertIs<VoiceEvent.AssistantAudioChunk>(answer[1])
        assertEquals(24_000, audio.frame.sampleRateHz)
        assertTrue(audio.frame.pcm16Le.contentEquals(pcm))
        // A text part with AUDIO output is the model's thinking, not something it said.
        assertEquals(2, answer.size)

        assertEquals(
            listOf(VoiceEvent.AssistantTextDelta("Sure, at six.")),
            transport.parseServerMessage("""{"serverContent":{"outputTranscription":{"text":"Sure, at six."}}}"""),
        )
    }

    @Test fun anInterruptionEndsTheUsersCaptionAndStopsPlayback() {
        transport.parseServerMessage("""{"serverContent":{"inputTranscription":{"text":"Wait, stop"}}}""")
        assertEquals(
            listOf(VoiceEvent.UserTranscriptDelta("Wait, stop", isFinal = true), VoiceEvent.UserSpeechStarted),
            transport.parseServerMessage("""{"serverContent":{"interrupted":true}}"""),
        )
    }

    @Test fun usageAndToolCallsAreReported() {
        val usage = assertIs<VoiceEvent.ProviderUsage>(
            transport.parseServerMessage(
                """{"usageMetadata":{"promptTokenCount":120,"responseTokenCount":40,"thoughtsTokenCount":10},"serverContent":{"turnComplete":true}}""",
            ).single(),
        )
        assertEquals(120L, usage.usage.inputTokens)
        assertEquals(50L, usage.usage.outputTokens)
        val call = assertIs<VoiceEvent.ToolCallRequested>(
            transport.parseServerMessage("""{"toolCall":{"functionCalls":[{"id":"c1","name":"memory_search","args":{"q":"plants"}}]}}""").single(),
        )
        assertEquals("memory_search", call.name)
    }
}
