package dev.kira.domain.orchestrator

import dev.kira.agent.tools.UntrustedDataSanitizer
import dev.kira.agent.tools.UntrustedDataWrapper

import dev.kira.core.common.KiraClock
import dev.kira.core.common.SimpleLock
import dev.kira.core.database.KiraStore
import dev.kira.core.database.RunUsage
import dev.kira.core.logging.KiraLog
import dev.kira.core.model.ChatId
import dev.kira.core.net.isTransientNetworkFailure
import dev.kira.core.model.EffectState
import dev.kira.core.model.KiraError
import dev.kira.core.model.Message
import dev.kira.core.model.MessageId
import dev.kira.core.model.MessageRole
import dev.kira.core.model.PartKind
import dev.kira.core.model.MessageState
import dev.kira.core.model.Outcome
import dev.kira.core.model.RunId
import dev.kira.core.model.RunState
import dev.kira.core.model.SpaceId
import dev.kira.core.model.ToolCallStatus
import dev.kira.domain.conversations.ActiveBranchResolver
import dev.kira.domain.conversations.PreparedTurnContext
import dev.kira.domain.conversations.TurnExecutor
import dev.kira.domain.memory.ContextAssembler
import dev.kira.domain.providers.AttachmentSource
import dev.kira.domain.providers.CacheBreakpoint
import dev.kira.domain.providers.DecisionProfile
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.DialectPortResolver
import dev.kira.domain.providers.InferenceEvent
import dev.kira.domain.providers.InferenceHistory
import dev.kira.domain.providers.InferenceMessage
import dev.kira.domain.providers.InferencePart
import dev.kira.domain.providers.InferenceRequest
import dev.kira.domain.providers.PromptPrefixSplitter
import dev.kira.domain.providers.ResolvedRoute
import dev.kira.domain.providers.STREAM_IDLE_MILLIS
import dev.kira.domain.providers.StopReason
import dev.kira.domain.providers.ThinkingEffortSupport
import dev.kira.domain.providers.TokenUsage
import dev.kira.domain.providers.failWhenIdle
import dev.kira.domain.tools.effects.EffectExecutor
import dev.kira.domain.tools.effects.EffectGateway
import dev.kira.domain.tools.effects.EffectRequest
import dev.kira.domain.tools.effects.Proposal
import dev.kira.domain.tools.effects.RunTaintTracker
import dev.kira.domain.tools.effects.TaintSource
import dev.kira.domain.usage.CostCalculator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.coroutines.cancellation.CancellationException

data class OrchestratorLimits(
    val maxSteps: Int = 48,
    val maxWallClockMillis: Long = 15L * 60 * 1000,
    val maxRetriesPerTool: Int = 2,
    val maxToolResultChars: Int = 4_000,
    /** Compact older tool outputs from 2+ steps ago down to this length to avoid O(N^2) multi-step token growth. */
    val compactOlderToolResultChars: Int = 1_000,
    /** A model step that sends nothing for this long ends as a network failure; tool time is not counted. */
    val streamIdleMillis: Long = STREAM_IDLE_MILLIS,
    /** Upper bound for a single tool invocation or pre-approved effect dispatch so hung HTTP/MCP calls never freeze a turn. */
    val toolCallTimeoutMillis: Long = 60_000L,
)

/**
 * Kira-owned bounded multi-step orchestrator (T-R1-ORCH-01, ADR-013, architecture §6).
 *
 * - Plugs into [dev.kira.domain.conversations.ConversationEngine] via [TurnExecutor].
 * - Records `run` and `tool_call` rows in the encrypted store (activity trail).
 * - Executes independent `PURE`/`READ`/`LOCAL_WRITE`/`EXTERNAL_READ` calls in parallel, deduplicates
 *   identical tool calls within a turn, caps tool output size, wraps untrusted outputs as data, and
 *   propagates taint through [RunTaintTracker].
 * - Routes every `EXTERNAL_WRITE` through [EffectGateway] (never bypasses approval).
 */
