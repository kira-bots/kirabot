package dev.kira.app

import dev.kira.app.di.KiraRuntime
import dev.kira.core.logging.KiraLog
import dev.kira.core.logging.LogLevel
import dev.kira.core.model.ChatId
import dev.kira.core.model.Outcome
import dev.kira.core.model.RunId
import dev.kira.core.model.SpaceId
import dev.kira.domain.providers.CredentialResolver
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.ResolvedRoute
import dev.kira.domain.voice.VoiceCostMeter
import dev.kira.domain.voice.VoiceEvent
import dev.kira.domain.voice.VoiceSessionConfig
import dev.kira.domain.voice.VoiceTransport
import dev.kira.providers.openai.OpenAiRealtimeSecrets
import dev.kira.ui.voice.VoiceIssue
import dev.kira.ui.voice.VoiceScreenState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.koin.core.Koin

internal class KiraLiveVoice(
    private val koin: Koin,
    private val scope: CoroutineScope,
    private val update: ((VoiceScreenState) -> VoiceScreenState) -> Unit,
    /** Called after spoken turns were saved into the chat (L-01, #105), so the chat shows them. */
    private val onTranscriptSaved: () -> Unit = {},
) {
    private val muted = MutableStateFlow(false)
    private var sessionJob: Job? = null
    private val currentTransport = MutableStateFlow<VoiceTransport?>(null)

    fun start(
        runtime: KiraRuntime,
        spaceId: SpaceId,
        chatId: ChatId,
        requestMicrophone: suspend () -> Boolean,
    ) {
        if (sessionJob?.isActive == true) return
        val previousJob = sessionJob
        val existingResolved = runtime.routeSelector.resolveAll()
            .filter { it.route.role == ModelRole.VOICE_LIVE && it.account.dialect in voiceDialects }
            .minByOrNull { it.route.priority }
        val fallbackAccount = if (existingResolved == null) {
            runtime.accounts.listCached().firstOrNull { it.enabled && it.dialect in voiceDialects }
        } else {
            null
        }
        if (existingResolved == null && fallbackAccount == null) {
            update { it.copy(issue = VoiceIssue.NEEDS_SETUP) }
            return
        }

        val initialRouteLabel = existingResolved?.let { "${it.account.label} · ${it.route.displayName}" }
            ?: fallbackAccount?.let { acc ->
                val model = if (acc.dialect == Dialect.GEMINI) DEFAULT_GEMINI_LIVE_MODEL else DEFAULT_OPENAI_LIVE_MODEL
                "${acc.label} · $model"
            }.orEmpty()

        muted.value = false
        update {
            VoiceScreenState(
                sessionState = "Connecting",
                active = true,
                routeLabel = initialRouteLabel,
            )
        }
        sessionJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            previousJob?.cancelAndJoin()
            var issue: VoiceIssue? = null
            var transport: VoiceTransport? = null
            try {
                val resolved = existingResolved ?: run {
                    val acc = fallbackAccount ?: run {
                        issue = VoiceIssue.NEEDS_SETUP
                        return@launch
                    }
                    val defaultLiveModel = if (acc.dialect == Dialect.GEMINI) {
                        DEFAULT_GEMINI_LIVE_MODEL
                    } else {
                        DEFAULT_OPENAI_LIVE_MODEL
                    }
                    runtime.routes.addRoute(acc.id, defaultLiveModel, role = ModelRole.VOICE_LIVE, priority = 0)
                    runtime.syncAllDestinations()
                    runtime.routeSelector.resolveAll()
                        .filter { it.route.role == ModelRole.VOICE_LIVE && it.account.dialect in voiceDialects }
                        .minByOrNull { it.route.priority }
                        ?: run {
                            issue = VoiceIssue.NEEDS_SETUP
                            return@launch
                        }
                }
                if (!requestMicrophone()) {
                    issue = VoiceIssue.MICROPHONE
                    return@launch
                }
                val key = voiceCredential(resolved)
                if (key.isNullOrBlank()) {
                    issue = VoiceIssue.CONNECTION
                    return@launch
                }
                val selectedTransport = if (resolved.account.dialect == Dialect.GEMINI) {
                    runtime.geminiLiveTransport
                } else {
                    runtime.openAiRealtimeTransport
                }
                if (runtime.voiceSessionManager.validateEphemeralSecret(selectedTransport.dialectName, key) is Outcome.Failure) {
                    issue = VoiceIssue.NEEDS_SETUP
                    return@launch
                }
                transport = selectedTransport
                currentTransport.value = selectedTransport
                val config = VoiceSessionConfig(
                    spaceId = spaceId,
                    chatId = chatId,
                    route = resolved.route,
                    account = resolved.account,
                    ephemeralSecret = key,
                    instructions = buildLiveVoiceInstructions(runtime, spaceId, chatId),
                    tools = runtime.voiceSessionManager.toolDeclarations(spaceId),
                )
                KiraLog.i("KiraLiveVoice", "starting session model=${resolved.route.modelId} dialect=${resolved.account.dialect.wire} tools=${config.tools.size}")
                issue = withTimeout(config.maxDurationSeconds * 1000) {
                    runSession(runtime, resolved, config, selectedTransport)
                }
                if (issue != null) {
                    KiraLog.w("KiraLiveVoice", "session ended with issue=$issue model=${resolved.route.modelId}")
                }
            } catch (_: TimeoutCancellationException) {
                KiraLog.w("KiraLiveVoice", "session hit duration limit")
                issue = VoiceIssue.SESSION_LIMIT
            } catch (_: MicrophoneUnavailable) {
                KiraLog.w("KiraLiveVoice", "microphone unavailable")
                issue = VoiceIssue.MICROPHONE
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                KiraLog.e("KiraLiveVoice", "unhandled voice session error", t)
                issue = VoiceIssue.CONNECTION
            } finally {
                currentTransport.value = null
                runCatching { runtime.audio.stopCapture() }
                runCatching { runtime.audio.stopPlaybackNow() }
                withContext(NonCancellable) {
                    runCatching { transport?.close() }
                    update { it.copy(active = false, micActive = false, micMuted = false, sessionState = "Idle", issue = issue) }
                }
            }
        }
    }

    fun stop() {
        sessionJob?.cancel()
        // "Set up a live model" is about the moment Start was tapped. Leaving Voice (for example to set one up) drops
        // it, so coming back offers Start again and checks the routes afresh (#127).
        if (sessionJob?.isCompleted != false) {
            update { if (it.issue == VoiceIssue.NEEDS_SETUP) it.copy(issue = null) else it }
        }
    }

    fun toggleMicrophone() {
        if (currentTransport.value != null) {
            val next = !muted.value
            muted.value = next
            update { it.copy(micMuted = next) }
        }
    }

    fun interrupt(runtime: KiraRuntime) {
        val transport = currentTransport.value ?: return
        scope.launch {
            try {
                runtime.voiceSessionManager.handleBargeIn(transport)
                update { if (it.active) it.copy(sessionState = "Listening") else it }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Playback already stopped locally. The receive loop reports any connection failure.
            }
        }
    }

    private suspend fun voiceCredential(route: ResolvedRoute): String? = when (route.account.dialect) {
        Dialect.OPENAI_RESPONSES -> (koin.get<OpenAiRealtimeSecrets>().mint(route.account, route.route.modelId)
            as? Outcome.Success)?.value?.value
        Dialect.GEMINI -> (koin.get<CredentialResolver>().resolveApiKey(route.account) as? Outcome.Success)?.value
        else -> null
    }

    private suspend fun runSession(
        runtime: KiraRuntime,
        route: ResolvedRoute,
        config: VoiceSessionConfig,
        transport: VoiceTransport,
    ): VoiceIssue? = coroutineScope {
        val manager = runtime.voiceSessionManager
        val meter = VoiceCostMeter(softCapMicros = config.softCostCapMicros, hardCapMicros = config.hardCostCapMicros)
        val runId = RunId(runtime.store.newId())
        val connected = MutableStateFlow(false)
        val sampleRate = if (route.account.dialect == Dialect.GEMINI) 16_000 else 24_000
        val capture = launch {
            var sentFrames = 0L
            combine(connected, muted) { online, micMuted -> online && !micMuted }.collectLatest { captureEnabled ->
                if (captureEnabled) {
                    KiraLog.i("KiraLiveVoice", "starting mic capture sr=$sampleRate model=${route.route.modelId}")
                    runtime.audio.startCapture(sampleRate)
                        .takeWhile { frame ->
                            sentFrames++
                            if (sentFrames == 1L || sentFrames % 50L == 0L) {
                                KiraLog.d("KiraLiveVoice", "mic frame#$sentFrames bytes=${frame.pcm16Le.size} sr=${frame.sampleRateHz}")
                            }
                            manager.sendMicFrame(frame, transport, meter)
                        }
                        .collect {}
                    if (!meter.snapshot.value.hardCapReached) throw MicrophoneUnavailable()
                }
            }
        }
        val micStatus = launch {
            runtime.audio.micActive.collect { active -> update { it.copy(micActive = active) } }
        }
        val costStatus = launch {
            meter.snapshot.collect { snap ->
                val cents = (snap.costMicros / 10_000L).coerceAtLeast(0L)
                val cost = "$${cents / 100}.${(cents % 100).toString().padStart(2, '0')}"
                update { it.copy(costFormatted = cost, softCapWarned = snap.softCapReached) }
            }
        }

        val transcript = LiveVoiceTranscript(
            store = runtime.store,
            chatId = config.chatId,
            sessionId = runId.value,
            routeId = route.route.id.value,
            onSaveFailed = { runtime.logs.log(LogLevel.WARN, "voice", "spoken turn not saved: ${it::class.simpleName}") },
        )
        var issue: VoiceIssue? = null
        var lastSpeaker: String? = null
        var assistantItem: String? = null
        fun appendCaption(speaker: String, text: String, newItem: Boolean = false) {
            val startsLine = lastSpeaker != speaker || newItem
            lastSpeaker = speaker
            update {
                val prefix = if (startsLine) {
                    if (it.captionsText.isBlank()) "$speaker: " else "\n\n$speaker: "
                } else {
                    ""
                }
                it.copy(captionsText = (it.captionsText + prefix + text).takeLast(12_000))
            }
        }

        try {
            transport.connect(config).takeWhile { event ->
                val shouldContinue = manager.onTransportEvent(event, config, runId, transport, meter, pricing = route.pricing)
                when (event) {
                    is VoiceEvent.Connected -> {
                        KiraLog.i("KiraLiveVoice", "connected dialect=${event.dialect}")
                        connected.value = true
                        update { it.copy(sessionState = "Listening") }
                    }
                    is VoiceEvent.Reconnecting -> {
                        KiraLog.w("KiraLiveVoice", "reconnecting attempt=${event.attempt}")
                        connected.value = false
                        update { it.copy(sessionState = "Reconnecting") }
                    }
                    is VoiceEvent.UserSpeechStarted -> {
                        KiraLog.d("KiraLiveVoice", "barge-in user speech started")
                        transcript.onBargeIn()
                        update { it.copy(sessionState = "Listening") }
                    }
                    is VoiceEvent.TurnComplete -> {
                        KiraLog.d("KiraLiveVoice", "turn complete")
                        transcript.onTurnComplete()
                        onTranscriptSaved()
                        update { if (it.active) it.copy(sessionState = "Listening") else it }
                    }
                    is VoiceEvent.AssistantAudioChunk -> update { it.copy(sessionState = "Speaking") }
                    is VoiceEvent.ProviderUsage -> Unit
                    is VoiceEvent.UserTranscriptDelta -> if (event.isFinal) {
                        appendCaption("You", event.text, newItem = true)
                        transcript.onUserFinal(event.text)
                    }
                    is VoiceEvent.AssistantTextDelta -> {
                        transcript.onAssistantText(event.text)
                        appendCaption("Kira", event.text, newItem = event.itemId != null && event.itemId != assistantItem)
                        assistantItem = event.itemId
                    }
                    is VoiceEvent.Ended -> KiraLog.i("KiraLiveVoice", "ended reason=${event.reason}")
                    is VoiceEvent.Failed -> {
                        KiraLog.e("KiraLiveVoice", "failed error=${event.error.messageKey} detail=${event.error.detail}")
                        issue = VoiceIssue.CONNECTION
                    }
                    else -> Unit
                }
                shouldContinue
            }.collect {}
        } finally {
            capture.cancel()
            micStatus.cancel()
            costStatus.cancel()
            // Whatever was said before the session ended is kept; a reply cut off here is saved as interrupted.
            withContext(NonCancellable) {
                transcript.finish()
                if (transcript.saved > 0) onTranscriptSaved()
            }
        }
        if (meter.snapshot.value.hardCapReached) VoiceIssue.SESSION_LIMIT else issue
    }

    private class MicrophoneUnavailable : Exception()

    private suspend fun buildLiveVoiceInstructions(runtime: KiraRuntime, spaceId: SpaceId, chatId: ChatId): String = buildString {
        appendLine("You are Kira, a concise, helpful voice assistant. Speak naturally and briefly unless asked for depth.")
        val spaceInstructions = runtime.store.spaces.get(spaceId.value)?.instructions?.trim().orEmpty()
        if (spaceInstructions.isNotBlank()) {
            appendLine()
            appendLine("Space instructions:")
            appendLine(spaceInstructions.take(1_200))
        }
        val chat = runtime.store.chats.get(chatId.value)
        val incognito = chat?.incognito != 0L && chat != null
        if (!incognito) {
            val memories = runtime.memoryService.listActive(spaceId)
                .filter { it.sensitivity == dev.kira.domain.memory.MemorySensitivity.NORMAL }
                .take(8)
            if (memories.isNotEmpty()) {
                appendLine()
                appendLine("Known user context:")
                memories.forEach { m -> appendLine("- ${m.displayText.take(160)}") }
            }
        }
        val recentTurns = runtime.store.messages.list(chatId.value)
            .filter { it.state != "deleted" }
            .takeLast(6)
            .mapNotNull { msg ->
                val text = runtime.store.messages.parts(msg.id)
                    .filter { it.kind == dev.kira.core.model.PartKind.TEXT.wire }
                    .joinToString(" ") { it.body }
                    .trim()
                if (text.isBlank()) null else "${msg.role}: ${text.take(240)}"
            }
        if (recentTurns.isNotEmpty()) {
            appendLine()
            appendLine("Recent conversation:")
            recentTurns.forEach { appendLine(it) }
        }
    }.trim()

    private companion object {
        val voiceDialects = setOf(Dialect.OPENAI_RESPONSES, Dialect.GEMINI)
    }
}
