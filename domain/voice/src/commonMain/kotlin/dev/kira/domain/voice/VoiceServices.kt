package dev.kira.domain.voice

import dev.kira.core.common.KiraClock
import dev.kira.core.database.AttachmentStore
import dev.kira.core.database.KiraStore
import dev.kira.core.model.ChatId
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.model.RunId
import dev.kira.core.model.SpaceId
import dev.kira.domain.orchestrator.EffectClass
import dev.kira.domain.orchestrator.ToolContext
import dev.kira.domain.orchestrator.ToolOutcome
import dev.kira.domain.orchestrator.ToolRegistry
import dev.kira.domain.providers.ProviderAccount
import dev.kira.domain.providers.ProviderRoute
import dev.kira.domain.tools.effects.EffectProposer
import dev.kira.domain.tools.effects.Proposal
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Raw PCM16 little-endian audio frame (architecture §9.1). */
class PcmFrame(
    val sampleRateHz: Int,
    val channels: Int = 1,
    val pcm16Le: ByteArray,
    val timestampMs: Long = 0L,
) {
    val durationMillis: Long
        get() = if (sampleRateHz <= 0 || channels <= 0) 0L else (pcm16Le.size.toLong() * 1000L) / (sampleRateHz.toLong() * channels * 2L)
}

enum class AudioRoute { BUILT_IN_SPEAKER, EARPIECE, BLUETOOTH, WIRED_HEADSET, SYSTEM_DEFAULT }

/** Platform audio I/O contract implemented by `platform/audio` (T-R1-VOICE-02). */
interface AudioIOPort {
    val route: StateFlow<AudioRoute>
    val micActive: StateFlow<Boolean>
    fun startCapture(sampleRateHz: Int = 24_000): Flow<PcmFrame>
    suspend fun playPcm(frame: PcmFrame)
    /** Must silence playback within <= 50 ms on barge-in (AT-LIVE-02). */
    fun stopPlaybackNow()
    fun stopCapture()
}

data class TranscriptionRequest(
    val audioBytes: ByteArray,
    val mimeType: String,
    val languageHint: String? = null,
    val vocabularyHints: List<String> = emptyList(),
)

data class TranscriptionResult(
    val text: String,
    val detectedLanguage: String?,
    val source: String, // "on_device" | "openai" | "gemini"
)

interface TranscriptionPort {
    val sourceId: String
    suspend fun transcribe(request: TranscriptionRequest): Outcome<TranscriptionResult>
}

interface SpeechPort {
    suspend fun speak(text: String, languageTag: String = "en")
    fun stop()
}

/**
 * Voice message pipeline: persists encrypted audio FIRST, transcribes via on-device or provider route,
 * preserves audio on transcription failure for retry/route switch, and supports OS TTS read-aloud (T-R1-VOICE-03).
 */
class VoiceMessageService(
    private val store: KiraStore,
    private val attachments: AttachmentStore,
    private val speech: SpeechPort? = null,
) {
    data class RecordedVoiceDraft(
        val attachmentSha256: String,
        val mimeType: String,
        val durationMillis: Long,
        val transcript: String?,
        val detectedLanguage: String?,
        val transcriptionError: KiraError?,
    )

    suspend fun persistAndTranscribe(
        spaceId: SpaceId,
        audioBytes: ByteArray,
        mimeType: String,
        durationMillis: Long,
        transcriber: TranscriptionPort,
        languageHint: String? = null,
        vocabularyHints: List<String> = emptyList(),
    ): Outcome<RecordedVoiceDraft> {
        // Persist encrypted audio BEFORE network/transcription so crashes or failures never lose recording (AT-VMSG-02)
        val saved = when (val put = attachments.put(spaceId.value, mimeType, audioBytes, stripExif = false)) {
            is Outcome.Failure -> return put
            is Outcome.Success -> put.value
        }
        return when (val tx = transcriber.transcribe(TranscriptionRequest(audioBytes, mimeType, languageHint, vocabularyHints))) {
            is Outcome.Success -> Outcome.Success(
                RecordedVoiceDraft(
                    attachmentSha256 = saved.sha256,
                    mimeType = mimeType,
                    durationMillis = durationMillis,
                    transcript = tx.value.text,
                    detectedLanguage = tx.value.detectedLanguage,
                    transcriptionError = null,
                ),
            )
            is Outcome.Failure -> Outcome.Success(
                RecordedVoiceDraft(
                    attachmentSha256 = saved.sha256,
                    mimeType = mimeType,
                    durationMillis = durationMillis,
                    transcript = null,
                    detectedLanguage = null,
                    transcriptionError = tx.error,
                ),
            )
        }
    }

    suspend fun retryTranscription(
        attachmentSha256: String,
        mimeType: String,
        durationMillis: Long,
        transcriber: TranscriptionPort,
        languageHint: String? = null,
    ): Outcome<RecordedVoiceDraft> {
        val bytes = when (val b = attachments.getBytes(attachmentSha256)) {
            is Outcome.Failure -> return b
            is Outcome.Success -> b.value
        }
        return when (val tx = transcriber.transcribe(TranscriptionRequest(bytes, mimeType, languageHint))) {
            is Outcome.Success -> Outcome.Success(
                RecordedVoiceDraft(attachmentSha256, mimeType, durationMillis, tx.value.text, tx.value.detectedLanguage, null),
            )
            is Outcome.Failure -> Outcome.Success(
                RecordedVoiceDraft(attachmentSha256, mimeType, durationMillis, null, null, tx.error),
            )
        }
    }

    suspend fun readAloud(text: String, languageTag: String = "en") {
        speech?.speak(text, languageTag)
    }

    fun stopReadAloud() {
        speech?.stop()
    }
}

