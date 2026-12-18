package dev.kira.domain.voice

import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.ProviderAccount
import dev.kira.domain.providers.ProviderRoute

/** 16-bit little-endian mono WAV, the format every transcription path accepts (T-R1-VOICE-03). */
object WavCodec {
    const val MIME_TYPE: String = "audio/wav"
    private const val HEADER_BYTES = 44

    fun encode(pcm16Le: ByteArray, sampleRateHz: Int, channels: Int = 1): ByteArray {
        val byteRate = sampleRateHz * channels * 2
        val out = ByteArray(HEADER_BYTES + pcm16Le.size)
        fun ascii(at: Int, s: String) = s.forEachIndexed { i, c -> out[at + i] = c.code.toByte() }
        fun int32(at: Int, v: Int) { for (i in 0 until 4) out[at + i] = (v ushr (8 * i)).toByte() }
        fun int16(at: Int, v: Int) { for (i in 0 until 2) out[at + i] = (v ushr (8 * i)).toByte() }
        ascii(0, "RIFF")
        int32(4, 36 + pcm16Le.size)
        ascii(8, "WAVE")
        ascii(12, "fmt ")
        int32(16, 16)
        int16(20, 1)
        int16(22, channels)
        int32(24, sampleRateHz)
        int32(28, byteRate)
        int16(32, channels * 2)
        int16(34, 16)
        ascii(36, "data")
        int32(40, pcm16Le.size)
        pcm16Le.copyInto(out, HEADER_BYTES)
        return out
    }

    /** The PCM samples of a WAV that [encode] wrote, or null for any other layout. */
    fun decode(wav: ByteArray): PcmFrame? {
        if (wav.size < HEADER_BYTES || wav.decodeToString(0, 4) != "RIFF" || wav.decodeToString(8, 12) != "WAVE") return null
        fun int32(at: Int) = (0 until 4).fold(0) { acc, i -> acc or ((wav[at + i].toInt() and 0xFF) shl (8 * i)) }
        fun int16(at: Int) = (wav[at].toInt() and 0xFF) or ((wav[at + 1].toInt() and 0xFF) shl 8)
        if (int16(20) != 1 || int16(34) != 16 || wav.decodeToString(36, 40) != "data") return null
        val size = int32(40).coerceAtMost(wav.size - HEADER_BYTES)
        return PcmFrame(sampleRateHz = int32(24), channels = int16(22), pcm16Le = wav.copyOfRange(HEADER_BYTES, HEADER_BYTES + size))
    }

    fun durationMillis(pcmBytes: Int, sampleRateHz: Int, channels: Int = 1): Long =
        pcmBytes.toLong() * 1000L / (sampleRateHz.toLong() * channels * 2)
}

/** Which account and model turn a voice message into text. */
data class TranscriptionChoice(val account: ProviderAccount, val modelId: String)

/**
 * Picks the transcription route from the user's own providers (T-R1-VOICE-03, #61), in this order:
 * 1. a route the user set up for transcription (role `transcription`) on an OpenAI-style or Gemini account;
 * 2. an OpenAI account, with [OPENAI_DEFAULT_MODEL];
 * 3. a Gemini account, with that account's main chat model, since Gemini models read audio.
 * Anthropic has no transcription API, and an OpenAI-compatible server is used only when the user named its model,
 * because Kira can't know whether it serves `/audio/transcriptions`.
 */
object TranscriptionRouting {
    const val OPENAI_DEFAULT_MODEL: String = "gpt-4o-mini-transcribe"

    /** Detail of the failure when no provider can transcribe; the chat offers model setup. */
    const val NO_TRANSCRIPTION_ROUTE: String = "no_transcription_route"

    private val TRANSCRIBING_DIALECTS = setOf(Dialect.OPENAI_RESPONSES, Dialect.OPENAI_CHAT_COMPAT, Dialect.GEMINI)

    fun choose(accounts: List<ProviderAccount>, routes: List<ProviderRoute>): TranscriptionChoice? {
        val enabled = accounts.filter { it.enabled }.associateBy { it.id }
        routes.filter { it.enabled && it.role == ModelRole.TRANSCRIPTION }
            .sortedBy { it.priority }
            .firstNotNullOfOrNull { route -> enabled[route.accountId]?.takeIf { it.dialect in TRANSCRIBING_DIALECTS }?.let { TranscriptionChoice(it, route.modelId) } }
            ?.let { return it }
        enabled.values.firstOrNull { it.dialect == Dialect.OPENAI_RESPONSES }?.let { return TranscriptionChoice(it, OPENAI_DEFAULT_MODEL) }
        enabled.values.filter { it.dialect == Dialect.GEMINI }.firstNotNullOfOrNull { account ->
            // Prefer FAST (e.g. Flash-Lite / Flash) over heavy MAIN reasoning models so voice-to-text is
            // 5-10x faster and far cheaper while falling back cleanly to MAIN if no FAST route exists.
            routes.filter { it.enabled && it.accountId == account.id && it.role != ModelRole.EMBEDDINGS && it.role != ModelRole.VOICE_LIVE }
                .minByOrNull {
                    when (it.role) {
                        ModelRole.FAST -> Int.MIN_VALUE
                        ModelRole.MAIN -> Int.MIN_VALUE + 1
                        else -> it.priority
                    }
                }
                ?.let { TranscriptionChoice(account, it.modelId) }
        }?.let { return it }
        return null
    }
}

/** One provider's transcription call: account, model, audio, MIME type, language hint and vocabulary. */
fun interface TranscriptionEngine {
    suspend fun transcribe(
        account: ProviderAccount,
        modelId: String,
        audio: ByteArray,
        mimeType: String,
        languageHint: String?,
        vocabulary: String?,
    ): Outcome<String>
}

/**
 * The production [TranscriptionPort]: chooses the route with [TranscriptionRouting] on every call, so a provider the
 * user adds or removes takes effect at once, and sends the audio through that provider's engine (egress-brokered).
 */
class RouteTranscriber(
    private val accounts: () -> List<ProviderAccount>,
    private val routes: () -> List<ProviderRoute>,
    private val openAi: TranscriptionEngine,
    private val gemini: TranscriptionEngine,
) : TranscriptionPort {
    override val sourceId: String get() = current()?.account?.dialect?.let(::sourceOf) ?: "none"

    fun current(): TranscriptionChoice? = TranscriptionRouting.choose(accounts(), routes())

    override suspend fun transcribe(request: TranscriptionRequest): Outcome<TranscriptionResult> {
        val choice = current() ?: return Outcome.Failure(KiraError.Policy(TranscriptionRouting.NO_TRANSCRIPTION_ROUTE))
        val engine = if (choice.account.dialect == Dialect.GEMINI) gemini else openAi
        val vocabulary = request.vocabularyHints.takeIf { it.isNotEmpty() }?.joinToString(", ")
        return when (val text = engine.transcribe(choice.account, choice.modelId, request.audioBytes, request.mimeType, request.languageHint, vocabulary)) {
            is Outcome.Failure -> text
            is Outcome.Success -> {
                val transcript = text.value.trim()
                if (transcript.isEmpty()) {
                    Outcome.Failure(KiraError.InvalidRequest(NO_SPEECH))
                } else {
                    Outcome.Success(TranscriptionResult(transcript, request.languageHint, sourceOf(choice.account.dialect)))
                }
            }
        }
    }

    companion object {
        /** The provider heard nothing it could write down. */
        const val NO_SPEECH: String = "no_speech_detected"

        private fun sourceOf(dialect: Dialect): String = if (dialect == Dialect.GEMINI) "gemini" else "openai"
    }
}
