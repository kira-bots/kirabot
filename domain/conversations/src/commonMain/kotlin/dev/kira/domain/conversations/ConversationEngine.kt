package dev.kira.domain.conversations

import dev.kira.core.common.KiraClock
import dev.kira.core.common.SimpleLock
import dev.kira.core.database.KiraStore
import dev.kira.core.database.UserMessageInsert
import dev.kira.core.database.storeDispatcher
import dev.kira.core.database.toModel
import dev.kira.core.model.ChatId
import dev.kira.core.model.ClientMessageId
import dev.kira.core.model.KiraError
import dev.kira.core.model.Message
import dev.kira.core.model.MessageId
import dev.kira.core.model.MessageRole
import dev.kira.core.model.MessageState
import dev.kira.core.model.Outcome
import dev.kira.core.model.PartKind
import dev.kira.core.model.RouteId
import dev.kira.core.model.SpaceId
import dev.kira.domain.providers.DialectRegistry
import dev.kira.domain.providers.InferenceEvent
import dev.kira.domain.providers.InferenceMessage
import dev.kira.domain.providers.InferencePart
import dev.kira.domain.providers.InferenceRequest
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.ResolvedRoute
import dev.kira.domain.providers.RouteSelector
import dev.kira.domain.providers.StopReason
import dev.kira.domain.providers.TokenUsage
import dev.kira.domain.usage.BudgetCheck
import dev.kira.domain.usage.BudgetGuard
import dev.kira.domain.usage.CostCalculator
import dev.kira.domain.usage.UsageService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/**
 * Inner turn execution seam (T-R1-CORE-03).
 * Before T-R1-ORCH-01 lands, [DirectProviderTurnExecutor] streams straight from the selected [InferencePort].
 * T-R1-ORCH-01 replaces this seam with the full multi-step tool loop without changing [ConversationEngine].
 */
fun interface TurnExecutor {
    fun execute(
        spaceId: SpaceId,
        chatId: ChatId,
        userMessage: Message,
        assistantMessageId: MessageId,
        route: ResolvedRoute,
        history: List<Message>,
        systemPrompt: String?,
    ): Flow<InferenceEvent>
}

/** Direct single-step provider turn executor used until ORCH-01 plugs in the tool loop. */
class DirectProviderTurnExecutor(
    private val dialects: DialectRegistry,
) : TurnExecutor {
    override fun execute(
        spaceId: SpaceId,
        chatId: ChatId,
        userMessage: Message,
        assistantMessageId: MessageId,
        route: ResolvedRoute,
        history: List<Message>,
        systemPrompt: String?,
    ): Flow<InferenceEvent> {
        val port = when (val p = dialects.requirePort(route.account.dialect)) {
            is Outcome.Failure -> return flow { emit(InferenceEvent.Failed(p.error)) }
            is Outcome.Success -> p.value
        }
        val messages = history
            .filter { it.state == MessageState.COMPLETE || it.id == userMessage.id }
            .mapNotNull { msg ->
                val text = msg.text
                if (text.isBlank()) null
                else InferenceMessage(role = msg.role, parts = listOf(InferencePart.Text(text)))
            }
        val req = InferenceRequest(
            route = route.route,
            account = route.account,
            systemPrompt = systemPrompt,
            messages = messages,
            promptCacheKey = chatId.value,
        )
        return port.stream(req)
    }
}

data class SendResult(
    val userMessage: Message,
    val assistantMessage: Message?,
    val budgetWarning: BudgetCheck.Warn? = null,
    val queuedOffline: Boolean = false,
)

/**
 * Conversation engine: idempotent persist-before-network send, 1.5 s streaming checkpoints,
 * immediate cancel -> `stopped`, retry/regenerate/edit-branch, offline queue and crash recovery
 * (T-R1-CORE-03, architecture §5.4 & §8, AT-CHAT-01/03/04/07).
 */