/** Live voice session events (T-R1-VOICE-04, architecture §9.3). */
sealed interface VoiceEvent {
    data class Connected(val sessionId: String, val dialect: String) : VoiceEvent
    data class UserTranscriptDelta(val text: String, val isFinal: Boolean) : VoiceEvent
    data class AssistantTextDelta(val text: String, val itemId: String? = null) : VoiceEvent
    data class AssistantAudioChunk(val frame: PcmFrame, val itemId: String? = null) : VoiceEvent
    data class ToolCallRequested(val callId: String, val name: String, val args: JsonObject) : VoiceEvent
    data class BargeInTruncated(val itemId: String?, val playedMillis: Long, val generation: Long) : VoiceEvent
    data class UsageTick(val audioInSeconds: Double, val audioOutSeconds: Double, val costMicros: Long) : VoiceEvent
    data class Reconnecting(val attempt: Int) : VoiceEvent
    data class Ended(val reason: String) : VoiceEvent
    data class Failed(val error: KiraError) : VoiceEvent
}

data class VoiceSessionConfig(
    val spaceId: SpaceId,
    val chatId: ChatId,
    val route: ProviderRoute,
    val account: ProviderAccount,
    val ephemeralSecret: String,
    val instructions: String,
    val voiceName: String = "alloy",
    val maxDurationSeconds: Long = 900L,
    val softCostCapMicros: Long = 1_000_000L, // $1.00
    val hardCostCapMicros: Long = 3_000_000L, // $3.00
)

/** Live voice WebSocket transport contract (OpenAI Realtime 2.1 / Gemini Live). */
interface VoiceTransport {
    val dialectName: String
    fun connect(config: VoiceSessionConfig): Flow<VoiceEvent>
    suspend fun sendAudio(frame: PcmFrame)
    suspend fun sendToolResult(callId: String, outputJson: String)
    suspend fun truncateAssistantItem(itemId: String, playedMillis: Long)
    suspend fun updateInstructions(instructions: String)
    suspend fun close()
}

/**
 * Live voice cost meter tracking audio-in/out seconds and enforcing soft/hard caps (AT-LIVE-05).
 */
class VoiceCostMeter(
    private val inputMicrosPerMinute: Long = 60_000L,
    private val outputMicrosPerMinute: Long = 240_000L,
    private val softCapMicros: Long = 1_000_000L,
    private val hardCapMicros: Long = 3_000_000L,
) {
    data class Snapshot(
        val audioInSeconds: Double = 0.0,
        val audioOutSeconds: Double = 0.0,
        val costMicros: Long = 0L,
        val softCapReached: Boolean = false,
        val hardCapReached: Boolean = false,
    )

    private val state = MutableStateFlow(Snapshot())
    val snapshot: StateFlow<Snapshot> = state.asStateFlow()

    fun addAudio(inSeconds: Double = 0.0, outSeconds: Double = 0.0): Snapshot {
        val prev = state.value
        val nextIn = prev.audioInSeconds + inSeconds.coerceAtLeast(0.0)
        val nextOut = prev.audioOutSeconds + outSeconds.coerceAtLeast(0.0)
        val cost = ((nextIn / 60.0) * inputMicrosPerMinute + (nextOut / 60.0) * outputMicrosPerMinute).toLong()
        val next = Snapshot(
            audioInSeconds = nextIn,
            audioOutSeconds = nextOut,
            costMicros = cost,
            softCapReached = cost >= softCapMicros,
            hardCapReached = cost >= hardCapMicros,
        )
        state.value = next
        return next
    }
}

/**
 * Voice tool bridge (ADR-013, AT-LIVE-04):
 * Holds ONLY [EffectProposer], NEVER `ApprovalSheet` — voice speech can NEVER approve consequential actions!
 * Consequential (`EXTERNAL_WRITE`) tool calls create a pending approval card in the UI and return
 * `awaiting_user_approval` to the voice model.
 */