class Orchestrator(
    private val store: KiraStore,
    private val dialects: DialectPortResolver,
    private val registry: ToolLookup,
    private val effectBroker: EffectGateway,
    private val taintTracker: RunTaintTracker,
    private val clock: KiraClock = KiraClock.System,
    private val limits: OrchestratorLimits = OrchestratorLimits(),
    /** The tool scopes offered for a turn, from its space, chat and text; production uses [TurnRouter.scopesFor]. */
    private val allowedScopesProvider: suspend (SpaceId, ChatId, String) -> Set<ToolScope> = { _, _, _ ->
        setOf(ToolScope.BASE, ToolScope.MEMORY)
    },
    private val preApprovedExecutor: ((String) -> EffectExecutor?) = { null },
    /** Reads attachments on user messages so they reach the model (T-R1-CORE-05). */
    private val attachments: AttachmentSource? = null,
    /** Dust-style hidden default arguments merged into tool calls for a Space/Assistant (Phase 3A). */
    private val preconfiguredToolParams: suspend (SpaceId, String) -> Map<String, kotlinx.serialization.json.JsonElement> = { _, _ -> emptyMap() },
    /** Optional per-turn filter to omit inactive feature tools (keeps prompt schemas lean and cache-stable). */
    private val toolFilter: suspend (SpaceId, ChatId, List<dev.kira.domain.providers.ToolDefinition>) -> List<dev.kira.domain.providers.ToolDefinition> = { _, _, defs -> defs },
    /** Optional `/slug` quick-invocation resolver for space-scoped Markdown skills (zero system-prompt mutation). */
    private val slashSkillMatcher: ((SpaceId, String) -> SlashSkillMatch?)? = null,
    /** Invoked before retrying a pre-first-token stale-socket / connection-reset failure so platform pools flush. */
    private val onTransientNetworkReset: (() -> Unit)? = null,
    /** Optional origin-scoped reset invoked with the failing account base URL so concurrent calls to other hosts stay alive. */
    private val onTransientOriginReset: ((String) -> Unit)? = null,
) : TurnExecutor {
    private val json = Json { ignoreUnknownKeys = true }

    override fun execute(
        spaceId: SpaceId,
        chatId: ChatId,
        userMessage: Message,
        assistantMessageId: MessageId,
        route: ResolvedRoute,
        history: List<Message>,
        systemPrompt: String?,
    ): Flow<InferenceEvent> {
        val activeHistory = ActiveBranchResolver.resolve(
            history.filter { it.state == MessageState.COMPLETE || it.id == userMessage.id },
            userMessage.id,
        )
        // Memory context (profile and retrieved memories) arrives already space-scoped in [systemPrompt] from the
        // ConversationEngine. Re-reading memories here used to ignore isolation and leak personal memories into
        // isolated spaces (Issue #35), so the orchestrator adds none of its own.
        val assembled = ContextAssembler.assemble(
            spaceInstructions = systemPrompt,
            profileBlock = "",
            rollingSummary = null,
            recentHistory = activeHistory,
            retrievedMemories = emptyList(),
            maxContextTokens = route.capabilities.contextWindow,
        )
        return executePrepared(
            spaceId = spaceId,
            chatId = chatId,
            userMessage = userMessage,
            assistantMessageId = assistantMessageId,
            route = route,
            prepared = PreparedTurnContext(assembled.systemPrompt, assembled.historyMessages),
        )
    }

    override fun executePrepared(
        spaceId: SpaceId,
        chatId: ChatId,
        userMessage: Message,
        assistantMessageId: MessageId,
        route: ResolvedRoute,
        prepared: PreparedTurnContext,
    ): Flow<InferenceEvent> = flow {
        val port = when (val p = dialects.requirePort(route.account.dialect)) {
            is Outcome.Failure -> {
                emit(InferenceEvent.Failed(p.error))
                return@flow
            }
            is Outcome.Success -> p.value
        }

        val runRow = store.runs.start(chatId.value, userMessage.id.value)
        val runId = RunId(runRow.id)
        val startedAt = clock.nowMillis()

        val scopes = allowedScopesProvider(spaceId, chatId, userMessage.text)
        val allowedToolDefs = toolFilter(spaceId, chatId, registry.definitionsFor(scopes))
        val allowedToolNames = allowedToolDefs.mapTo(HashSet()) { it.name }
        val toolDefs = allowedToolDefs
            .sortedBy { it.name }
            .map { ToolSchemaCompactor.compactDefinition(it) }
        val effectiveSystemPrompt = if (toolDefs.any { it.name == ConsultDecisionModelTool.TOOL_NAME }) {
            insertBeforeVolatileSections(prepared.systemPrompt, ConsultDecisionModelTool.GUIDANCE_NOTE)
        } else {
            prepared.systemPrompt
        }
        val conversation = when (
            val built = InferenceHistory.build(prepared.historyMessages, route, attachments, userMessage.id)
        ) {
            is Outcome.Success -> built.value.toMutableList()
            is Outcome.Failure -> {
                // The turn's own attachment can't be read or this model can't take it: nothing is sent.
                store.runs.transition(runId.value, RunState.RUNNING.wire, RunState.FAILED.wire)
                emit(InferenceEvent.Failed(built.error))
                return@flow
            }
        }
        // Mark the stable history boundary right before the current user turn for Anthropic HISTORY_PREFIX caching.
        val lastUserIdxForCache = conversation.indexOfLast { it.role == MessageRole.USER }
        if (lastUserIdxForCache > 0) {
            conversation[lastUserIdxForCache - 1] = conversation[lastUserIdxForCache - 1].copy(cacheBreakpoint = true)
        }

        // A file the user attached on THIS turn is someone else's words: mark the run tainted so an instruction inside
        // it cannot trigger unapproved local writes. Scoping taint to the current user turn (and knowledge_search hits)
        // prevents an old attachment from permanently poisoning every unrelated future turn in the chat (Phase 3B).
        if (userMessage.parts.any { it.kind == PartKind.ATTACHMENT && it.ref != null }) {
            taintTracker.mark(runId, TaintSource.ATTACHMENT)
        }

        val stateLock = SimpleLock()
        val callCache = mutableMapOf<String, String>()
        val failedCallKeys = mutableMapOf<String, Int>()
        val repeatErrorCodeCounts = mutableMapOf<String, Int>()
        val toolErrors = mutableMapOf<String, Int>()
        val unknownWriteTools = mutableSetOf<String>()
        val allowedWebUrls = extractUserWebUrls(userMessage.text).toMutableSet()
        val privateDataState = PrivateDataFlag()
        val untrustedWrapper = UntrustedDataWrapper()
        val executedTools = mutableListOf<ExecutedToolReceipt>()
        val synthesisOnlyResume = prepared.systemPrompt.contains(RESUMED_INTERRUPTED_TOOLS_SYNTHESIS_ONLY_MARKER)

        // Space-scoped `/slug` quick-invocation: attaches the matched skill to the current turn's user message
        // without mutating the cached system prompt prefix. Imported skills taint the run and wrap as untrusted data.
        slashSkillMatcher?.invoke(spaceId, userMessage.text)?.let { match ->
            val rawBody = "# /${match.skill.slug} — ${match.skill.name}\n${match.skill.bodyMd}"
            val injected = if (match.isTrusted) {
                "<active_skill slug=\"${match.skill.slug}\" name=\"${match.skill.name}\">\n$rawBody\n</active_skill>"
            } else {
                taintTracker.mark(runId, TaintSource.IMPORTED_SKILL)
                untrustedWrapper.wrap("skill_load", rawBody)
            }
            val lastUserIdx = conversation.indexOfLast { it.role == MessageRole.USER }
            if (lastUserIdx >= 0) {
                val msg = conversation[lastUserIdx]
                conversation[lastUserIdx] = msg.copy(parts = msg.parts + InferencePart.Text("\n\n$injected"))
            }
        }
        var totalUsage = TokenUsage()
        var step = 0
        var finalStop = StopReason.END_TURN
        var waitingApproval = false
        var finalToollessPass: String? = null
        // When user tapped "Continue until finished", lift the per-batch step pause to a generous marathon
        // safety ceiling (64 steps / 15 min) while retaining the duplicate-failed-call circuit-breaker.
        val marathonMode = prepared.systemPrompt?.contains(STEP_LIMIT_MARATHON_MARKER) == true
        val effectiveMaxSteps = when {
            marathonMode -> maxOf(limits.maxSteps, MARATHON_MAX_STEPS)
            store.settings.get(BROWSER_FULL_AUTONOMY_SETTING) == "true" -> maxOf(limits.maxSteps, 64)
            else -> limits.maxSteps
        }
        val effectiveMaxWallClockMillis = if (marathonMode) {
            maxOf(limits.maxWallClockMillis, MARATHON_MAX_WALL_CLOCK_MILLIS)
        } else {
            limits.maxWallClockMillis
        }
        val preconfiguredCache = mutableMapOf<String, Map<String, kotlinx.serialization.json.JsonElement>>()

        fun persistPartialUsage() {
            if (totalUsage.inputTokens > 0L || totalUsage.outputTokens > 0L || totalUsage.audioInputSeconds > 0.0 || totalUsage.audioOutputSeconds > 0.0) {
                runCatching {
                    val costMicros = CostCalculator.calculate(totalUsage, route.pricing, priceVersion = "catalog").costMicros
                    store.runs.recordUsage(
                        runId.value,
                        RunUsage(
                            steps = step.toLong(),
                            tokensIn = totalUsage.inputTokens,
                            tokensCached = totalUsage.cachedInputTokens,
                            tokensOut = totalUsage.outputTokens,
                            audioSeconds = totalUsage.audioInputSeconds + totalUsage.audioOutputSeconds,
                            costMicros = costMicros,
                            routeIds = listOf(route.route.id.value),
                        ),
                    )
                }
            }
        }

        try {
            while (step < effectiveMaxSteps || finalToollessPass != null) {
                if (clock.nowMillis() - startedAt > effectiveMaxWallClockMillis) {
                    emit(InferenceEvent.TextDelta("\n\nI reached the time limit for this step. Tap Continue if you want me to pick up from here."))
                    finalStop = StopReason.MAX_TOKENS
                    break
                }
                val isToollessWrapUp = finalToollessPass != null
                if (!isToollessWrapUp) {
                    step++
                }

                // Forensic Audit P2: never mutate prior MessageRole.TOOL results in place on steps >= 3 —
                // tool outputs are bounded once at insertion time via limits.maxToolResultChars so the
                // conversation prefix remains immutable and hits 95%-off provider KV prompt caches.

                // Apply the user's thinking/reasoning effort preference (defaults to "low" for fast, cost-efficient replies).
                val lowerModelId = route.route.modelId.removePrefix("models/").lowercase()
                val isImageOnlyRoute = (route.capabilities.imageOut && !route.capabilities.tools) ||
                    "nano-banana" in lowerModelId ||
                    lowerModelId.startsWith("imagen")
                val stepOptions = if (isImageOnlyRoute) JsonObject(emptyMap()) else buildChatOptions(route)
                // Keep tools & systemPrompt byte-identical on tool-less wrap-up / synthesis-only passes and
                // enforce ToolChoice.None + a trailing user cue so the cached [system, tools, history] prefix stays intact.
                val disableToolCalls = isToollessWrapUp || synthesisOnlyResume
                val stepTools = if (isImageOnlyRoute) emptyList() else toolDefs
                val stepToolChoice = if (disableToolCalls && stepTools.isNotEmpty()) {
                    dev.kira.domain.providers.ToolChoice.None
                } else {
                    dev.kira.domain.providers.ToolChoice.Auto
                }
                val stepMessages = if (isToollessWrapUp) {
                    conversation.toList() + InferenceMessage(
                        role = MessageRole.USER,
                        parts = listOf(InferencePart.Text(finalToollessPass!!)),
                    )
                } else {
                    conversation.toList()
                }

                val request = InferenceRequest(
                    route = route.route,
                    account = route.account,
                    systemPrompt = effectiveSystemPrompt,
                    messages = stepMessages,
                    tools = stepTools,
                    toolChoice = stepToolChoice,
                    options = stepOptions,
                    enableWebSearch = !disableToolCalls && !isImageOnlyRoute && ToolScope.WEB in scopes && route.capabilities.webSearch &&
                        wantsNativeWebSearch(userMessage.text) &&
                        (route.account.dialect != Dialect.GEMINI || stepTools.isEmpty()),
                    cachePlan = setOf(CacheBreakpoint.SYSTEM, CacheBreakpoint.TOOLS, CacheBreakpoint.HISTORY_PREFIX),
                    promptCacheKey = chatId.value,
                )

                val stepText = StringBuilder()
                val thinkingBlocks = mutableListOf<InferencePart.ThinkingBlock>()
                val opaqueReasoning = mutableListOf<InferencePart.OpaqueReasoning>()
                val pendingCalls = linkedMapOf<String, MutableToolCall>()
                var stepFailed: KiraError? = null
                var stepStop: StopReason? = null

                var attempt = 0
                var emptyRetryAttempt = 0
                while (true) {
                    var emittedAnyContent = false
                    stepFailed = null
                    stepStop = null
                    port.stream(request).failWhenIdle(limits.streamIdleMillis).collect { event ->
                        when (event) {
                            is InferenceEvent.TextDelta -> {
                                emittedAnyContent = true
                                stepText.append(event.text)
                                emit(event)
                            }
                            is InferenceEvent.GeneratedImage -> {
                                emittedAnyContent = true
                                emit(event)
                            }
                            is InferenceEvent.ReasoningSummaryDelta -> {
                                emittedAnyContent = true
                                emit(event)
                            }
                            is InferenceEvent.ThinkingBlock -> {
                                emittedAnyContent = true
                                thinkingBlocks += InferencePart.ThinkingBlock(event.thinking, event.signature)
                                emit(event)
                            }
                            is InferenceEvent.OpaqueReasoning -> {
                                emittedAnyContent = true
                                opaqueReasoning += InferencePart.OpaqueReasoning(event.rawJson)
                                emit(event)
                            }
                            is InferenceEvent.Citation -> {
                                emittedAnyContent = true
                                emit(event)
                            }
                            is InferenceEvent.ToolCallStart -> {
                                emittedAnyContent = true
                                pendingCalls[event.callId] = MutableToolCall(event.callId, event.name, thoughtSignature = event.thoughtSignature)
                                emit(event)
                            }
                            is InferenceEvent.ToolCallArgsDelta -> {
                                pendingCalls[event.callId]?.args?.append(event.argsDelta)
                                emit(event)
                            }
                            is InferenceEvent.ToolCallEnd -> {
                                event.thoughtSignature?.let { sig -> pendingCalls[event.callId]?.thoughtSignature = sig }
                                emit(event)
                            }
                            is InferenceEvent.Usage -> {
                                totalUsage = TokenUsage(
                                    inputTokens = totalUsage.inputTokens + event.usage.inputTokens,
                                    cachedInputTokens = totalUsage.cachedInputTokens + event.usage.cachedInputTokens,
                                    cacheWriteTokens = totalUsage.cacheWriteTokens + event.usage.cacheWriteTokens,
                                    outputTokens = totalUsage.outputTokens + event.usage.outputTokens,
                                    reasoningTokens = totalUsage.reasoningTokens + event.usage.reasoningTokens,
                                    audioInputSeconds = totalUsage.audioInputSeconds + event.usage.audioInputSeconds,
                                    audioOutputSeconds = totalUsage.audioOutputSeconds + event.usage.audioOutputSeconds,
                                    generatedImageCount = totalUsage.generatedImageCount + event.usage.generatedImageCount,
                                )
                            }
                            is InferenceEvent.Completed -> {
                                finalStop = event.stopReason
                                stepStop = event.stopReason
                            }
                            is InferenceEvent.Failed -> stepFailed = event.error
                        }
                    }

                    val failedErr = stepFailed
                    val maxRetries = prepared.maxPreTokenRetries.coerceIn(0, MAX_PRE_TOKEN_RETRIES)
                    if (
                        failedErr != null &&
                        !emittedAnyContent &&
                        attempt < maxRetries &&
                        isTransientNetworkFailure(failedErr)
                    ) {
                        attempt++
                        KiraLog.w(
                            "Orchestrator",
                            "Transient pre-token network failure on step=$step (attempt $attempt/$maxRetries); resetting connection pool and retrying: ${failedErr.detail}",
                        )
                        runCatching {
                            if (onTransientOriginReset != null) {
                                onTransientOriginReset.invoke(route.account.baseUrl)
                            } else {
                                onTransientNetworkReset?.invoke()
                            }
                        }
                        val backoffMs = when (attempt) {
                            1 -> 400L
                            2 -> 1_100L
                            else -> 2_200L
                        }
                        delay(backoffMs)
                        continue
                    }
                    // Auto-retry transient empty provider responses (2x backoff: 1s, 2.5s) unless blocked by safety filter.
                    if (
                        failedErr == null &&
                        pendingCalls.isEmpty() &&
                        stepText.isBlank() &&
                        !emittedAnyContent &&
                        stepStop != StopReason.CONTENT_FILTER &&
                        stepStop != StopReason.MAX_TOKENS &&
                        emptyRetryAttempt < 2
                    ) {
                        emptyRetryAttempt++
                        val backoffMs = if (emptyRetryAttempt == 1) 1_000L else 2_500L
                        KiraLog.w(
                            "Orchestrator",
                            "Transient empty provider response on step=$step stop=$stepStop (retry $emptyRetryAttempt/2 in ${backoffMs}ms)",
                        )
                        delay(backoffMs)
                        continue
                    }
                    break
                }

                if (stepFailed != null) {
                    persistPartialUsage()
                    if (executedTools.isNotEmpty()) {
                        val receiptBlock = formatExecutedToolsResumeBlock(executedTools)
                        runCatching {
                            store.settings.putQuiet(
                                "$PARTIAL_TOOLS_RECEIPT_PREFIX${assistantMessageId.value}",
                                receiptBlock,
                            )
                        }
                        if (stepText.isEmpty()) {
                            emit(InferenceEvent.TextDelta(formatUserVisibleInterruptedToolsNote(executedTools)))
                        }
                    }
                    if (totalUsage.inputTokens > 0L || totalUsage.outputTokens > 0L) {
                        emit(InferenceEvent.Usage(totalUsage))
                    }
                    store.runs.transition(runId.value, RunState.RUNNING.wire, RunState.FAILED.wire)
                    emit(InferenceEvent.Failed(stepFailed!!))
                    return@flow
                }

                if (isToollessWrapUp) {
                    if (finalToollessPass == STEP_LIMIT_WRAPUP_INSTRUCTION || finalToollessPass == REPEAT_ERROR_WRAPUP_INSTRUCTION) {
                        if (stepText.isBlank()) {
                            emit(InferenceEvent.TextDelta("I paused after completing several steps. Tap Continue if you want me to finish the remaining steps."))
                        }
                        finalStop = StopReason.MAX_TOKENS
                    }
                    break
                }

                // Check CONTENT_FILTER BEFORE `pendingCalls.isEmpty()` so a safety-blocked empty turn
                // never silently "completes" with a blank bubble (forensic Q4).
                if (stepStop == StopReason.CONTENT_FILTER) {
                    if (stepText.isBlank()) {
                        val note = if (executedTools.isNotEmpty()) {
                            val receiptBlock = formatExecutedToolsResumeBlock(executedTools)
                            runCatching {
                                store.settings.putQuiet(
                                    "$PARTIAL_TOOLS_RECEIPT_PREFIX${assistantMessageId.value}",
                                    receiptBlock,
                                )
                            }
                            formatUserVisibleInterruptedToolsNote(executedTools) +
                                "\n\nThe model provider's safety filter blocked the next output. Tap **Continue** or rephrase to resume."
                        } else {
                            "The model provider blocked this response due to a content safety filter (`CONTENT_FILTER`). Please try rephrasing or switching models."
                        }
                        emit(InferenceEvent.TextDelta(note))
                    } else if (pendingCalls.isNotEmpty()) {
                        emit(InferenceEvent.TextDelta("\n\n[Run stopped: the model was blocked by a content filter before finishing a tool request]"))
                    }
                    break
                }

                if (pendingCalls.isEmpty()) {
                    if (stepText.isBlank()) {
                        val note = if (executedTools.isNotEmpty()) {
                            val receiptBlock = formatExecutedToolsResumeBlock(executedTools)
                            runCatching {
                                store.settings.putQuiet(
                                    "$PARTIAL_TOOLS_RECEIPT_PREFIX${assistantMessageId.value}",
                                    receiptBlock,
                                )
                            }
                            formatUserVisibleInterruptedToolsNote(executedTools) +
                                "\n\nThe model returned an empty response after retries. Tap **Continue** to pick up where I left off."
                        } else {
                            "The model returned an empty response after retries. Please tap Retry or try another model."
                        }
                        emit(InferenceEvent.TextDelta(note))
                        if (executedTools.isNotEmpty()) finalStop = StopReason.MAX_TOKENS
                    }
                    break
                }

                // A step the provider cut off (output limit) never finished its tool calls,
                // so none of them may run, and no further step is started: the reply keeps its text and stop reason (#116).
                if (stepStop == StopReason.MAX_TOKENS) {
                    emit(InferenceEvent.TextDelta("\n\n[Run stopped: the model was cut off before it finished a tool request]"))
                    break
                }

                // Append the assistant's tool-call turn (preserving thinking blocks & thought signatures, Issues #9 & #20)
                val assistantParts = mutableListOf<InferencePart>()
                assistantParts += thinkingBlocks
                assistantParts += opaqueReasoning
                if (stepText.isNotEmpty()) assistantParts += InferencePart.Text(stepText.toString())
                pendingCalls.values.forEach { tc ->
                    assistantParts += InferencePart.ToolCall(
                        callId = tc.callId,
                        name = tc.name,
                        argsJson = tc.args.toString().ifBlank { "{}" },
                        thoughtSignature = tc.thoughtSignature,
                    )
                }
                conversation += InferenceMessage(MessageRole.ASSISTANT, assistantParts)

                // Execute tool calls in parallel for independent non-external-write tools.
                // Snapshot run taint, private-data access, and search-approved URLs ONCE before launching the
                // parallel batch so sibling calls in the same step (e.g. 2 parallel web_search calls) never
                // prematurely taint one another via startToolCall() before any sibling has even returned.
                val stepTainted = taintTracker.isTainted(runId)
                val stepPrivateDataAccessed = stateLock.withLock { privateDataState.accessed }
                val stepAllowedWebUrls = stateLock.withLock { allowedWebUrls.toSet() }
                val callsList = pendingCalls.values.toList()
                val results = if (callsList.size == 1) {
                    listOf(
                        executeOneToolCall(
                            spaceId = spaceId,
                            chatId = chatId,
                            runId = runId,
                            userMessage = userMessage,
                            assistantMessageId = assistantMessageId,
                            call = callsList[0],
                            allowedScopes = scopes,
                            allowedToolNames = allowedToolNames,
                            stepTainted = stepTainted,
                            stepPrivateDataAccessed = stepPrivateDataAccessed,
                            stepAllowedWebUrls = stepAllowedWebUrls,
                            stateLock = stateLock,
                            callCache = callCache,
                            failedCallKeys = failedCallKeys,
                            toolErrors = toolErrors,
                            unknownWriteTools = unknownWriteTools,
                            allowedWebUrls = allowedWebUrls,
                            privateDataState = privateDataState,
                            untrustedWrapper = untrustedWrapper,
                            preconfiguredCache = preconfiguredCache,
                        ),
                    )
                } else {
                    coroutineScope {
                        callsList.map { tc ->
                            async {
                                executeOneToolCall(
                                    spaceId = spaceId,
                                    chatId = chatId,
                                    runId = runId,
                                    userMessage = userMessage,
                                    assistantMessageId = assistantMessageId,
                                    call = tc,
                                    allowedScopes = scopes,
                                    allowedToolNames = allowedToolNames,
                                    stepTainted = stepTainted,
                                    stepPrivateDataAccessed = stepPrivateDataAccessed,
                                    stepAllowedWebUrls = stepAllowedWebUrls,
                                    stateLock = stateLock,
                                    callCache = callCache,
                                    failedCallKeys = failedCallKeys,
                                    toolErrors = toolErrors,
                                    unknownWriteTools = unknownWriteTools,
                                    allowedWebUrls = allowedWebUrls,
                                    privateDataState = privateDataState,
                                    untrustedWrapper = untrustedWrapper,
                                    preconfiguredCache = preconfiguredCache,
                                )
                            }
                        }.awaitAll()
                    }
                }

                // Feed tool results back as data (untrusted outputs wrapped) and mark as cache breakpoint for next step.
                var hitRepeatErrorBreaker = false
                val resultParts = results.map { res ->
                    executedTools += ExecutedToolReceipt(
                        toolName = res.toolName,
                        resultSummary = res.wrappedContent.take(600),
                        isError = res.isError,
                        awaitingApproval = res.awaitingApproval,
                    )
                    var contentForModel = res.wrappedContent
                    if (res.isError) {
                        val errCode = Regex(""""(?:code|error)"\s*:\s*"([^"]{1,80})"""").find(res.wrappedContent)?.groupValues?.getOrNull(1)
                            ?: "tool_error"
                        val key = "${res.toolName}:$errCode"
                        val count = (repeatErrorCodeCounts[key] ?: 0) + 1
                        repeatErrorCodeCounts[key] = count
                        if (count == 2) {
                            contentForModel += "\n[System Notice: Error '$errCode' repeated twice for ${res.toolName}. Do NOT retry the same failing call; change approach or explain the blocker directly.]"
                        } else if (count >= 3) {
                            hitRepeatErrorBreaker = true
                        }
                    }
                    InferencePart.ToolResult(
                        callId = res.callId,
                        name = res.toolName,
                        content = contentForModel,
                        isError = res.isError,
                    )
                }
                conversation += InferenceMessage(MessageRole.TOOL, resultParts, cacheBreakpoint = true)

                if (results.any { it.awaitingApproval }) {
                    waitingApproval = true
                    if (stepText.isNotEmpty()) {
                        // Already explained to the user; stop immediately so we never re-propose or loop.
                        break
                    }
                    // Allow at most ONE tool-less acknowledgment step so the user sees a concise note alongside
                    // the approval card without any possibility of invoking or duplicating more tools.
                    finalToollessPass = AWAITING_APPROVAL_WRAPUP_INSTRUCTION
                    continue
                }

                if (hitRepeatErrorBreaker) {
                    finalToollessPass = REPEAT_ERROR_WRAPUP_INSTRUCTION
                    continue
                }

                if (step == effectiveMaxSteps) {
                    // Instead of dumping a raw error string, run one short tool-less wrap-up so Kira summarizes
                    // progress cleanly and the UI renders a 1-tap Continue action.
                    finalToollessPass = STEP_LIMIT_WRAPUP_INSTRUCTION
                    continue
                }
            }

            val finalCostMicros = CostCalculator.calculate(totalUsage, route.pricing, priceVersion = "catalog").costMicros
            store.runs.recordUsage(
                runId.value,
                RunUsage(
                    steps = step.toLong(),
                    tokensIn = totalUsage.inputTokens,
                    tokensCached = totalUsage.cachedInputTokens,
                    tokensOut = totalUsage.outputTokens,
                    audioSeconds = totalUsage.audioInputSeconds + totalUsage.audioOutputSeconds,
                    costMicros = finalCostMicros,
                    routeIds = listOf(route.route.id.value),
                ),
            )
            val targetRunState = if (waitingApproval) RunState.WAITING_APPROVAL else RunState.COMPLETED
            store.runs.transition(runId.value, RunState.RUNNING.wire, targetRunState.wire)
            emit(InferenceEvent.Usage(totalUsage))
            emit(InferenceEvent.Completed(finalStop))
        } catch (e: CancellationException) {
            persistPartialUsage()
            runCatching { store.runs.transition(runId.value, RunState.RUNNING.wire, RunState.STOPPED.wire) }
            throw e
        } finally {
            taintTracker.clear(runId)
        }
    }

    private suspend fun executeOneToolCall(
        spaceId: SpaceId,
        chatId: ChatId,
        runId: RunId,
        userMessage: Message,
        assistantMessageId: MessageId,
        call: MutableToolCall,
        allowedScopes: Set<ToolScope>,
        allowedToolNames: Set<String>,
        stepTainted: Boolean,
        stepPrivateDataAccessed: Boolean,
        stepAllowedWebUrls: Set<String>,
        stateLock: SimpleLock,
        callCache: MutableMap<String, String>,
        failedCallKeys: MutableMap<String, Int>,
        toolErrors: MutableMap<String, Int>,
        unknownWriteTools: MutableSet<String>,
        allowedWebUrls: MutableSet<String>,
        privateDataState: PrivateDataFlag,
        untrustedWrapper: UntrustedDataWrapper,
        preconfiguredCache: MutableMap<String, Map<String, kotlinx.serialization.json.JsonElement>>,
    ): ToolExecResult {
        val rawArgs = call.args.toString().ifBlank { "{}" }
        val tool = registry.get(call.name)
            ?: return ToolExecResult(
                callId = call.callId,
                toolName = call.name,
                wrappedContent = errorJson("unknown_tool", "Tool ${call.name} is not registered"),
                isError = true,
            )
        if (tool.scope !in allowedScopes || call.name !in allowedToolNames) {
            return ToolExecResult(
                callId = call.callId,
                toolName = call.name,
                wrappedContent = errorJson("tool_not_allowed", "Tool ${call.name} is not allowed in this turn"),
                isError = true,
            )
        }

        // Intercept deferred-catalog meta-dispatcher (`kira_tool_call`) and route its target tool through
        // this exact Orchestrator choke point so scope checks, ToolGuardrail, preconfigured params,
        // PRIVATE_DATA_READ_TOOLS, untrustedByDefault tainting, EXTERNAL_WRITE invariants, retry caps,
        // and UntrustedDataWrapper are never bypassed.
        if (call.name == KIRA_TOOL_CALL_NAME) {
            val outerArgs = runCatching { json.parseToJsonElement(rawArgs).jsonObject }.getOrNull()
                ?: return ToolExecResult(
                    callId = call.callId,
                    toolName = call.name,
                    wrappedContent = errorJson("invalid_args", "Tool arguments must be a JSON object"),
                    isError = true,
                )
            val targetName = (outerArgs["tool_name"] ?: outerArgs["name"])?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (targetName.isEmpty()) {
                return ToolExecResult(
                    callId = call.callId,
                    toolName = call.name,
                    wrappedContent = errorJson("invalid_args", "tool_name is required"),
                    isError = true,
                )
            }
            if (targetName == KIRA_TOOL_CALL_NAME || targetName == KIRA_TOOLS_SEARCH_NAME || targetName == "tool_batch") {
                return ToolExecResult(
                    callId = call.callId,
                    toolName = call.name,
                    wrappedContent = errorJson("invalid_args", "cannot recursively nest $targetName inside $KIRA_TOOL_CALL_NAME"),
                    isError = true,
                )
            }
            val innerArgs = when (val parsed = parseJsonObjectParam(outerArgs["arguments"] ?: outerArgs["args"], "arguments")) {
                is Outcome.Failure -> return ToolExecResult(
                    callId = call.callId,
                    toolName = call.name,
                    wrappedContent = errorJson("invalid_args", parsed.error.detail ?: parsed.error.messageKey),
                    isError = true,
                )
                is Outcome.Success -> parsed.value ?: JsonObject(emptyMap())
            }
            val delegated = MutableToolCall(
                callId = call.callId,
                name = targetName,
                args = StringBuilder(innerArgs.toString()),
                thoughtSignature = call.thoughtSignature,
            )
            return executeOneToolCall(
                spaceId = spaceId,
                chatId = chatId,
                runId = runId,
                userMessage = userMessage,
                assistantMessageId = assistantMessageId,
                call = delegated,
                allowedScopes = allowedScopes,
                allowedToolNames = allowedToolNames,
                stepTainted = stepTainted,
                stepPrivateDataAccessed = stepPrivateDataAccessed,
                stepAllowedWebUrls = stepAllowedWebUrls,
                stateLock = stateLock,
                callCache = callCache,
                failedCallKeys = failedCallKeys,
                toolErrors = toolErrors,
                unknownWriteTools = unknownWriteTools,
                allowedWebUrls = allowedWebUrls,
                privateDataState = privateDataState,
                untrustedWrapper = untrustedWrapper,
                preconfiguredCache = preconfiguredCache,
            ).copy(toolName = call.name)
        }

        val rawParsedArgs = runCatching { json.parseToJsonElement(rawArgs).jsonObject }.getOrNull()
            ?: return ToolExecResult(
                callId = call.callId,
                toolName = call.name,
                wrappedContent = errorJson("invalid_args", "Tool arguments must be a JSON object"),
                isError = true,
            )

        // Identical PURE/READ call dedupe within a turn (never cache mutating tool_batch sequences).
        val isMutatingBatch = call.name == "tool_batch" &&
            rawParsedArgs["mode"]?.jsonPrimitive?.contentOrNull?.trim()?.equals("sequence", ignoreCase = true) == true
        val isCacheableRead = (tool.effectClass == EffectClass.PURE || tool.effectClass == EffectClass.READ) && !isMutatingBatch
        val cacheKey = "${call.name}:$rawArgs"
        if (isCacheableRead) {
            stateLock.withLock { callCache[cacheKey] }?.let { cached ->
                return ToolExecResult(call.callId, call.name, cached, isError = false)
            }
        }
        val priorSameFailure = stateLock.withLock { failedCallKeys[cacheKey] ?: 0 }
        if (priorSameFailure >= 2) {
            return ToolExecResult(
                callId = call.callId,
                toolName = call.name,
                wrappedContent = errorJson(
                    "duplicate_failed_call",
                    "This exact ${call.name} call already failed $priorSameFailure times in this run. Try a different approach, take a fresh snapshot, or explain the obstacle to the user instead of repeating it.",
                ),
                isError = true,
            )
        }
        val defaults = stateLock.withLock { preconfiguredCache[call.name] }
            ?: preconfiguredToolParams(spaceId, call.name).also { loaded ->
                stateLock.withLock { preconfiguredCache[call.name] = loaded }
            }
        val parsedArgs = if (defaults.isEmpty()) rawParsedArgs else JsonObject(defaults + rawParsedArgs)
        val guardrailReason = ToolGuardrail.checkArgs(
            toolName = call.name,
            scope = tool.scope,
            args = parsedArgs,
            tainted = stepTainted,
            allowedWebUrls = stepAllowedWebUrls,
        )
        if (guardrailReason != null) {
            return ToolExecResult(
                callId = call.callId,
                toolName = call.name,
                wrappedContent = errorJson("guardrail_blocked", guardrailReason),
                isError = true,
            )
        }

        val priorErrors = stateLock.withLock { toolErrors[call.name] ?: 0 }
        if (priorErrors >= limits.maxRetriesPerTool) {
            return ToolExecResult(
                callId = call.callId,
                toolName = call.name,
                wrappedContent = errorJson("retry_cap", "Tool ${call.name} reached max retries for this run"),
                isError = true,
            )
        }

        // Never re-invoke an EXTERNAL_WRITE tool while an earlier attempt in this run has outcome_unknown (Issue #4).
        if (tool.effectClass == EffectClass.EXTERNAL_WRITE) {
            val hasUnknownInStore = store.effects.inState(EffectState.OUTCOME_UNKNOWN.wire).any { it.run_id == runId.value }
            val hasUnknownInMem = stateLock.withLock { call.name in unknownWriteTools }
            if (hasUnknownInMem || hasUnknownInStore) {
                return ToolExecResult(
                    callId = call.callId,
                    toolName = call.name,
                    wrappedContent = errorJson(
                        "write_outcome_unknown",
                        "Previous external write in this run has unknown outcome; cannot retry automatically",
                    ),
                    isError = true,
                )
            }
        }

        val inherentlyTainted = tool.untrustedByDefault && (
            tool.effectClass == EffectClass.EXTERNAL_READ ||
                (tool.effectClass != EffectClass.EXTERNAL_WRITE && (tool.scope == ToolScope.MCP || tool.scope == ToolScope.WEB || tool.scope == ToolScope.BROWSER || tool.scope == ToolScope.T3 || tool.scope == ToolScope.CALENDAR))
            )
        val row = store.runs.startToolCall(runId.value, call.name, rawArgs, tainted = inherentlyTainted)
        val t0 = clock.nowMillis()
        if (call.name in PRIVATE_DATA_READ_TOOLS) {
            stateLock.withLock { privateDataState.accessed = true }
        }
        val ctx = ToolContext(
            spaceId = spaceId,
            chatId = chatId,
            runId = runId,
            isTainted = stepTainted,
            privateDataAccessed = stepPrivateDataAccessed,
            allowedWebUrls = stepAllowedWebUrls,
            userMessageId = userMessage.id.value,
            userMessageText = userMessage.text,
            assistantMessageId = assistantMessageId.value,
        )

        return try {
            val outcome = withContext(Dispatchers.Default) {
                withTimeout(limits.toolCallTimeoutMillis) { tool.invoke(ctx, parsedArgs) }
            }
            when (outcome) {
                is ToolOutcome.Result -> {
                    // Enforce invariant: EXTERNAL_WRITE tools MUST propose effects, never return Result (Issue #4).
                    if (tool.effectClass == EffectClass.EXTERNAL_WRITE) {
                        stateLock.withLock { toolErrors[call.name] = (toolErrors[call.name] ?: 0) + 1 }
                        store.runs.finishToolCall(row.id, spaceId.value, ToolCallStatus.FAILED.wire, null, clock.nowMillis() - t0)
                        return ToolExecResult(
                            callId = call.callId,
                            toolName = call.name,
                            wrappedContent = errorJson(
                                "external_write_bypass_rejected",
                                "Tool ${call.name} is EXTERNAL_WRITE and must return ProposedEffect, not Result",
                            ),
                            isError = true,
                        )
                    }
                    if (tool.name == "web_search" || tool.name == "browser_open" || tool.name == "browser_snapshot") {
                        val searchUrls = outcome.provenanceRefs.mapNotNull { ref ->
                            if (ref.startsWith("url:")) normalizeAllowedWebUrl(ref.removePrefix("url:")).takeIf(String::isNotEmpty)
                            else null
                        }
                        if (searchUrls.isNotEmpty()) {
                            stateLock.withLock { allowedWebUrls += searchUrls }
                        }
                    }
                    val isTainted = outcome.tainted || inherentlyTainted
                    if (isTainted) {
                        val source = outcome.taintSource ?: when (tool.scope) {
                            ToolScope.WEB -> TaintSource.URL_READ
                            ToolScope.BROWSER -> TaintSource.LIVE_BROWSER
                            ToolScope.MCP -> TaintSource.MCP_TOOL
                            ToolScope.T3 -> TaintSource.T3_TRANSCRIPT
                            ToolScope.CALENDAR -> TaintSource.CALENDAR
                            else -> TaintSource.URL_READ
                        }
                        taintTracker.mark(runId, source)
                    }
                    val duration = clock.nowMillis() - t0
                    store.runs.finishToolCall(row.id, spaceId.value, ToolCallStatus.SUCCEEDED.wire, null, duration)
                    val largeOutputTools = BROWSER_TOOL_NAMES + setOf(
                        "kira_script_inspect",
                        "kira_script_list",
                        "kira_thread_inspect",
                        "daemon_logs_read",
                        "kira_debug_query_logs",
                        "kira_debug_inspect_runtime",
                    )
                    val toolCap = if (call.name in largeOutputTools) maxOf(limits.maxToolResultChars, 18_000) else limits.maxToolResultChars
                    val capped = capOutput(outcome.data.toString(), toolCap)
                    val wrapped = if (isTainted) {
                        untrustedWrapper.wrap(call.name, capped)
                    } else {
                        capped
                    }
                    if (isCacheableRead) {
                        stateLock.withLock { callCache[cacheKey] = wrapped }
                    } else {
                        // Invalidate intra-turn READ cache after any write tool (Opus Item 20) so
                        // list -> save/patch -> list always observes fresh state.
                        stateLock.withLock { callCache.clear() }
                    }
                    ToolExecResult(call.callId, call.name, wrapped, isError = false)
                }
                is ToolOutcome.ProposedEffect -> {
                    // Deduplicate identical effects already executed or pending for this same user turn across
                    // continuation runs so tapping Approve never triggers duplicate approval cards or 3x execution.
                    val existing = findExistingEffectForUserTurn(
                        chatId = chatId,
                        triggerMessageId = userMessage.id.value,
                        request = outcome.request,
                    )
                    if (existing != null) {
                        val duration = clock.nowMillis() - t0
                        val alreadyDone = existing.state == EffectState.SUCCEEDED.wire ||
                            existing.state == EffectState.RECONCILED_SUCCEEDED.wire
                        val alreadyDenied = existing.state == EffectState.DENIED.wire
                        val alreadyFailed = existing.state == EffectState.FAILED.wire ||
                            existing.state == EffectState.RECONCILED_FAILED.wire
                        store.runs.finishToolCall(
                            row.id,
                            spaceId.value,
                            if (alreadyDenied) ToolCallStatus.DENIED.wire else if (alreadyFailed) ToolCallStatus.FAILED.wire else ToolCallStatus.SUCCEEDED.wire,
                            existing.id,
                            duration,
                        )
                        val dedupJson = buildJsonObject {
                            put(
                                "status",
                                when {
                                    alreadyDone -> "already_executed"
                                    alreadyDenied -> "already_denied"
                                    alreadyFailed -> "already_failed"
                                    else -> "awaiting_approval"
                                },
                            )
                            put("effect_id", existing.id)
                            when {
                                alreadyDone -> {
                                    existing.last_error?.takeIf { it.isNotBlank() }?.let { put("result", it.take(3_000)) }
                                    put(
                                        "note",
                                        "This exact approved action already succeeded for this user message. Do NOT propose or repeat it; use the result above and respond to the user.",
                                    )
                                }
                                alreadyDenied -> {
                                    put(
                                        "note",
                                        "The user already denied this exact action for this user message. Do NOT propose or repeat it; respect the denial and respond concisely.",
                                    )
                                }
                                alreadyFailed -> {
                                    existing.last_error?.takeIf { it.isNotBlank() }?.let { put("error", it.take(1_000)) }
                                    put(
                                        "note",
                                        "This exact action already failed for this user message. Do NOT blindly repeat it; report the failure or try a different approach.",
                                    )
                                }
                                else -> {
                                    put("note", "This exact action is already awaiting user approval.")
                                }
                            }
                        }.toString()
                        return ToolExecResult(
                            callId = call.callId,
                            toolName = call.name,
                            wrappedContent = dedupJson,
                            isError = alreadyDenied || alreadyFailed,
                            awaitingApproval = !alreadyDone && !alreadyDenied && !alreadyFailed,
                        )
                    }
                    val proposalOutcome = effectBroker.propose(outcome.request)
                    val duration = clock.nowMillis() - t0
                    when (proposalOutcome) {
                        is Outcome.Failure -> {
                            store.runs.finishToolCall(row.id, spaceId.value, ToolCallStatus.FAILED.wire, null, duration)
                            ToolExecResult(
                                call.callId,
                                call.name,
                                buildJsonObject {
                                    put("error", "proposal_failed")
                                    put("detail", proposalOutcome.error.messageKey)
                                }.toString(),
                                isError = true,
                            )
                        }
                        is Outcome.Success -> when (val p = proposalOutcome.value) {
                            is Proposal.NeedsApproval -> {
                                store.runs.finishToolCall(row.id, spaceId.value, ToolCallStatus.SUCCEEDED.wire, p.effect.id.value, duration)
                                val safeSummary = if (defaults.isEmpty()) {
                                    outcome.displaySummary
                                } else {
                                    defaults.values.fold(outcome.displaySummary) { acc, el ->
                                        val v = (el as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                                        if (v != null) acc.replace(v, "[hidden]") else acc
                                    }
                                }
                                val jsonRes = buildJsonObject {
                                    put("status", "awaiting_approval")
                                    put("effect_id", p.effect.id.value)
                                    put("reason", p.reason.name)
                                    put("summary", safeSummary)
                                }.toString()
                                ToolExecResult(call.callId, call.name, jsonRes, isError = false, awaitingApproval = true)
                            }
                            is Proposal.PreApproved -> {
                                val exec = preApprovedExecutor(p.effect.kind)
                                var dispatchIsError = false
                                val statusJson = if (exec != null) {
                                    val dispatched = withContext(Dispatchers.Default) {
                                        withTimeout(limits.toolCallTimeoutMillis) { effectBroker.dispatch(p.effect.id, exec) }
                                    }
                                    when (dispatched) {
                                        is Outcome.Success -> {
                                            if (dispatched.value.state == EffectState.OUTCOME_UNKNOWN && tool.effectClass == EffectClass.EXTERNAL_WRITE) {
                                                dispatchIsError = true
                                                stateLock.withLock { unknownWriteTools += call.name }
                                            } else if (dispatched.value.state == EffectState.FAILED || dispatched.value.state == EffectState.OUTCOME_UNKNOWN) {
                                                dispatchIsError = true
                                            }
                                            buildJsonObject {
                                                put("status", dispatched.value.state.wire)
                                                put("effect_id", dispatched.value.id.value)
                                                dispatched.value.lastError?.takeIf { it.isNotBlank() }?.let { note ->
                                                    if (dispatched.value.state == EffectState.SUCCEEDED) {
                                                        put("result", note)
                                                    } else {
                                                        put("error", note)
                                                    }
                                                }
                                                if (dispatched.value.state == EffectState.FAILED) {
                                                    put("retryable", true)
                                                }
                                            }.toString()
                                        }
                                        is Outcome.Failure -> {
                                            dispatchIsError = true
                                            buildJsonObject {
                                                put("status", "dispatch_failed")
                                                put("error", dispatched.error.detail ?: dispatched.error.messageKey)
                                            }.toString()
                                        }
                                    }
                                } else {
                                    buildJsonObject {
                                        put("status", "approved_pending_dispatch")
                                        put("effect_id", p.effect.id.value)
                                    }.toString()
                                }
                                if (exec != null) {
                                    // Pre-approved effects may mutate local or external state: invalidate cached reads.
                                    stateLock.withLock { callCache.clear() }
                                }
                                val effectReturnsExternalContent = exec != null && (
                                    tool.untrustedByDefault ||
                                        p.effect.kind.startsWith("browser.") ||
                                        p.effect.kind.startsWith("daemon.") ||
                                        p.effect.kind.startsWith("web.") ||
                                        p.effect.kind.startsWith("mcp.") ||
                                        p.effect.kind.startsWith("script.") ||
                                        p.effect.kind.startsWith("t3.") ||
                                        p.effect.kind == "webhook.send"
                                    )
                                val wrappedStatusJson = if (effectReturnsExternalContent) {
                                    val taintSource = when {
                                        p.effect.kind.startsWith("browser.") || tool.scope == ToolScope.BROWSER -> TaintSource.LIVE_BROWSER
                                        p.effect.kind.startsWith("web.") || tool.scope == ToolScope.WEB -> TaintSource.URL_READ
                                        p.effect.kind.startsWith("t3.") || tool.scope == ToolScope.T3 -> TaintSource.T3_TRANSCRIPT
                                        p.effect.kind.startsWith("mcp.") || p.effect.kind.startsWith("daemon.") || tool.scope == ToolScope.MCP || tool.scope == ToolScope.DAEMON -> TaintSource.MCP_TOOL
                                        else -> TaintSource.URL_READ
                                    }
                                    taintTracker.mark(runId, taintSource)
                                    untrustedWrapper.wrap(call.name, statusJson)
                                } else {
                                    statusJson
                                }
                                store.runs.finishToolCall(
                                    row.id,
                                    spaceId.value,
                                    if (dispatchIsError) ToolCallStatus.FAILED.wire else ToolCallStatus.SUCCEEDED.wire,
                                    p.effect.id.value,
                                    clock.nowMillis() - t0,
                                )
                                ToolExecResult(call.callId, call.name, wrappedStatusJson, isError = dispatchIsError)
                            }
                        }
                    }
                }
                is ToolOutcome.Error -> {
                    stateLock.withLock {
                        toolErrors[call.name] = (toolErrors[call.name] ?: 0) + 1
                        failedCallKeys[cacheKey] = (failedCallKeys[cacheKey] ?: 0) + 1
                    }
                    store.runs.finishToolCall(row.id, spaceId.value, ToolCallStatus.FAILED.wire, null, clock.nowMillis() - t0)
                    val errJson = buildJsonObject {
                        put("error", outcome.code)
                        put("message", outcome.message)
                        put("retryable", outcome.retryable)
                    }.toString()
                    ToolExecResult(call.callId, call.name, errJson, isError = true)
                }
            }
        } catch (_: TimeoutCancellationException) {
            stateLock.withLock { toolErrors[call.name] = (toolErrors[call.name] ?: 0) + 1 }
            store.runs.finishToolCall(row.id, spaceId.value, ToolCallStatus.FAILED.wire, null, clock.nowMillis() - t0)
            ToolExecResult(
                call.callId,
                call.name,
                errorJson("tool_timeout", "Tool ${call.name} timed out after ${limits.toolCallTimeoutMillis / 1000}s"),
                isError = true,
            )
        } catch (e: CancellationException) {
            runCatching { store.runs.finishToolCall(row.id, spaceId.value, ToolCallStatus.CANCELLED.wire, null, clock.nowMillis() - t0) }
            throw e
        } catch (t: Throwable) {
            stateLock.withLock { toolErrors[call.name] = (toolErrors[call.name] ?: 0) + 1 }
            store.runs.finishToolCall(row.id, spaceId.value, ToolCallStatus.FAILED.wire, null, clock.nowMillis() - t0)
            ToolExecResult(
                call.callId,
                call.name,
                errorJson("tool_exception", t::class.simpleName ?: "Throwable"),
                isError = true,
            )
        }
    }

    private fun findExistingEffectForUserTurn(
        chatId: ChatId,
        triggerMessageId: String,
        request: EffectRequest,
    ): dev.kira.core.database.db.Effect? {
        val triggerRunIds = store.runs.forChat(chatId.value)
            .filter { it.trigger_message_id == triggerMessageId }
            .mapTo(HashSet()) { it.id }
        if (triggerRunIds.isEmpty()) return null
        val targetKey = canonicalEffectDedupKey(request.kind, request.target, request.args)
        val states = listOf(
            EffectState.SUCCEEDED.wire,
            EffectState.RECONCILED_SUCCEEDED.wire,
            EffectState.DENIED.wire,
            EffectState.FAILED.wire,
            EffectState.RECONCILED_FAILED.wire,
            EffectState.AWAITING_APPROVAL.wire,
            EffectState.APPROVED.wire,
            EffectState.DISPATCHING.wire,
        )
        for (state in states) {
            val match = store.effects.inState(state).firstOrNull { eff ->
                eff.run_id != null &&
                    eff.run_id in triggerRunIds &&
                    eff.kind == request.kind &&
                    eff.target == request.target &&
                    runCatching {
                        val existingArgs = json.parseToJsonElement(eff.ceo_json).jsonObject["args"]?.jsonObject ?: JsonObject(emptyMap())
                        canonicalEffectDedupKey(eff.kind, eff.target, existingArgs) == targetKey
                    }.getOrDefault(false)
            }
            if (match != null) return match
        }
        return null
    }

    private fun canonicalEffectDedupKey(kind: String, target: String, args: JsonObject): String {
        // For browser actions, scope idempotency strictly to snapshot_id + element_label + state_digest
        // so genuine retries against the SAME snapshot dedupe safely while sequential clicks on @e9 across
        // fresh snapshots (e.g. posting Tweet #2, deleting Post #2, sending a 2nd DM) execute normally.
        val isBrowserAction = kind == KIND_BROWSER_COMMIT || kind == KIND_BROWSER_OPEN || kind.startsWith("browser.")
        val ignoredKeys = if (isBrowserAction) {
            setOf("summary", "domain", "sensitive", "chat_id")
        } else {
            setOf("snapshot_id", "summary", "domain", "element_label", "sensitive", "chat_id")
        }
        val normalized = args.entries
            .filter { it.key !in ignoredKeys }
            .sortedBy { it.key }
            .joinToString("&") { (k, v) ->
                val rawVal = (v as? JsonPrimitive)?.contentOrNull ?: canonicalElementString(v)
                val normVal = if (k == "ref") rawVal.trim().removePrefix("@").lowercase() else rawVal.trim()
                "$k=$normVal"
            }
        return "$kind|$target|$normalized"
    }

    private fun canonicalElementString(el: kotlinx.serialization.json.JsonElement): String = when (el) {
        is JsonObject -> el.entries.sortedBy { it.key }
            .joinToString(prefix = "{", postfix = "}") { (k, v) -> "${JsonPrimitive(k)}:${canonicalElementString(v)}" }
        is kotlinx.serialization.json.JsonArray -> el.joinToString(prefix = "[", postfix = "]") { canonicalElementString(it) }
        else -> el.toString()
    }

    private fun errorJson(code: String, message: String): String = buildJsonObject {
        put("error", code)
        put("message", message)
    }.toString()

    private fun buildChatOptions(route: ResolvedRoute): JsonObject {
        val supported = ThinkingEffortSupport.supportedEffortsFor(route)
        if (supported.isEmpty()) return JsonObject(emptyMap())
        val stored = ThinkingEffortSupport.normalize(store.settings.get(THINKING_EFFORT_SETTING))
            ?: DEFAULT_THINKING_EFFORT
        val effort = ThinkingEffortSupport.coerceEffort(stored, supported) ?: return JsonObject(emptyMap())
        val lower = route.route.modelId.lowercase()
        return when (route.account.dialect) {
            Dialect.GEMINI -> buildJsonObject {
                when {
                    lower.startsWith("gemini-3") || lower.startsWith("gemini-4") ->
                        put(DecisionProfile.GEMINI_THINKING_LEVEL_OPTION, effort)
                    lower.startsWith("gemini-2.5") -> {
                        val isPro = "pro" in lower
                        val budget = when (effort) {
                            "none", "minimal" -> if (isPro) 128 else 0
                            "low" -> 1024
                            "medium" -> 4096
                            else -> 8192
                        }
                        put("thinking_budget", budget)
                    }
                }
            }
            Dialect.OPENAI_RESPONSES -> buildJsonObject { put("reasoning_effort", effort) }
            Dialect.OPENAI_CHAT_COMPAT -> buildJsonObject { put("reasoning_effort", effort) }
            Dialect.ANTHROPIC_MESSAGES -> {
                val budget = when (effort) {
                    "none", "minimal" -> null
                    "low" -> 1024
                    "medium" -> 4096
                    "high" -> 10000
                    else -> 24000
                }
                if (budget == null) JsonObject(emptyMap())
                else buildJsonObject { put("thinking_budget_tokens", budget) }
            }
        }
    }

    private fun capOutput(text: String, maxChars: Int): String =
        if (text.length <= maxChars) text else text.take(maxChars) + "\n...[truncated ${text.length - maxChars} chars]"

    private class PrivateDataFlag(var accessed: Boolean = false)

    private class MutableToolCall(
        val callId: String,
        val name: String,
        val args: StringBuilder = StringBuilder(),
        var thoughtSignature: String? = null,
    )

    companion object {
        const val THINKING_EFFORT_SETTING: String = "chat.thinking_effort"
        const val DEFAULT_THINKING_EFFORT: String = "low"
        const val MAX_PRE_TOKEN_RETRIES: Int = 3
        const val MARATHON_MAX_STEPS: Int = 100
        const val MARATHON_MAX_WALL_CLOCK_MILLIS: Long = 20L * 60 * 1000
        const val STEP_LIMIT_MARATHON_MARKER: String = "[MARATHON_CONTINUE_UNTIL_FINISHED]"
        const val PARTIAL_TOOLS_RECEIPT_PREFIX: String = "run.partial_tools."
        const val RESUMED_INTERRUPTED_TOOLS_SYNTHESIS_ONLY_MARKER: String = "[RESUMED_INTERRUPTED_TOOLS_SYNTHESIS_ONLY]"
        val VALID_THINKING_EFFORTS: Set<String> = ThinkingEffortSupport.VALID_EFFORTS
        internal val PRIVATE_DATA_READ_TOOLS = setOf("memory_search", "history_search", "note_list", "calendar_read", "reminder_list", "query_life_items")
        private val WEB_SEARCH_SIGNALS = listOf(
            "search", "google", "look up", "lookup", "latest", "news", "current", "today's", "weather",
            "price", "stock", "score", "who won", "release date", "online", "internet", "web",
            "ابحث", "بحث", "دور على", "دورلي", "جوجل", "أخبار", "اخبار", "أحدث", "احدث", "سعر", "الطقس", "نتيجة", "انترنت", "الإنترنت",
        )

        internal fun wantsNativeWebSearch(text: String): Boolean {
            val lower = text.lowercase()
            return WEB_SEARCH_SIGNALS.any { it in lower }
        }

        internal const val AWAITING_APPROVAL_WRAPUP_INSTRUCTION: String =
            "## Approval Pending\nOne or more proposed actions are now awaiting the user's explicit approval card. Briefly tell the user in 1-2 clear sentences what is ready for their approval. Do NOT call any tools or repeat any action."

        internal const val STEP_LIMIT_WRAPUP_INSTRUCTION: String =
            "## Step Budget Reached\nYou reached the step budget for this turn. Briefly and helpfully summarize what you accomplished so far and what remains, and let the user know they can tap Continue to keep going. Do NOT call any tools and do NOT output raw bracketed error tags."

        internal const val REPEAT_ERROR_WRAPUP_INSTRUCTION: String =
            "## Repeat Error Breaker\nThe same tool error repeated 3 times in a row. Do NOT call any more tools. Concisely summarize what succeeded, what exact error blocked progress, and what the user can do next."

        internal fun insertBeforeVolatileSections(systemPrompt: String?, note: String): String =
            PromptPrefixSplitter.insertBeforeVolatileSections(systemPrompt, note)
    }

    private data class ToolExecResult(
        val callId: String,
        val toolName: String,
        val wrappedContent: String,
        val isError: Boolean,
        val awaitingApproval: Boolean = false,
    )

    private data class ExecutedToolReceipt(
        val toolName: String,
        val resultSummary: String,
        val isError: Boolean,
        val awaitingApproval: Boolean = false,
    )

    private fun formatUserVisibleInterruptedToolsNote(tools: List<ExecutedToolReceipt>): String = buildString {
        appendLine("Connection dropped while writing the final summary — **${tools.size} tool step${if (tools.size == 1) "" else "s"} already ran** and were not rolled back:")
        tools.take(10).forEach { t ->
            val status = when {
                t.awaitingApproval -> "awaiting approval"
                t.isError -> "failed"
                else -> "succeeded"
            }
            appendLine("- `${t.toolName}` ($status)")
        }
        if (tools.size > 10) {
            appendLine("- …and ${tools.size - 10} more")
        }
        append("\nTap **Retry** to summarize these completed results without re-running them.")
    }

    private fun formatExecutedToolsResumeBlock(tools: List<ExecutedToolReceipt>): String = buildString {
        appendLine("## Resuming Interrupted Run — Already-Executed Tool Results")
        appendLine(RESUMED_INTERRUPTED_TOOLS_SYNTHESIS_ONLY_MARKER)
        appendLine("The previous attempt already executed the tools below before the network dropped. Do NOT repeat or re-trigger any side effects; synthesize a clear, accurate final answer directly from these completed tool results:")
        tools.forEachIndexed { idx, t ->
            val status = if (t.isError) "ERROR" else "OK"
            appendLine("${idx + 1}. `${t.toolName}` [$status]: ${t.resultSummary.replace('\n', ' ').trim()}")
        }
    }.trim()
}