class ConversationEngine(
    private val store: KiraStore,
    private val routeSelector: RouteSelector,
    private val turnExecutor: TurnExecutor,
    private val usageService: UsageService,
    private val budgetGuard: BudgetGuard,
    private val scope: CoroutineScope,
    private val clock: KiraClock = KiraClock.System,
    private val checkpointIntervalMillis: Long = DEFAULT_CHECKPOINT_INTERVAL_MS,
    private val io: CoroutineDispatcher = storeDispatcher,
    private val isOnline: () -> Boolean = { true },
) {
    private val activeLock = SimpleLock()
    private val activeTurns = mutableMapOf<ChatId, ActiveTurn>()
    private val _streamingChats = MutableStateFlow<Set<ChatId>>(emptySet())
    val streamingChats: StateFlow<Set<ChatId>> = _streamingChats.asStateFlow()

    private class ActiveTurn(val assistantMessageId: MessageId, val job: Job)

    /**
     * Persists the user message with [clientMessageId] BEFORE any network call, checks budgets,
     * queues if offline, or starts streaming the assistant reply in [scope].
     */
    suspend fun send(
        spaceId: SpaceId,
        chatId: ChatId,
        text: String,
        clientMessageId: ClientMessageId = ClientMessageId(store.newId()),
        explicitRouteId: RouteId? = null,
        parentId: MessageId? = null,
    ): Outcome<SendResult> = withContext(io) {
        if (text.isBlank()) return@withContext Outcome.Failure(KiraError.InvalidRequest("message text is blank"))
        val chat = store.chats.get(chatId.value)?.takeIf { it.space_id == spaceId.value }
            ?: return@withContext Outcome.Failure(KiraError.InvalidRequest("chat not found in space"))
        val space = store.spaces.get(spaceId.value)
            ?: return@withContext Outcome.Failure(KiraError.InvalidRequest("space not found"))

        val insertResult = store.messages.insertUserMessage(
            chatId = chatId.value,
            clientMsgId = clientMessageId.value,
            text = text,
            parentId = parentId?.value,
        )
        val userMsg = insertResult.message.toModel(store.messages.parts(insertResult.message.id))
        if (insertResult is UserMessageInsert.Duplicate) {
            return@withContext Outcome.Success(SendResult(userMessage = userMsg, assistantMessage = null))
        }

        if (!isOnline()) {
            store.messages.transition(userMsg.id.value, MessageState.SENDING.wire, MessageState.QUEUED.wire)
            val queued = store.messages.get(userMsg.id.value)!!.toModel(store.messages.parts(userMsg.id.value))
            return@withContext Outcome.Success(SendResult(userMessage = queued, assistantMessage = null, queuedOffline = true))
        }

        val resolved = when (
            val r = routeSelector.select(
                role = ModelRole.MAIN,
                explicitRouteId = explicitRouteId,
                spaceDefaultRouteId = space.default_route_id?.let(::RouteId),
            )
        ) {
            is Outcome.Failure -> {
                store.messages.transition(userMsg.id.value, MessageState.SENDING.wire, MessageState.FAILED.wire, r.error.messageKey)
                return@withContext r
            }
            is Outcome.Success -> r.value
        }

        val estimatedMicros = CostCalculator.estimateMaxCostMicros(
            estimatedInputTokens = (text.length / 4L).coerceAtLeast(100L),
            maxOutputTokens = resolved.capabilities.maxOutputTokens.toLong().coerceAtMost(4_096L),
            pricing = resolved.pricing,
        )
        val budgetWarning = when (val check = budgetGuard.evaluate(resolved.account.id, estimatedMicros)) {
            is BudgetCheck.Blocked -> {
                store.messages.transition(userMsg.id.value, MessageState.SENDING.wire, MessageState.FAILED.wire, "budget_exceeded")
                return@withContext Outcome.Failure(KiraError.Policy("spending budget limit exceeded"))
            }
            is BudgetCheck.Warn -> check
            BudgetCheck.Allowed -> null
        }

        store.messages.transition(userMsg.id.value, MessageState.SENDING.wire, MessageState.COMPLETE.wire)
        val committedUser = store.messages.get(userMsg.id.value)!!.toModel(store.messages.parts(userMsg.id.value))
        val assistant = startAssistantStream(
            spaceId = spaceId,
            chatId = chatId,
            userMessage = committedUser,
            resolved = resolved,
            systemPrompt = space.instructions,
            assistantClientMsgId = "reply:${userMsg.id.value}:${store.newId()}",
        )
        Outcome.Success(SendResult(userMessage = committedUser, assistantMessage = assistant, budgetWarning = budgetWarning))
    }

    /** Retries or regenerates a reply for [userMessageId] (using a fresh assistant message). */
    suspend fun retry(
        spaceId: SpaceId,
        chatId: ChatId,
        userMessageId: MessageId,
        explicitRouteId: RouteId? = null,
    ): Outcome<Message> = withContext(io) {
        val space = store.spaces.get(spaceId.value)
            ?: return@withContext Outcome.Failure(KiraError.InvalidRequest("space not found"))
        val userRow = store.messages.get(userMessageId.value)
            ?.takeIf { it.chat_id == chatId.value && it.space_id == spaceId.value && it.role == MessageRole.USER.wire }
            ?: return@withContext Outcome.Failure(KiraError.InvalidRequest("user message not found"))
        val userMsg = userRow.toModel(store.messages.parts(userRow.id))
        if (userMsg.state == MessageState.QUEUED || userMsg.state == MessageState.SENDING || userMsg.state == MessageState.FAILED || userMsg.state == MessageState.INTERRUPTED) {
            store.messages.transition(userMsg.id.value, userMsg.state.wire, MessageState.COMPLETE.wire)
        }
        val resolved = when (
            val r = routeSelector.select(
                role = ModelRole.MAIN,
                explicitRouteId = explicitRouteId,
                spaceDefaultRouteId = space.default_route_id?.let(::RouteId),
            )
        ) {
            is Outcome.Failure -> return@withContext r
            is Outcome.Success -> r.value
        }
        val assistant = startAssistantStream(
            spaceId = spaceId,
            chatId = chatId,
            userMessage = userMsg.copy(state = MessageState.COMPLETE),
            resolved = resolved,
            systemPrompt = space.instructions,
            assistantClientMsgId = "retry:${userMsg.id.value}:${store.newId()}",
        )
        Outcome.Success(assistant)
    }

    /** Cancels any active stream in [chatId]; closes the HTTP stream and marks the partial message `stopped`. */
    suspend fun cancel(chatId: ChatId): Boolean {
        val turn = activeLock.withLock { activeTurns[chatId] } ?: return false
        turn.job.cancel()
        turn.job.join()
        return true
    }

    /** Awaits completion of the active stream in [chatId] (primarily for tests and deterministic workflows). */
    suspend fun awaitTurn(chatId: ChatId) {
        val job = activeLock.withLock { activeTurns[chatId]?.job } ?: return
        job.join()
    }

    /** Dispatches queued offline messages younger than 24 h (architecture §12). Returns IDs older than 24 h that need confirmation. */
    suspend fun flushOfflineQueue(spaceId: SpaceId, chatId: ChatId): List<MessageId> = withContext(io) {
        if (!isOnline()) return@withContext emptyList()
        val now = clock.nowMillis()
        val queued = store.messages.list(chatId.value)
            .filter { it.space_id == spaceId.value && it.role == MessageRole.USER.wire && it.state == MessageState.QUEUED.wire }
        val stale = mutableListOf<MessageId>()
        for (row in queued) {
            if (now - row.created_at > STALE_QUEUE_MILLIS) {
                stale += MessageId(row.id)
            } else {
                retry(spaceId, chatId, MessageId(row.id))
            }
        }
        stale
    }

    private fun startAssistantStream(
        spaceId: SpaceId,
        chatId: ChatId,
        userMessage: Message,
        resolved: ResolvedRoute,
        systemPrompt: String?,
        assistantClientMsgId: String,
    ): Message {
        val assistantRow = store.messages.startAssistant(
            chatId = chatId.value,
            parentId = userMessage.id.value,
            routeId = resolved.route.id.value,
            clientMsgId = assistantClientMsgId,
        )
        val assistantId = MessageId(assistantRow.id)
        val history = store.messages.list(chatId.value)
            .filter { it.id != assistantRow.id }
            .map { it.toModel(store.messages.parts(it.id)) }

        val job = scope.launch(io) {
            val textBuf = StringBuilder()
            val reasoningBuf = StringBuilder()
            var lastCheckpoint = clock.nowMillis()
            var finalUsage: TokenUsage? = null
            var failedError: KiraError? = null
            var terminalState = MessageState.COMPLETE
            var nextExtraPartIdx = 2L

            fun flushParts() {
                if (textBuf.isNotEmpty()) {
                    store.messages.checkpoint(assistantId.value, 0L, PartKind.TEXT.wire, textBuf.toString())
                }
                if (reasoningBuf.isNotEmpty()) {
                    store.messages.checkpoint(assistantId.value, 1L, PartKind.REASONING_SUMMARY.wire, reasoningBuf.toString())
                }
                lastCheckpoint = clock.nowMillis()
            }

            try {
                turnExecutor.execute(
                    spaceId = spaceId,
                    chatId = chatId,
                    userMessage = userMessage,
                    assistantMessageId = assistantId,
                    route = resolved,
                    history = history,
                    systemPrompt = systemPrompt,
                ).collect { event ->
                    when (event) {
                        is InferenceEvent.TextDelta -> {
                            textBuf.append(event.text)
                            if (clock.nowMillis() - lastCheckpoint >= checkpointIntervalMillis) {
                                flushParts()
                            }
                        }
                        is InferenceEvent.ReasoningSummaryDelta -> {
                            reasoningBuf.append(event.text)
                            if (clock.nowMillis() - lastCheckpoint >= checkpointIntervalMillis) {
                                flushParts()
                            }
                        }
                        is InferenceEvent.Citation -> {
                            val body = "${event.title ?: event.url}\n${event.url}"
                            store.messages.checkpoint(assistantId.value, nextExtraPartIdx++, PartKind.CITATION.wire, body, event.url)
                        }
                        is InferenceEvent.Usage -> finalUsage = event.usage
                        is InferenceEvent.Completed -> {
                            terminalState = when (event.stopReason) {
                                StopReason.CANCELLED -> MessageState.STOPPED
                                else -> MessageState.COMPLETE
                            }
                        }
                        is InferenceEvent.Failed -> {
                            failedError = event.error
                            terminalState = if (event.error is KiraError.Network || event.error is KiraError.ProviderUnavailable) {
                                MessageState.INTERRUPTED
                            } else {
                                MessageState.FAILED
                            }
                        }
                        is InferenceEvent.ToolCallStart,
                        is InferenceEvent.ToolCallArgsDelta,
                        is InferenceEvent.ToolCallEnd,
                        -> Unit
                    }
                }
                flushParts()
                store.messages.transition(assistantId.value, MessageState.STREAMING.wire, terminalState.wire, failedError?.messageKey)
                usageService.enqueueRecord(
                    dedupeKey = assistantId.value,
                    spaceId = spaceId,
                    chatId = chatId,
                    runId = null,
                    accountId = resolved.account.id,
                    routeId = resolved.route.id,
                    dialect = resolved.account.dialect,
                    modelId = resolved.route.modelId,
                    usage = finalUsage,
                )
            } catch (e: CancellationException) {
                runCatching {
                    flushParts()
                    store.messages.transition(assistantId.value, MessageState.STREAMING.wire, MessageState.STOPPED.wire)
                }
                throw e
            } catch (t: Throwable) {
                runCatching {
                    flushParts()
                    store.messages.transition(assistantId.value, MessageState.STREAMING.wire, MessageState.INTERRUPTED.wire, t::class.simpleName)
                }
            } finally {
                activeLock.withLock {
                    if (activeTurns[chatId]?.assistantMessageId == assistantId) {
                        activeTurns.remove(chatId)
                        _streamingChats.value = activeTurns.keys.toSet()
                    }
                }
            }
        }
        activeLock.withLock {
            activeTurns[chatId] = ActiveTurn(assistantId, job)
            _streamingChats.value = activeTurns.keys.toSet()
        }
        return assistantRow.toModel(emptyList())
    }

    companion object {
        const val DEFAULT_CHECKPOINT_INTERVAL_MS: Long = 1_500L
        const val STALE_QUEUE_MILLIS: Long = 24L * 60 * 60 * 1000
    }
}