class VoiceToolBridge(
    private val registry: ToolRegistry,
    private val effectProposer: EffectProposer,
) {
    suspend fun handleToolCall(
        spaceId: SpaceId,
        chatId: ChatId,
        runId: RunId,
        toolName: String,
        args: JsonObject,
        isTainted: Boolean,
    ): String {
        val tool = registry.get(toolName)
            ?: return buildJsonObject { put("error", "unknown_tool"); put("tool", toolName) }.toString()
        val outcome = tool.invoke(ToolContext(spaceId, chatId, runId, isTainted), args)
        return when (outcome) {
            is ToolOutcome.Result -> buildJsonObject {
                put("status", "ok")
                put("display", outcome.displayText)
                put("data", outcome.data)
            }.toString()
            is ToolOutcome.Error -> buildJsonObject {
                put("status", "error")
                put("code", outcome.code)
                put("message", outcome.message)
            }.toString()
            is ToolOutcome.ProposedEffect -> {
                when (val proposed = effectProposer.propose(outcome.request)) {
                    is Outcome.Failure -> buildJsonObject {
                        put("status", "error")
                        put("message", proposed.error.detail ?: "failed to propose effect")
                    }.toString()
                    is Outcome.Success -> when (val p = proposed.value) {
                        is Proposal.NeedsApproval -> buildJsonObject {
                            put("status", "awaiting_user_approval")
                            put("effect_id", p.effect.id.value)
                            put("message", "Approval card created on screen. Voice cannot approve external actions; ask the user to tap Approve.")
                        }.toString()
                        is Proposal.PreApproved -> buildJsonObject {
                            put("status", "pre_approved")
                            put("effect_id", p.effect.id.value)
                        }.toString()
                    }
                }
            }
        }
    }
}

enum class LiveVoiceState { IDLE, CONNECTING, LISTENING, SPEAKING, RECONNECTING, ENDED }

/**
 * Live voice session manager handling barge-in truncation with generation counters, captions,
 * cost caps, tool calls via [VoiceToolBridge], and ephemeral-secret enforcement (T-R1-VOICE-04, AT-LIVE-01..05).
 */
class VoiceSessionManager(
    private val audio: AudioIOPort,
    private val toolBridge: VoiceToolBridge,
    private val clock: KiraClock = KiraClock.System,
) {
    private val _state = MutableStateFlow(LiveVoiceState.IDLE)
    val state: StateFlow<LiveVoiceState> = _state.asStateFlow()

    private var turnGeneration: Long = 0L
    private var currentAssistantItemId: String? = null
    private var currentAssistantPlayedMs: Long = 0L

    fun currentGeneration(): Long = turnGeneration

    /**
     * Triggered when user speech interrupts assistant playback (AT-LIVE-02):
     * immediately stops local audio (`<= 50 ms`), bumps turn generation, and sends server truncation.
     */
    suspend fun handleBargeIn(transport: VoiceTransport): VoiceEvent.BargeInTruncated {
        audio.stopPlaybackNow()
        turnGeneration++
        val item = currentAssistantItemId
        val played = currentAssistantPlayedMs
        currentAssistantItemId = null
        currentAssistantPlayedMs = 0L
        _state.value = LiveVoiceState.LISTENING
        if (item != null) {
            transport.truncateAssistantItem(item, played)
        }
        return VoiceEvent.BargeInTruncated(item, played, turnGeneration)
    }

    /** Processes one incoming [VoiceEvent], enforcing cost caps, barge-in accounting, and tool bridging. */
    suspend fun onTransportEvent(
        event: VoiceEvent,
        config: VoiceSessionConfig,
        runId: RunId,
        transport: VoiceTransport,
        meter: VoiceCostMeter,
        isTainted: Boolean = false,
    ): Boolean {
        when (event) {
            is VoiceEvent.Connected -> _state.value = LiveVoiceState.LISTENING
            is VoiceEvent.AssistantAudioChunk -> {
                _state.value = LiveVoiceState.SPEAKING
                currentAssistantItemId = event.itemId ?: currentAssistantItemId
                currentAssistantPlayedMs += event.frame.durationMillis
                audio.playPcm(event.frame)
                val snap = meter.addAudio(outSeconds = event.frame.durationMillis / 1000.0)
                if (snap.hardCapReached) {
                    audio.stopPlaybackNow()
                    transport.close()
                    _state.value = LiveVoiceState.ENDED
                    return false
                }
            }
            is VoiceEvent.ToolCallRequested -> {
                val outJson = toolBridge.handleToolCall(config.spaceId, config.chatId, runId, event.name, event.args, isTainted)
                transport.sendToolResult(event.callId, outJson)
            }
            is VoiceEvent.Reconnecting -> _state.value = LiveVoiceState.RECONNECTING
            is VoiceEvent.Ended, is VoiceEvent.Failed -> {
                audio.stopPlaybackNow()
                audio.stopCapture()
                _state.value = LiveVoiceState.ENDED
                return false
            }
            else -> Unit
        }
        return true
    }

    /** Validates that live sessions never transmit long-lived OpenAI `sk-` keys over WebSockets. */
    fun validateEphemeralSecret(dialect: String, secret: String): Outcome<Unit> {
        if (dialect.equals("openai_realtime", ignoreCase = true) && secret.startsWith("sk-")) {
            return Outcome.Failure(KiraError.Policy("OpenAI Realtime WebSocket requires an ephemeral client secret (ek_*), never a long-lived API key"))
        }
        if (secret.isBlank()) {
            return Outcome.Failure(KiraError.Auth("missing voice session secret"))
        }
        return Outcome.Success(Unit)
    }
}
