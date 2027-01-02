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
import dev.kira.domain.orchestrator.ToolLookup
import dev.kira.domain.orchestrator.ToolScope
import dev.kira.agent.tools.UntrustedDataSanitizer
import dev.kira.domain.providers.ToolDefinition
import dev.kira.domain.providers.ModelPricing
import dev.kira.domain.providers.ProviderAccount
import dev.kira.domain.providers.ProviderRoute
import dev.kira.domain.providers.TokenUsage
import dev.kira.domain.tools.effects.EffectProposer
import dev.kira.domain.tools.effects.Proposal
import dev.kira.domain.tools.effects.RunTaintTracker
import dev.kira.domain.tools.effects.TaintSource
import dev.kira.domain.usage.CostCalculator
import dev.kira.domain.usage.UsageRecorder
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    /**
     * Suspends until all buffers previously queued via [playPcm] finish playing or [stopPlaybackNow] is called.
     * Blocking implementations (Desktop/Android) return immediately once [playPcm] returns; buffered non-blocking
     * implementations (iOS `AVAudioPlayerNode`) wait for scheduled buffers to drain.
     */
    suspend fun awaitPlaybackComplete() {}
    /**
     * Audible milliseconds consumed by the output device since playback started or the last [stopPlaybackNow],
     * or `null` when the playback implementation does not track consumed output separately from [playPcm] (#114).
     */
    fun playedPlaybackMillis(): Long? = null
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
        onStored: (sha256: String) -> Unit = {},
    ): Outcome<RecordedVoiceDraft> {
        // Persist encrypted audio BEFORE network/transcription so crashes or failures never lose recording (AT-VMSG-02)
        val saved = when (val put = attachments.put(spaceId.value, mimeType, audioBytes, stripExif = false)) {
            is Outcome.Failure -> return put
            is Outcome.Success -> put.value
        }
        // The caller records the stored recording before transcription starts, so an app kill during it loses nothing.
        onStored(saved.sha256)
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
    data object UserSpeechStarted : VoiceEvent
    data class UserTranscriptDelta(val text: String, val isFinal: Boolean) : VoiceEvent
    data class AssistantTextDelta(val text: String, val itemId: String? = null) : VoiceEvent
    data class AssistantAudioChunk(val frame: PcmFrame, val itemId: String? = null) : VoiceEvent
    data class ToolCallRequested(val callId: String, val name: String, val args: JsonObject) : VoiceEvent
    data class BargeInTruncated(val itemId: String?, val playedMillis: Long, val generation: Long) : VoiceEvent
    data class ProviderUsage(val usage: TokenUsage) : VoiceEvent
    data class UsageTick(val audioInSeconds: Double, val audioOutSeconds: Double, val costMicros: Long) : VoiceEvent
    data class Reconnecting(val attempt: Int) : VoiceEvent

    /** The assistant finished its reply (OpenAI `response.done`, Gemini `turnComplete`): the turn can be saved (L-01). */
    data object TurnComplete : VoiceEvent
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
    /**
     * Kira tools the model may call in this session (L-06, AT-LIVE-04, #103): only the Space's allowed voice scopes.
     * Each call is still checked and routed through [VoiceToolBridge]; a declaration grants nothing by itself.
     */
    val tools: List<ToolDefinition> = emptyList(),
)

/** Live voice WebSocket transport contract (OpenAI Realtime 2.1 / Gemini Live). */
interface VoiceTransport {
    val dialectName: String
    fun connect(config: VoiceSessionConfig): Flow<VoiceEvent>
    suspend fun sendAudio(frame: PcmFrame)
    suspend fun sendToolResult(callId: String, outputJson: String)
    suspend fun cancelResponse() = Unit
    suspend fun truncateAssistantItem(itemId: String, playedMillis: Long)
    suspend fun updateInstructions(instructions: String)
    suspend fun close()
}

