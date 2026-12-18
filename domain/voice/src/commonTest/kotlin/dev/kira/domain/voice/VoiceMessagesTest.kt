package dev.kira.domain.voice

import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.model.ProviderAccountId
import dev.kira.core.model.RouteId
import dev.kira.domain.providers.AuthKind
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.ProviderAccount
import dev.kira.domain.providers.ProviderRoute
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Voice message building blocks (T-R1-VOICE-03, #61): WAV framing, transcription route choice, the transcriber. */
class VoiceMessagesTest {
    private fun account(id: String, dialect: Dialect, enabled: Boolean = true) = ProviderAccount(
        id = ProviderAccountId(id), label = id, dialect = dialect, authKind = AuthKind.API_KEY,
        baseUrl = "https://example.invalid", allowCleartext = false, secretRef = null, extraHeaders = emptyMap(),
        enabled = enabled, validatedAt = null, createdAt = 0L, updatedAt = 0L,
    )

    private fun route(id: String, account: String, model: String, role: ModelRole?, priority: Int = 0, enabled: Boolean = true) = ProviderRoute(
        id = RouteId(id), accountId = ProviderAccountId(account), modelId = model, displayName = model, role = role,
        priority = priority, enabled = enabled, createdAt = 0L, updatedAt = 0L,
    )

    @Test fun wavRoundTripsThePcmAndReportsItsLength() {
        val pcm = ByteArray(32_000) { (it % 251).toByte() }
        val wav = WavCodec.encode(pcm, 16_000)
        assertEquals(44 + pcm.size, wav.size)
        assertEquals("RIFF", wav.decodeToString(0, 4))
        val decoded = assertNotNull(WavCodec.decode(wav))
        assertEquals(16_000, decoded.sampleRateHz)
        assertEquals(1, decoded.channels)
        assertContentEquals(pcm, decoded.pcm16Le)
        assertEquals(1_000L, WavCodec.durationMillis(pcm.size, 16_000))
        assertNull(WavCodec.decode("not a wav file at all, just some text bytes here".encodeToByteArray()))
    }

    @Test fun aRouteSetUpForTranscriptionWinsOverDefaults() {
        val accounts = listOf(account("oa", Dialect.OPENAI_RESPONSES), account("local", Dialect.OPENAI_CHAT_COMPAT))
        val routes = listOf(
            route("r1", "oa", "gpt-4.1", ModelRole.MAIN),
            route("r2", "local", "whisper-local", ModelRole.TRANSCRIPTION),
        )
        val choice = assertNotNull(TranscriptionRouting.choose(accounts, routes))
        assertEquals("local", choice.account.id.value)
        assertEquals("whisper-local", choice.modelId)
    }

    @Test fun openAiAndGeminiAccountsTranscribeWithoutExtraSetup() {
        val openAi = TranscriptionRouting.choose(listOf(account("oa", Dialect.OPENAI_RESPONSES)), emptyList())
        assertEquals(TranscriptionRouting.OPENAI_DEFAULT_MODEL, openAi?.modelId)

        val gemini = TranscriptionRouting.choose(
            listOf(account("g", Dialect.GEMINI)),
            listOf(route("live", "g", "gemini-live", ModelRole.VOICE_LIVE), route("main", "g", "gemini-3.8-flash", ModelRole.MAIN)),
        )
        assertEquals("gemini-3.8-flash", gemini?.modelId)

        val geminiFastPreferred = TranscriptionRouting.choose(
            listOf(account("g", Dialect.GEMINI)),
            listOf(
                route("main", "g", "gemini-4-hydrogen", ModelRole.MAIN),
                route("fast", "g", "gemini-3.5-flash-lite", ModelRole.FAST),
            ),
        )
        assertEquals("gemini-3.5-flash-lite", geminiFastPreferred?.modelId)
    }

    @Test fun noProviderThatCanTranscribeMeansNoChoice() {
        // Anthropic has no transcription API; an OpenAI-compatible server is used only when the user names the model.
        val accounts = listOf(account("a", Dialect.ANTHROPIC_MESSAGES), account("local", Dialect.OPENAI_CHAT_COMPAT))
        val routes = listOf(route("r1", "a", "claude", ModelRole.MAIN), route("r2", "local", "llama", ModelRole.MAIN))
        assertNull(TranscriptionRouting.choose(accounts, routes))
        // Disabled accounts and routes don't count either.
        assertNull(TranscriptionRouting.choose(listOf(account("oa", Dialect.OPENAI_RESPONSES, enabled = false)), emptyList()))
        assertNull(
            TranscriptionRouting.choose(
                listOf(account("local", Dialect.OPENAI_CHAT_COMPAT)),
                listOf(route("t", "local", "whisper", ModelRole.TRANSCRIPTION, enabled = false)),
            ),
        )
    }

    @Test fun theTranscriberUsesTheChosenProviderAndReportsWhyItCannot() = runTest {
        val calls = mutableListOf<String>()
        var accounts = emptyList<ProviderAccount>()
        var routes = emptyList<ProviderRoute>()
        var reply = "  Remind me to call Sara  "
        val transcriber = RouteTranscriber(
            accounts = { accounts },
            routes = { routes },
            openAi = TranscriptionEngine { account, model, _, mime, _, _ -> calls += "openai:${account.id.value}:$model:$mime"; Outcome.Success(reply) },
            gemini = TranscriptionEngine { account, model, _, _, _, _ -> calls += "gemini:${account.id.value}:$model"; Outcome.Success(reply) },
        )
        val request = TranscriptionRequest(WavCodec.encode(ByteArray(3200), 16_000), WavCodec.MIME_TYPE)

        val none = assertIs<Outcome.Failure>(transcriber.transcribe(request))
        assertEquals(KiraError.Policy(TranscriptionRouting.NO_TRANSCRIPTION_ROUTE), none.error)

        accounts = listOf(account("g", Dialect.GEMINI))
        routes = listOf(route("m", "g", "gemini-3.8-flash", ModelRole.MAIN))
        val heard = assertIs<Outcome.Success<TranscriptionResult>>(transcriber.transcribe(request)).value
        assertEquals("Remind me to call Sara", heard.text)
        assertEquals("gemini", heard.source)

        accounts = listOf(account("oa", Dialect.OPENAI_RESPONSES))
        routes = emptyList()
        reply = "   "
        val silent = assertIs<Outcome.Failure>(transcriber.transcribe(request))
        assertEquals(KiraError.InvalidRequest(RouteTranscriber.NO_SPEECH), silent.error)
        assertEquals(listOf("gemini:g:gemini-3.8-flash", "openai:oa:${TranscriptionRouting.OPENAI_DEFAULT_MODEL}:audio/wav"), calls)
    }
}