/**
 * Live voice cost meter tracking audio-in/out seconds and enforcing soft/hard caps (AT-LIVE-05).
 * Reconciles provider-reported usage against live audio-duration estimates using `maxOf` so the
 * same audio turn is never double-counted while still enforcing real-time caps mid-turn.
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
    private var estimatedInSeconds: Double = 0.0
    private var estimatedOutSeconds: Double = 0.0
    private var reportedInSeconds: Double = 0.0
    private var reportedOutSeconds: Double = 0.0
    private var lastPersistedInSeconds: Double = 0.0
    private var lastPersistedOutSeconds: Double = 0.0
    private var reportedCostMicros: Long = 0L

    /** Returns the unpersisted audio-in/out second deltas since the last call, for usage ledger records. */
    fun consumeUnpersistedAudioDeltas(): Pair<Double, Double> {
        val snap = state.value
        val deltaIn = (snap.audioInSeconds - lastPersistedInSeconds).coerceAtLeast(0.0)
        val deltaOut = (snap.audioOutSeconds - lastPersistedOutSeconds).coerceAtLeast(0.0)
        lastPersistedInSeconds = snap.audioInSeconds
        lastPersistedOutSeconds = snap.audioOutSeconds
        return deltaIn to deltaOut
    }

    private fun publish(): Snapshot {
        val estimatedCost = ((estimatedInSeconds / 60.0) * inputMicrosPerMinute + (estimatedOutSeconds / 60.0) * outputMicrosPerMinute).toLong()
        val effectiveCost = maxOf(estimatedCost, reportedCostMicros)
        val next = Snapshot(
            audioInSeconds = maxOf(estimatedInSeconds, reportedInSeconds),
            audioOutSeconds = maxOf(estimatedOutSeconds, reportedOutSeconds),
            costMicros = effectiveCost,
            softCapReached = effectiveCost >= softCapMicros,
            hardCapReached = effectiveCost >= hardCapMicros,
        )
        state.value = next
        return next
    }

    fun addAudio(inSeconds: Double = 0.0, outSeconds: Double = 0.0): Snapshot {
        estimatedInSeconds += inSeconds.coerceAtLeast(0.0)
        estimatedOutSeconds += outSeconds.coerceAtLeast(0.0)
        return publish()
    }

    /** Reconciles provider-reported token/audio usage into the live session cost cap without double-counting (Issue #21). */
    fun addProviderUsage(usage: TokenUsage, pricing: ModelPricing?): Snapshot {
        val deltaCost = CostCalculator.calculate(usage, pricing, "live").costMicros
        reportedCostMicros += deltaCost
        reportedInSeconds += usage.audioInputSeconds.coerceAtLeast(0.0)
        reportedOutSeconds += usage.audioOutputSeconds.coerceAtLeast(0.0)
        return publish()
    }
}

/**
 * Voice tool bridge (ADR-013, AT-LIVE-04, Issue #11):
 * - Holds ONLY [EffectProposer], NEVER `ApprovalSheet` — voice speech can NEVER approve consequential actions!
 * - Enforces [allowedScopesProvider] just like the text orchestrator.
 * - Rejects `ToolOutcome.Result` from `EXTERNAL_WRITE` tools (blocks write bypasses).
 * - Marks [taintTracker] and wraps untrusted results with [UntrustedDataSanitizer].
 */
class VoiceToolBridge(
    private val registry: ToolLookup,
    private val effectProposer: EffectProposer,
    private val taintTracker: RunTaintTracker? = null,
    private val allowedScopesProvider: (SpaceId) -> Set<ToolScope> = { setOf(ToolScope.BASE, ToolScope.MEMORY) },
    private val untrustedWrapper: UntrustedDataSanitizer = UntrustedDataSanitizer.default(),
) {
    /** The tools a live session in [spaceId] may be told about: the same scopes [handleToolCall] enforces (#103). */
    fun declarations(spaceId: SpaceId): List<ToolDefinition> = registry.definitionsFor(allowedScopesProvider(spaceId))

    suspend fun handleToolCall(
        spaceId: SpaceId,
        chatId: ChatId,
        runId: RunId,
        toolName: String,
        args: JsonObject,
        isTainted: Boolean = false,
    ): String {
        val tool = registry.get(toolName)
            ?: return buildJsonObject { put("error", "unknown_tool"); put("tool", toolName) }.toString()
        val allowedScopes = allowedScopesProvider(spaceId)
        if (tool.scope !in allowedScopes) {
            return buildJsonObject {
                put("status", "error")
                put("code", "scope_denied")
                put("message", "Tool $toolName is outside allowed voice scopes")
            }.toString()
        }
        val effectiveTainted = isTainted || (taintTracker?.isTainted(runId) == true)
        val outcome = tool.invoke(ToolContext(spaceId, chatId, runId, effectiveTainted), args)
        return when (outcome) {
            is ToolOutcome.Result -> {
                if (tool.effectClass == EffectClass.EXTERNAL_WRITE) {
                    return buildJsonObject {
                        put("status", "error")
                        put("code", "external_write_bypass_rejected")
                        put("message", "Tool $toolName is EXTERNAL_WRITE and must return ProposedEffect")
                    }.toString()
                }
                val resultTainted = outcome.tainted ||
                    tool.effectClass == EffectClass.EXTERNAL_READ ||
                    tool.scope in setOf(ToolScope.WEB, ToolScope.MCP, ToolScope.T3, ToolScope.CALENDAR)
                if (resultTainted) {
                    val source = outcome.taintSource ?: when (tool.scope) {
                        ToolScope.WEB -> TaintSource.URL_READ
                        ToolScope.MCP -> TaintSource.MCP_TOOL
                        ToolScope.T3 -> TaintSource.T3_TRANSCRIPT
                        ToolScope.CALENDAR -> TaintSource.CALENDAR
                        else -> TaintSource.URL_READ
                    }
                    taintTracker?.mark(runId, source)
                    buildJsonObject {
                        put("status", "ok")
                        put("untrusted_data", untrustedWrapper.wrap(toolName, outcome.data.toString()))
                    }.toString()
                } else {
                    buildJsonObject {
                        put("status", "ok")
                        put("display", outcome.displayText)
                        put("data", outcome.data)
                    }.toString()
                }
            }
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
 * Live voice session manager handling Mutex-confined barge-in truncation with generation counters,
 * captions, cost caps, provider usage metering, tool calls via [VoiceToolBridge], and ephemeral-secret
 * enforcement (T-R1-VOICE-04, AT-LIVE-01..05, Issues #11 & #21).
 */
class VoiceSessionManager(
    private val audio: AudioIOPort,
    private val toolBridge: VoiceToolBridge,
    private val clock: KiraClock = KiraClock.System,
    private val usageService: UsageRecorder? = null,
) {
    /** Tool declarations for a session in [spaceId] (#103). */
    fun toolDeclarations(spaceId: SpaceId): List<ToolDefinition> = toolBridge.declarations(spaceId)

    private val _state = MutableStateFlow(LiveVoiceState.IDLE)
    val state: StateFlow<LiveVoiceState> = _state.asStateFlow()

    private data class PlaybackSpan(
        val itemId: String?,
        val startPlaybackMs: Long,
        var queuedDurationMs: Long,
    ) {
        val endPlaybackMs: Long get() = startPlaybackMs + queuedDurationMs
    }

    private val stateMutex = Mutex()
    private var turnGeneration: Long = 0L
    private var suppressedItemId: String? = null
    private val playbackSpans = mutableListOf<PlaybackSpan>()
    private var totalQueuedPlaybackMs: Long = 0L

    suspend fun currentGeneration(): Long = stateMutex.withLock { turnGeneration }

    private fun clearPlaybackTrackingLocked() {
        playbackSpans.clear()
        totalQueuedPlaybackMs = 0L
    }

    private fun resolveTruncateTargetLocked(playedPlaybackMs: Long?): Pair<String, Long>? {
        if (playbackSpans.isEmpty()) return null
        if (playedPlaybackMs == null) {
            val last = playbackSpans.lastOrNull { it.itemId != null } ?: return null
            return last.itemId!! to last.queuedDurationMs.coerceAtLeast(0L)
        }
        val consumed = playedPlaybackMs.coerceAtLeast(0L)
        val active = playbackSpans.firstOrNull { consumed < it.endPlaybackMs }
            ?: playbackSpans.lastOrNull { it.itemId != null }
            ?: return null
        val itemId = active.itemId ?: return null
        val itemOffset = (consumed - active.startPlaybackMs).coerceIn(0L, active.queuedDurationMs.coerceAtLeast(0L))
        return itemId to itemOffset
    }

    /**
     * Triggered when user speech interrupts assistant playback (AT-LIVE-02, #114):
     * captures the audible playback position before silencing local audio (`<= 50 ms`), bumps turn generation
     * under [stateMutex], and truncates the active assistant item at its item-relative consumed offset.
     */
    suspend fun handleBargeIn(transport: VoiceTransport): VoiceEvent.BargeInTruncated {
        val (item, played, gen) = stateMutex.withLock {
            val playbackMs = audio.playedPlaybackMillis()
            audio.stopPlaybackNow()
            turnGeneration++
            val target = resolveTruncateTargetLocked(playbackMs)
            suppressedItemId = target?.first
            clearPlaybackTrackingLocked()
            _state.value = LiveVoiceState.LISTENING
            Triple(target?.first, target?.second ?: 0L, turnGeneration)
        }
        runCatching { transport.cancelResponse() }
            .onFailure { if (it is kotlin.coroutines.cancellation.CancellationException) throw it }
        if (item != null) {
            transport.truncateAssistantItem(item, played)
        }
        return VoiceEvent.BargeInTruncated(item, played, gen)
    }

    /** Sends captured mic audio and meters input audio seconds (Issue #21). */
    suspend fun sendMicFrame(frame: PcmFrame, transport: VoiceTransport, meter: VoiceCostMeter): Boolean {
        transport.sendAudio(frame)
        val snap = meter.addAudio(inSeconds = frame.durationMillis / 1000.0)
        if (snap.hardCapReached) {
            stateMutex.withLock {
                audio.stopPlaybackNow()
                clearPlaybackTrackingLocked()
            }
            audio.stopCapture()
            transport.close()
            _state.value = LiveVoiceState.ENDED
            return false
        }
        return true
    }

    /** Processes one incoming [VoiceEvent], enforcing cost caps, VAD barge-in, usage metering, and tool bridging. */
    suspend fun onTransportEvent(
        event: VoiceEvent,
        config: VoiceSessionConfig,
        runId: RunId,
        transport: VoiceTransport,
        meter: VoiceCostMeter,
        isTainted: Boolean = false,
        pricing: ModelPricing? = null,
    ): Boolean {
        when (event) {
            is VoiceEvent.Connected -> {
                stateMutex.withLock {
                    audio.stopPlaybackNow()
                    clearPlaybackTrackingLocked()
                    _state.value = LiveVoiceState.LISTENING
                }
            }
            is VoiceEvent.UserSpeechStarted -> {
                handleBargeIn(transport)
            }
            is VoiceEvent.AssistantAudioChunk -> {
                val durMs = event.frame.durationMillis.coerceAtLeast(0L)
                val dropped = stateMutex.withLock {
                    if (suppressedItemId != null && event.itemId == suppressedItemId) {
                        true
                    } else {
                        if (event.itemId != null && event.itemId != suppressedItemId) {
                            suppressedItemId = null
                        }
                        _state.value = LiveVoiceState.SPEAKING
                        val last = playbackSpans.lastOrNull()
                        if (last != null && (event.itemId == null || event.itemId == last.itemId)) {
                            last.queuedDurationMs += durMs
                        } else {
                            playbackSpans += PlaybackSpan(
                                itemId = event.itemId,
                                startPlaybackMs = totalQueuedPlaybackMs,
                                queuedDurationMs = durMs,
                            )
                        }
                        totalQueuedPlaybackMs += durMs
                        false
                    }
                }
                if (dropped) return true
                audio.playPcm(event.frame)
                val snap = meter.addAudio(outSeconds = durMs / 1000.0)
                if (snap.hardCapReached) {
                    stateMutex.withLock {
                        audio.stopPlaybackNow()
                        clearPlaybackTrackingLocked()
                    }
                    transport.close()
                    _state.value = LiveVoiceState.ENDED
                    return false
                }
            }
            is VoiceEvent.ProviderUsage -> {
                val (deltaAudioIn, deltaAudioOut) = meter.consumeUnpersistedAudioDeltas()
                val enrichedUsage = event.usage.copy(
                    audioInputSeconds = maxOf(event.usage.audioInputSeconds, deltaAudioIn),
                    audioOutputSeconds = maxOf(event.usage.audioOutputSeconds, deltaAudioOut),
                )
                val snap = meter.addProviderUsage(enrichedUsage, pricing)
                usageService?.enqueueRecord(
                    dedupeKey = "voice:${runId.value}:${clock.nowMillis()}",
                    spaceId = config.spaceId,
                    chatId = config.chatId,
                    runId = runId,
                    accountId = config.account.id,
                    routeId = config.route.id,
                    dialect = config.account.dialect,
                    modelId = config.route.modelId,
                    usage = enrichedUsage,
                )
                if (snap.hardCapReached) {
                    stateMutex.withLock {
                        audio.stopPlaybackNow()
                        clearPlaybackTrackingLocked()
                    }
                    transport.close()
                    _state.value = LiveVoiceState.ENDED
                    return false
                }
            }
            is VoiceEvent.ToolCallRequested -> {
                val outJson = toolBridge.handleToolCall(config.spaceId, config.chatId, runId, event.name, event.args, isTainted)
                transport.sendToolResult(event.callId, outJson)
            }
            is VoiceEvent.TurnComplete -> {
                stateMutex.withLock { suppressedItemId = null }
            }
            is VoiceEvent.Reconnecting -> _state.value = LiveVoiceState.RECONNECTING
            is VoiceEvent.Ended, is VoiceEvent.Failed -> {
                stateMutex.withLock {
                    audio.stopPlaybackNow()
                    clearPlaybackTrackingLocked()
                }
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
