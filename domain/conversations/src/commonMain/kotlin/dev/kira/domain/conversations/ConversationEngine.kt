package dev.kira.domain.conversations

import dev.kira.core.common.KiraClock
import dev.kira.core.common.SimpleLock
import dev.kira.core.database.KiraStore
import dev.kira.core.database.UserMessageInsert
import dev.kira.core.database.storeDispatcher
import dev.kira.core.database.toModel
import dev.kira.core.logging.KiraLog
import dev.kira.core.model.ChatId
import dev.kira.core.model.ClientMessageId
import dev.kira.core.model.KiraError
import dev.kira.core.model.Message
import dev.kira.core.model.MessageId
import dev.kira.core.model.MessagePart
import dev.kira.core.model.MessageRole
import dev.kira.core.model.MessageState
import dev.kira.core.model.Outcome
import dev.kira.core.model.PartKind
import dev.kira.core.model.RouteId
import dev.kira.core.model.SpaceId
import dev.kira.core.model.ThreadStatus
import dev.kira.domain.memory.CHAT_CONTEXT_SIZE_SETTING
import dev.kira.domain.memory.ChatContextPreset
import dev.kira.domain.memory.ContextAssembler
import dev.kira.domain.memory.GroundingChecker
import dev.kira.domain.memory.MemoryRetriever
import dev.kira.domain.memory.MemoryIsolation
import dev.kira.domain.memory.MemoryStatus
import dev.kira.domain.memory.ProfileBlockBuilder
import dev.kira.domain.memory.RetrievedMemory
import dev.kira.domain.memory.toDomain
import dev.kira.domain.providers.AttachmentSource
import dev.kira.domain.providers.CacheBreakpoint
import dev.kira.domain.providers.CapabilityRequirements
import dev.kira.domain.providers.DialectPortResolver
import dev.kira.domain.providers.InferenceEvent
import dev.kira.domain.providers.InferenceHistory
import dev.kira.domain.providers.InferenceRequest
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.ResolvedRoute
import dev.kira.domain.providers.RouteResolver
import dev.kira.domain.providers.STREAM_IDLE_MILLIS
import dev.kira.domain.providers.StopReason
import dev.kira.domain.providers.TokenUsage
import dev.kira.domain.providers.failWhenIdle
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.ExperimentalTime
import kotlin.time.Instant
import dev.kira.domain.usage.BudgetCheck
import dev.kira.domain.usage.BudgetChecker
import dev.kira.domain.usage.CostCalculator
import dev.kira.domain.usage.UsageRecorder
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.cancellation.CancellationException

/**
 * Resolves the single active linear branch ending at [leafId] by walking `parentId` links (Issue #18),
 * eliminating duplicate regenerated/retried sibling replies from the model prompt.
 * Falls back to keeping the latest sibling per `parentId` when legacy messages lack `parentId` chaining.
 */
object ActiveBranchResolver {
    /** The latest continuation of a selected version, or the newest branch when no version was selected. */
    fun visible(messages: List<Message>, selected: MessageId?): List<Message> {
        if (messages.isEmpty()) return emptyList()
        if (messages.none { it.versionOf != null }) return messages
        val byId = messages.associateBy { it.id }
        val effectiveSelected = selected?.takeIf { it in byId }
        if (effectiveSelected == null) {
            return resolve(messages, messages.last().id)
        }
        val children = messages.groupBy { it.parentId }
        val descendants = mutableSetOf<MessageId>()
        val pending = ArrayDeque<MessageId>()
        pending.addLast(effectiveSelected)
        while (pending.isNotEmpty()) {
            val id = pending.removeLast()
            if (descendants.add(id)) {
                children[id].orEmpty().forEach { pending.addLast(it.id) }
            }
        }
        val newest = messages.last()
        val selectedMsg = byId[effectiveSelected]!!
        // Never hide a newly sent user turn or actively streaming reply behind a stale older branch cursor.
        if (newest.id !in descendants &&
            newest.createdAt >= selectedMsg.createdAt &&
            (newest.state == MessageState.STREAMING || newest.state == MessageState.SENDING || newest.role == MessageRole.USER)
        ) {
            return resolve(messages, newest.id)
        }
        val leaf = messages.lastOrNull { it.id in descendants } ?: newest
        return resolve(messages, leaf.id)
    }

    /** Includes the original and all subsequent edits or regenerations of the same message. */
    fun versions(messages: List<Message>): Map<MessageId, List<MessageId>> {
        val byId = messages.associateBy { it.id }
        val groups = messages.groupBy { versionRoot(it, byId) }
        return buildMap {
            for (group in groups.values) {
                if (group.size < 2) continue
                val ids = group.map { it.id }
                ids.forEach { put(it, ids) }
            }
        }
    }

    fun resolve(allMessages: List<Message>, leafId: MessageId): List<Message> {
        if (allMessages.isEmpty()) return emptyList()
        val byId = allMessages.associateBy { it.id }
        val leaf = byId[leafId] ?: return allMessages

        // First walk explicit parent_id chain from leaf back to root.
        val chain = ArrayDeque<Message>()
        val visited = mutableSetOf<MessageId>()
        var cursor: Message? = leaf
        while (cursor != null && visited.add(cursor.id)) {
            chain.addFirst(cursor)
            cursor = cursor.parentId?.let(byId::get)
        }

        // Older stores may have unlinked turns. Only prepend history preceding the original root,
        // so previous versions and their descendants cannot enter an edited branch.
        val originalRoot = versionRoot(chain.first(), byId)
        val earlier = allMessages.takeWhile { it.id != originalRoot }
        return deduplicateSiblings(earlier) + chain
    }

    private fun versionRoot(message: Message, byId: Map<MessageId, Message>): MessageId {
        var cursor = message
        val visited = mutableSetOf<MessageId>()
        while (visited.add(cursor.id)) {
            cursor = cursor.versionOf?.let(byId::get) ?: return cursor.id
        }
        return message.id
    }

    private fun deduplicateSiblings(messages: List<Message>): List<Message> {
        val latestAssistantByParent = mutableMapOf<MessageId, MessageId>()
        for (m in messages) {
            val pid = m.parentId
            if (m.role == MessageRole.ASSISTANT && pid != null) {
                latestAssistantByParent[pid] = m.id
            }
        }
        val replacedIds = messages.mapNotNull { it.versionOf }.toSet()
        return messages.filter { m ->
            if (m.id in replacedIds) return@filter false
            val pid = m.parentId
            if (m.role == MessageRole.ASSISTANT && pid != null) {
                latestAssistantByParent[pid] == m.id
            } else {
                true
            }
        }
    }
}

/** Already-assembled turn system prompt and trimmed history from [ConversationEngine], avoiding duplicate assembly. */
data class PreparedTurnContext(
    val systemPrompt: String,
    val historyMessages: List<Message>,
    /** Pre-token transient retry allowance for this route attempt so combined route x pre-token retries stay <= 3. */
    val maxPreTokenRetries: Int = 2,
)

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

    fun executePrepared(
        spaceId: SpaceId,
        chatId: ChatId,
        userMessage: Message,
        assistantMessageId: MessageId,
        route: ResolvedRoute,
        prepared: PreparedTurnContext,
    ): Flow<InferenceEvent> = execute(
        spaceId = spaceId,
        chatId = chatId,
        userMessage = userMessage,
        assistantMessageId = assistantMessageId,
        route = route,
        history = prepared.historyMessages,
        systemPrompt = prepared.systemPrompt,
    )
}

/** Turn complexity signal used ONLY when the chat is in Auto mode (`explicitRouteId == null`). */
enum class TurnComplexity {
    SIMPLE_FAST,
    COMPLEX_MAIN,
}

/**
 * Whether a turn retrieves memories before the model runs, and with which queries (memory plan §5).
 * [contextLimited] means the planner was needed but did not answer, so memory was searched with the user's words only.
 */
data class RetrievalDecision(
    val memory: Boolean,
    val queries: List<String> = emptyList(),
    val contextLimited: Boolean = false,
    /**
     * Whether a hard-case rewrite ([MemoryQueryRewriter]) may run on this turn: false when the planner's route is paused
     * for being slow, failed, is missing, or is turned off. A planner that only missed its budget stays allowed; that is
     * where the hard questions are (final2, run 47549059173: the rewrite ran on 1 question of 480 when it was skipped
     * after any missed budget, against 54 before).
     */
    val rewriteAllowed: Boolean = true,
    /** Whether Space-scoped document RAG lookup should run for this turn (defaults true when no decision model overrides). */
    val spaceDocs: Boolean = true,
    /** Whether Life Hub context lookup should run for this turn (defaults true when no decision model overrides). */
    val lifeHub: Boolean = true,
    /** Whether live open-web search was flagged as needed by the Decision Model. */
    val enableWeb: Boolean = false,
    /** Optional concise routing hint emitted by a dedicated Decision Model (volatile suffix, cache-safe). */
    val routingHint: String? = null,
    /** When true on a non-incognito Main Kira turn, auto-spawns a focused child thread for this task. */
    val spawnThread: Boolean = false,
    /** Optional title suggestion when [spawnThread] is true. */
    val suggestedThreadTitle: String? = null,
    /** Complexity classification used strictly in Auto mode (never overrides manual picks). */
    val complexity: TurnComplexity = TurnComplexity.COMPLEX_MAIN,
)

/**
 * Decides a turn's retrieval from the T0 router and, when needed, the T1 planner or dedicated Decision Model
 * (T-R1-ORCH-02, architecture §6.2). The orchestrator layer implements it; without one the engine retrieves for every turn.
 */
fun interface RetrievalGate {
    suspend fun decide(spaceId: SpaceId, chatId: ChatId, userText: String): RetrievalDecision

    /** Turn-aware overload carrying [triggerMessageId], [isHomeChat], and [incognito]. */
    suspend fun decideForTurn(
        spaceId: SpaceId,
        chatId: ChatId,
        userText: String,
        triggerMessageId: MessageId?,
        isHomeChat: Boolean = false,
        incognito: Boolean = false,
    ): RetrievalDecision = decide(spaceId, chatId, userText)

    /**
     * Copies a cached plan from [fromChatId] to [toChatId] when a Main Kira turn spawns a child thread,
     * eliminating a redundant second Decision Model / ContextPlanner HTTP call inside the orchestrator.
     */
    suspend fun carryPlan(fromChatId: ChatId, toChatId: ChatId) = Unit

    /**
     * Whether [ConversationEngine] should start the fallback memory search for [userText] concurrently while
     * [decide] waits on T1, so a planner timeout adds no extra fallback-search wait. Defaults to false so
     * small talk and ordinary non-memory turns never run speculative searches.
     */
    fun shouldPrefetchFallbackMemory(spaceId: SpaceId, userText: String): Boolean = false

    /**
     * Whether this gate may auto-spawn a child thread from Main Kira for [userText].
     * Defaults true for custom gates; production `TurnRouter` returns true only when a Decision Model is configured.
     */
    suspend fun maySpawnThread(spaceId: SpaceId, userText: String): Boolean = true

    /**
     * Whether [ConversationEngine] should prefetch the user query embedding concurrently alongside [decideForTurn]
     * (e.g. while a Decision Model classifies a turn in a space with saved memories). Defaults false.
     */
    suspend fun shouldPrefetchQueryEmbedding(spaceId: SpaceId, userText: String): Boolean = false
}

/**
 * Rewrites a personal question whose own words found no memory into search queries that may (Arabic memory option 2,
 * "selective AI query rewriting for hard cases only"). Asked only when a turn needs memory and its first search
 * found none, so ordinary turns make no extra model call. The orchestrator layer implements it with the planner model.
 */
fun interface MemoryQueryRewriter {
    suspend fun rewrite(chatId: ChatId, userText: String): List<String>

    /** Turn-aware overload carrying [triggerMessageId] so rewrite usage correlates to the user turn. */
    suspend fun rewriteForTurn(chatId: ChatId, userText: String, triggerMessageId: MessageId?): List<String> =
        rewrite(chatId, userText)
}

/** Direct single-step provider turn executor using [ContextAssembler] and context-window budgeting. */
class DirectProviderTurnExecutor(
    private val dialects: DialectPortResolver,
    private val attachments: AttachmentSource? = null,
    /** A reply that sends nothing for this long ends as a network failure, so the user can retry it. */
    private val streamIdleMillis: Long = STREAM_IDLE_MILLIS,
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
        val activeHistory = ActiveBranchResolver.resolve(
            history.filter { it.state == MessageState.COMPLETE || it.id == userMessage.id },
            userMessage.id,
        )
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
    ): Flow<InferenceEvent> {
        val port = when (val p = dialects.requirePort(route.account.dialect)) {
            is Outcome.Failure -> return flow { emit(InferenceEvent.Failed(p.error)) }
            is Outcome.Success -> p.value
        }
        return flow {
            val messages = when (val built = InferenceHistory.build(prepared.historyMessages, route, attachments, userMessage.id)) {
                is Outcome.Success -> built.value.toMutableList()
                is Outcome.Failure -> {
                    emit(InferenceEvent.Failed(built.error))
                    return@flow
                }
            }
            val lastUserIdx = messages.indexOfLast { it.role == MessageRole.USER }
            if (lastUserIdx > 0) {
                messages[lastUserIdx - 1] = messages[lastUserIdx - 1].copy(cacheBreakpoint = true)
            }
            val req = InferenceRequest(
                route = route.route,
                account = route.account,
                systemPrompt = prepared.systemPrompt,
                messages = messages,
                cachePlan = setOf(CacheBreakpoint.SYSTEM, CacheBreakpoint.TOOLS, CacheBreakpoint.HISTORY_PREFIX),
                promptCacheKey = chatId.value,
            )
            emitAll(port.stream(req).failWhenIdle(streamIdleMillis))
        }
    }
}

/** A file already saved in the space's encrypted attachment store, to send with a message (T-R1-CORE-05). */
data class OutgoingAttachment(val sha256: String, val fileName: String, val mimeType: String)

data class SendResult(
    val userMessage: Message,
    val assistantMessage: Message?,
    val budgetWarning: BudgetCheck.Warn? = null,
    val queuedOffline: Boolean = false,
    /** Non-null when a Main Kira turn auto-spawned a focused child thread. */
    val spawnedThreadId: ChatId? = null,
)

/**
 * Conversation engine: idempotent persist-before-network send, 1.5 s streaming checkpoints,
 * immediate cancel -> `stopped`, retry/regenerate/edit-branch, offline queue and crash recovery
 * (T-R1-CORE-03, architecture §5.4 & §8, AT-CHAT-01/03/04/07).
 */
class ConversationEngine(
    private val store: KiraStore,
    private val routeSelector: RouteResolver,
    private val turnExecutor: TurnExecutor,
    private val usageService: UsageRecorder,
    private val budgetGuard: BudgetChecker,
    private val scope: CoroutineScope,
    private val clock: KiraClock = KiraClock.System,
    private val checkpointIntervalMillis: Long = DEFAULT_CHECKPOINT_INTERVAL_MS,
    private val io: CoroutineDispatcher = storeDispatcher,
    private val isOnline: () -> Boolean = { true },
    private val retriever: MemoryRetriever? = null,
    /** Skips retrieval on turns that need none, such as small talk; null retrieves for every turn. */
    private val retrievalGate: RetrievalGate? = null,
    /**
     * Embeds a memory query on the user's embedding route (T-R1-MEM-04), so retrieval also matches by meaning ("my
     * boss" finds "manager"). Null, or a null result, keeps retrieval FTS only.
     */
    private val queryEmbedder: (suspend (query: String, spaceId: SpaceId) -> Pair<String, FloatArray>?)? = null,
    /** Optional turn-correlated query embedder carrying [ChatId] and [MessageId] for per-turn cost attribution. */
    private val turnQueryEmbedder: (suspend (query: String, spaceId: SpaceId, chatId: ChatId, triggerMessageId: MessageId?) -> Pair<String, FloatArray>?)? = null,
    /** Optional batched multi-query embedder sending all queries for a retrieval pass in a single HTTP request. */
    private val turnQueryBatchEmbedder: (suspend (queries: List<String>, spaceId: SpaceId, chatId: ChatId, triggerMessageId: MessageId?) -> Pair<String, List<FloatArray?>>?)? = null,
    /** Hard cases only: rewrites a question whose first memory search found nothing (see [MemoryQueryRewriter]). */
    private val queryRewriter: MemoryQueryRewriter? = null,
    /** The device's timezone: every turn tells the model the local date and time, so "tomorrow at 9" has a date. */
    private val timeZoneProvider: () -> TimeZone = { TimeZone.currentSystemDefault() },
    /** Optional Space-scoped document RAG lookup returning cited excerpts for the current turn (Phase 3B). */
    private val knowledgeSearch: ((SpaceId, String) -> List<String>)? = null,
    /** Optional per-turn Life Hub context (existing categories, matching open/pinned items, stale items). */
    private val lifeHubContextProvider: ((SpaceId, String, Long) -> String?)? = null,
    /** Optional prefix-stable Space-scoped skills block injected into Layer 3 (`## Space Instructions`). */
    private val spaceSkillsProvider: ((SpaceId) -> String?)? = null,
    /**
     * Optional model-backed rolling context compactor invoked when conversation history rolls over
     * the configured context window (or manually via `/compact`), preserving early facts & decisions.
     */
    private val contextCompactor: (suspend (spaceId: SpaceId, chatId: ChatId, previousSummary: String?, newlyEvicted: List<Message>) -> String?)? = null,
    /**
     * Optional encrypted attachment saver used when an image-generation model (e.g. Nano Banana 3)
     * returns inline image bytes during a turn. Returns the stored attachment SHA-256 on success.
     */
    private val generatedImageSaver: (suspend (spaceId: SpaceId, mimeType: String, bytes: ByteArray) -> String?)? = null,
    /**
     * Estimates active tool-schema input tokens for [spaceId]/[chatId]/[userText] so [BudgetChecker] and
     * diagnostics include tool JSON declarations (fixing the 45x prompt token undercount).
     */
    private val toolTokenEstimator: (suspend (spaceId: SpaceId, chatId: ChatId, userText: String) -> Long)? = null,
) {
    private val activeLock = SimpleLock()
    private val activeTurns = mutableMapOf<ChatId, ActiveTurn>()
    private val activeCompactions = mutableMapOf<ChatId, Job>()
    private val lastFailureDetails = mutableMapOf<ChatId, String>()
    private val _streamingChats = MutableStateFlow<Set<ChatId>>(emptySet())
    val streamingChats: StateFlow<Set<ChatId>> = _streamingChats.asStateFlow()

    /** Returns the redacted error detail from the most recent failed turn in [chatId], if any. */
    fun lastErrorDetail(chatId: ChatId): String? = activeLock.withLock { lastFailureDetails[chatId] }

    private val _liveReplies = MutableStateFlow<Map<String, String>>(emptyMap())

    /**
     * The text of each reply still streaming, by assistant message id, as it arrives (T-R1-CORE-03: UI-observed token
     * latency ≤ 50 ms after provider bytes arrive). The store holds the same text only at its 1.5 s durability
     * checkpoints. A reply leaves this map once the store holds its final text.
     */
    val liveReplies: StateFlow<Map<String, String>> = _liveReplies.asStateFlow()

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
        attachments: List<OutgoingAttachment> = emptyList(),
        /** The recording behind a voice message (AT-VMSG-01). The model gets the reviewed [text], not the audio. */
        voiceClip: OutgoingAttachment? = null,
        /** Allows auto-spawning a focused child thread when sending in Main Kira. */
        allowSpawn: Boolean = true,
    ): Outcome<SendResult> =
        sendTurn(
            spaceId, chatId, text, clientMessageId, explicitRouteId, parentId,
            attachments = attachments, voiceClip = voiceClip, allowSpawn = allowSpawn,
        )

    /** Returns true when [messageId] is excluded from LLM context while staying visible in the chat UI. */
    fun isMessageExcludedFromContext(messageId: MessageId): Boolean =
        store.settings.get(excludedContextKey(messageId)) == "true"

    /** Loads all message IDs excluded from LLM context in a single indexed prefix query (Issue #182). */
    fun excludedContextMessageIds(): Set<String> =
        store.settings.listByPrefix(EXCLUDED_CONTEXT_PREFIX)
            .asSequence()
            .filter { (_, v) -> v == "true" }
            .map { (k, _) -> k.removePrefix(EXCLUDED_CONTEXT_PREFIX) }
            .toHashSet()

    /**
     * Toggles "Exclude from AI context only" for [messageId] (and its paired assistant reply when
     * [includePairedReply] is true and [messageId] is a user message).
     */
    fun setMessageExcludedFromContext(
        chatId: ChatId,
        messageId: MessageId,
        excluded: Boolean,
        includePairedReply: Boolean = false,
    ): List<MessageId> {
        val targets = resolveMessageDeletionTargets(chatId, messageId, includePairedReply)
        for (id in targets) {
            if (excluded) {
                store.settings.put(excludedContextKey(id), "true")
            } else {
                store.settings.delete(excludedContextKey(id))
            }
        }
        return targets
    }

    /**
     * Permanently deletes [messageId] (and its paired assistant reply when [includePairedReply] is true)
     * from both the chat UI and AI context, relinking child `parent_id` pointers cleanly.
     */
    fun deleteMessageFromChat(
        chatId: ChatId,
        messageId: MessageId,
        includePairedReply: Boolean = false,
    ): List<MessageId> {
        val targets = resolveMessageDeletionTargets(chatId, messageId, includePairedReply)
        val anchorKey = contextAnchorKey(chatId)
        val anchorId = store.settings.get(anchorKey)
        for (id in targets.reversed()) {
            store.settings.deleteQuiet(excludedContextKey(id))
            if (anchorId == id.value) {
                store.settings.deleteQuiet(anchorKey)
            }
            store.messages.deleteMessage(id.value)
        }
        return targets
    }

    private fun resolveMessageDeletionTargets(
        chatId: ChatId,
        messageId: MessageId,
        includePairedReply: Boolean,
    ): List<MessageId> {
        val all = store.messages.list(chatId.value)
        val target = all.firstOrNull { it.id == messageId.value } ?: return emptyList()
        val ids = mutableListOf(MessageId(target.id))
        if (includePairedReply && target.role == MessageRole.USER.wire) {
            all.filter { it.parent_id == target.id && it.role == MessageRole.ASSISTANT.wire }
                .forEach { reply -> ids += MessageId(reply.id) }
        }
        return ids.distinct()
    }

    /**
     * Manually compacts older turns in [chatId] into a persistent rolling summary checkpoint while keeping
     * the most recent [keepRecentTurns] user/assistant pairs verbatim.
     */
    suspend fun compactChat(
        spaceId: SpaceId,
        chatId: ChatId,
        keepRecentTurns: Int = 4,
    ): Outcome<String> = withContext(io) {
        val chat = store.chats.get(chatId.value)
            ?: return@withContext Outcome.Failure(KiraError.InvalidRequest("chat not found"))
        if (chat.incognito != 0L) {
            return@withContext Outcome.Failure(KiraError.Policy("Incognito chats cannot persist compaction summaries"))
        }
        val excludedIds = excludedContextMessageIds()
        val all = store.read {
            val partsByMessage = store.messages.partsForChat(chatId.value).groupBy { it.message_id }
            store.messages.list(chatId.value).map { it.toModel(partsByMessage[it.id].orEmpty()) }
        }.filter { it.state == MessageState.COMPLETE && it.id.value !in excludedIds }
        val leaf = all.lastOrNull()
            ?: return@withContext Outcome.Failure(KiraError.InvalidRequest("No messages to compact"))
        val branch = ActiveBranchResolver.resolve(all, leaf.id)
        val keepMessages = (keepRecentTurns.coerceAtLeast(1) * 2).coerceAtMost(branch.size)
        val splitIdx = (branch.size - keepMessages).coerceAtLeast(0)
        if (splitIdx == 0) {
            return@withContext Outcome.Success("Conversation is already compact (${branch.size} messages).")
        }
        var anchorIdx = splitIdx
        if (anchorIdx < branch.lastIndex &&
            branch[anchorIdx].role == MessageRole.ASSISTANT &&
            branch[anchorIdx + 1].role == MessageRole.USER
        ) {
            anchorIdx++
        }
        val toCompact = branch.subList(0, anchorIdx)
        val anchorId = branch[anchorIdx].id.value
        val existingSummary = store.settings.get(rollingSummaryKey(chatId))
        val compacted = compactEvictedHistory(spaceId, chatId, existingSummary, toCompact)
            ?: return@withContext Outcome.Failure(KiraError.Unknown("Compaction produced an empty summary"))
        store.settings.putQuiet(contextAnchorKey(chatId), anchorId)
        store.settings.putQuiet(compactedUpToKey(chatId), toCompact.last().id.value)
        Outcome.Success(compacted)
    }

    /** Creates a new version of a user turn with the same parent, preserving the prior branch. */
    suspend fun edit(
        spaceId: SpaceId,
        chatId: ChatId,
        messageId: MessageId,
        text: String,
        explicitRouteId: RouteId? = null,
    ): Outcome<SendResult> = withContext(io) {
        val original = store.messages.get(messageId.value)?.takeIf {
            it.chat_id == chatId.value && it.space_id == spaceId.value && it.role == MessageRole.USER.wire
        } ?: return@withContext Outcome.Failure(KiraError.InvalidRequest("user message not found"))
        // An edited prompt keeps the files of the version it replaces.
        val kept = store.messages.parts(original.id).filter { it.kind == PartKind.ATTACHMENT.wire && it.ref != null }
        val mimes = store.messages.attachmentsForChat(spaceId.value, chatId.value).associate { it.sha256 to it.mime }
        sendTurn(
            spaceId, chatId, text, ClientMessageId(store.newId()), explicitRouteId,
            parentId = original.parent_id?.let(::MessageId), versionOf = messageId,
            attachments = kept.mapNotNull { part -> mimes[part.ref]?.let { OutgoingAttachment(part.ref!!, part.body, it) } },
        )
    }

    private suspend fun sendTurn(
        spaceId: SpaceId,
        chatId: ChatId,
        text: String,
        clientMessageId: ClientMessageId,
        explicitRouteId: RouteId?,
        parentId: MessageId?,
        versionOf: MessageId? = null,
        attachments: List<OutgoingAttachment> = emptyList(),
        voiceClip: OutgoingAttachment? = null,
        allowSpawn: Boolean = true,
    ): Outcome<SendResult> = withContext(io) {
        if (text.isBlank() && attachments.isEmpty()) {
            return@withContext Outcome.Failure(KiraError.InvalidRequest("message text is blank"))
        }
        val chat = store.chats.get(chatId.value)?.takeIf { it.space_id == spaceId.value }
            ?: return@withContext Outcome.Failure(KiraError.InvalidRequest("chat not found in space"))
        val space = store.spaces.get(spaceId.value)
            ?: return@withContext Outcome.Failure(KiraError.InvalidRequest("space not found"))

        // Cancel and join any in-flight stream in this chat before starting a new turn (Issue #25).
        cancel(chatId)

        val resolvedParentId = when {
            parentId != null -> store.messages.get(parentId.value)
                ?.takeIf { it.chat_id == chatId.value && it.space_id == spaceId.value }?.id
                ?: return@withContext Outcome.Failure(KiraError.InvalidRequest("parent message not found"))
            versionOf != null -> null
            else -> store.messages.list(chatId.value).lastOrNull { it.state == MessageState.COMPLETE.wire }?.id
        }

        val insertResult = store.messages.insertUserMessage(
            chatId = chatId.value,
            clientMsgId = clientMessageId.value,
            text = text,
            parentId = resolvedParentId,
            versionOf = versionOf?.value,
        )
        if (insertResult is UserMessageInsert.Duplicate) {
            val duplicate = insertResult.message.toModel(store.messages.parts(insertResult.message.id))
            return@withContext Outcome.Success(SendResult(userMessage = duplicate, assistantMessage = null))
        }
        // The files are already encrypted in the attachment store; the message refers to them by hash.
        attachments.forEach { store.messages.attachPart(insertResult.message.id, PartKind.ATTACHMENT.wire, it.fileName, it.sha256) }
        voiceClip?.let { store.messages.attachPart(insertResult.message.id, PartKind.AUDIO.wire, it.fileName, it.sha256) }
        val userMsg = insertResult.message.toModel(store.messages.parts(insertResult.message.id))

        if (!isOnline()) {
            store.messages.transition(userMsg.id.value, MessageState.SENDING.wire, MessageState.QUEUED.wire)
            val queued = store.messages.get(userMsg.id.value)!!.toModel(store.messages.parts(userMsg.id.value))
            return@withContext Outcome.Success(SendResult(userMessage = queued, assistantMessage = null, queuedOffline = true))
        }

        val isHomeChat = chat.is_home != 0L
        val incognito = chat.incognito != 0L

        // Fast local route & budget pre-check (< 1 ms, zero network) so missing routes, unsupported attachments,
        // or hard budget limits fail immediately before inserting a streaming assistant placeholder.
        val preliminaryCandidates = when (
            val r = selectRouteChain(
                spaceId = spaceId,
                chatId = chatId,
                userMsg = userMsg,
                explicitRouteId = explicitRouteId,
                spaceDefault = space.default_route_id,
                complexity = TurnComplexity.COMPLEX_MAIN,
            )
        ) {
            is Outcome.Failure -> {
                store.messages.transition(userMsg.id.value, MessageState.SENDING.wire, MessageState.FAILED.wire, r.error.messageKey)
                return@withContext r
            }
            is Outcome.Success -> r.value
        }
        val preliminaryResolved = preliminaryCandidates.first()
        val quickEstTokens = ((text.length + (space.instructions?.length ?: 0)) / 4L).coerceAtLeast(100L)
        val quickEstMicros = CostCalculator.estimateMaxCostMicros(
            estimatedInputTokens = quickEstTokens,
            maxOutputTokens = preliminaryResolved.capabilities.maxOutputTokens.toLong().coerceAtMost(4_096L),
            pricing = preliminaryResolved.pricing,
        )
        val budgetWarning = when (val check = budgetGuard.evaluate(preliminaryResolved.account.id, quickEstMicros)) {
            is BudgetCheck.Blocked -> {
                store.messages.transition(userMsg.id.value, MessageState.SENDING.wire, MessageState.FAILED.wire, "budget_exceeded")
                return@withContext Outcome.Failure(KiraError.Policy("spending budget limit exceeded"))
            }
            is BudgetCheck.Warn -> check
            BudgetCheck.Allowed -> null
        }

        // Only Main Kira with an active Decision Model gate can auto-spawn a child thread. For every other turn,
        // commit the user bubble + initial STREAMING assistant row immediately so the UI updates on frame 1 and
        // run retrieval, complexity route selection, and context assembly inside the background streaming job.
        val isSyntheticPrompt = clientMessageId.value.startsWith("spawn-init:") || clientMessageId.value.startsWith("relay:")
        val gate = retrievalGate
        val canAutoSpawn = !isSyntheticPrompt && isHomeChat && !incognito && allowSpawn && versionOf == null &&
            gate != null && gate.maySpawnThread(spaceId, text)

        if (canAutoSpawn && gate != null) {
            val trimmedText = text.trim()
            val prefetchedEmb = if (
                retriever != null &&
                trimmedText.isNotEmpty() &&
                (turnQueryEmbedder != null || queryEmbedder != null) &&
                gate.shouldPrefetchQueryEmbedding(spaceId, text)
            ) {
                scope.async(io) { embed(trimmedText, spaceId, chatId, userMsg.id) }
            } else {
                null
            }
            val decision = try {
                gate.decideForTurn(spaceId, chatId, text, userMsg.id, isHomeChat = true, incognito = false)
            } catch (e: CancellationException) {
                prefetchedEmb?.cancel()
                throw e
            }
            if (!decision.memory) prefetchedEmb?.cancel()

            if (decision.spawnThread) {
                val threadTitle = decision.suggestedThreadTitle?.trim()?.takeIf { it.isNotEmpty() }
                    ?: TitleService.heuristicTitle(text)
                val childChat = store.chats.createThread(
                    spaceId = spaceId.value,
                    parentChatId = chatId.value,
                    spawnSourceMessageId = userMsg.id.value,
                    title = threadTitle,
                    titleSource = "auto",
                    threadStatus = ThreadStatus.RUNNING.wire,
                )
                val childChatId = ChatId(childChat.id)
                val childInsert = store.messages.insertUserMessage(
                    chatId = childChat.id,
                    clientMsgId = "spawn:${userMsg.id.value}:${store.newId()}",
                    text = text,
                    parentId = null,
                )
                val childUserRow = childInsert.message
                attachments.forEach { store.messages.attachPart(childUserRow.id, PartKind.ATTACHMENT.wire, it.fileName, it.sha256) }
                voiceClip?.let { store.messages.attachPart(childUserRow.id, PartKind.AUDIO.wire, it.fileName, it.sha256) }
                store.messages.transition(userMsg.id.value, MessageState.SENDING.wire, MessageState.COMPLETE.wire)
                store.messages.transition(childUserRow.id, MessageState.SENDING.wire, MessageState.COMPLETE.wire)
                val committedHomeUser = store.messages.get(userMsg.id.value)!!.toModel(store.messages.parts(userMsg.id.value))
                val committedChildUser = store.messages.get(childUserRow.id)!!.toModel(store.messages.parts(childUserRow.id))
                gate.carryPlan(chatId, childChatId)
                val assistant = startAssistantStream(
                    spaceId = spaceId,
                    chatId = childChatId,
                    userMessage = committedChildUser,
                    preliminaryCandidates = preliminaryCandidates,
                    spaceInstructions = space.instructions,
                    spaceDefaultRouteId = space.default_route_id,
                    explicitRouteId = explicitRouteId,
                    incognito = false,
                    isHomeChat = false,
                    assistantClientMsgId = "reply:${childUserRow.id}:${store.newId()}",
                    versionOf = null,
                    isThreadChat = true,
                    precomputedDecision = decision,
                    prefetchedEmbedding = prefetchedEmb,
                )
                return@withContext Outcome.Success(
                    SendResult(
                        userMessage = committedHomeUser,
                        assistantMessage = assistant,
                        budgetWarning = budgetWarning,
                        spawnedThreadId = childChatId,
                    ),
                )
            }

            store.messages.transition(userMsg.id.value, MessageState.SENDING.wire, MessageState.COMPLETE.wire)
            val committedUser = store.messages.get(userMsg.id.value)!!.toModel(store.messages.parts(userMsg.id.value))
            val assistant = startAssistantStream(
                spaceId = spaceId,
                chatId = chatId,
                userMessage = committedUser,
                preliminaryCandidates = preliminaryCandidates,
                spaceInstructions = space.instructions,
                spaceDefaultRouteId = space.default_route_id,
                explicitRouteId = explicitRouteId,
                incognito = false,
                isHomeChat = true,
                assistantClientMsgId = "reply:${userMsg.id.value}:${store.newId()}",
                versionOf = null,
                isThreadChat = false,
                precomputedDecision = decision,
                prefetchedEmbedding = prefetchedEmb,
            )
            return@withContext Outcome.Success(
                SendResult(userMessage = committedUser, assistantMessage = assistant, budgetWarning = budgetWarning),
            )
        }

        store.messages.transition(userMsg.id.value, MessageState.SENDING.wire, MessageState.COMPLETE.wire)
        val committedUser = store.messages.get(userMsg.id.value)!!.toModel(store.messages.parts(userMsg.id.value))
        val assistant = startAssistantStream(
            spaceId = spaceId,
            chatId = chatId,
            userMessage = committedUser,
            preliminaryCandidates = preliminaryCandidates,
            spaceInstructions = space.instructions,
            spaceDefaultRouteId = space.default_route_id,
            explicitRouteId = explicitRouteId,
            incognito = incognito,
            isHomeChat = isHomeChat,
            assistantClientMsgId = "reply:${userMsg.id.value}:${store.newId()}",
            versionOf = null,
            isThreadChat = !isHomeChat,
            precomputedDecision = if (isSyntheticPrompt) RetrievalDecision(memory = false, rewriteAllowed = false) else null,
        )
        Outcome.Success(SendResult(userMessage = committedUser, assistantMessage = assistant, budgetWarning = budgetWarning))
    }

    /**
     * Brings a spawned child thread back inline into its parent `Main Kira` chat (1-tap "Keep in Main").
     * If the child thread already produced an assistant reply, copies that reply inline under the original
     * `spawn_source_message_id` and archives the child thread. Otherwise cancels the child thread, archives it,
     * and runs the reply inline in the parent chat.
     */
    suspend fun keepThreadInMain(
        spaceId: SpaceId,
        threadChatId: ChatId,
        explicitRouteId: RouteId? = null,
    ): Outcome<Message?> = withContext(io) {
        val threadChat = store.chats.get(threadChatId.value)?.takeIf { it.space_id == spaceId.value }
            ?: return@withContext Outcome.Failure(KiraError.InvalidRequest("thread not found"))
        val parentChatId = threadChat.parent_chat_id?.let(::ChatId)
            ?: return@withContext Outcome.Failure(KiraError.InvalidRequest("chat is not a spawned thread"))
        val sourceMessageId = threadChat.spawn_source_message_id?.let(::MessageId)
            ?: return@withContext Outcome.Failure(KiraError.InvalidRequest("thread has no source message"))

        cancel(threadChatId)
        val latestAssistant = store.messages.list(threadChatId.value)
            .lastOrNull { it.role == MessageRole.ASSISTANT.wire }
            ?.let { it.toModel(store.messages.parts(it.id)) }
        // Deny any lingering awaiting_approval effects on the archived thread so Inbox cards don't resume into it.
        val threadRunIds = store.runs.forChat(threadChatId.value).mapTo(mutableSetOf()) { it.id }
        if (threadRunIds.isNotEmpty()) {
            store.effects.inState("awaiting_approval")
                .filter { it.run_id in threadRunIds }
                .forEach { eff ->
                    runCatching { store.effects.transition(eff.id, "awaiting_approval", "denied", "kept in main") }
                }
        }
        store.chats.archive(threadChatId.value)

        if (latestAssistant != null && latestAssistant.state == MessageState.COMPLETE && latestAssistant.text.isNotBlank()) {
            val inlineRow = store.messages.startAssistant(
                chatId = parentChatId.value,
                parentId = sourceMessageId.value,
                routeId = latestAssistant.routeId,
                clientMsgId = "keep-in-main:${threadChat.id}",
            )
            if (inlineRow.state == MessageState.STREAMING.wire) {
                store.messages.checkpoint(inlineRow.id, 0L, PartKind.TEXT.wire, latestAssistant.text)
                store.messages.transition(inlineRow.id, MessageState.STREAMING.wire, MessageState.COMPLETE.wire)
            }
            val committed = store.messages.get(inlineRow.id)!!.toModel(store.messages.parts(inlineRow.id))
            return@withContext Outcome.Success(committed)
        }

        when (val retried = retry(spaceId, parentChatId, sourceMessageId, explicitRouteId = explicitRouteId)) {
            is Outcome.Success -> Outcome.Success(retried.value)
            is Outcome.Failure -> retried
        }
    }

    /** Retries or regenerates a reply for [userMessageId], enforcing [BudgetChecker] and recording `version_of` (Issues #18, #21, #25). */
    suspend fun retry(
        spaceId: SpaceId,
        chatId: ChatId,
        userMessageId: MessageId,
        explicitRouteId: RouteId? = null,
    ): Outcome<Message> = withContext(io) {
        cancel(chatId)
        val space = store.spaces.get(spaceId.value)
            ?: return@withContext Outcome.Failure(KiraError.InvalidRequest("space not found"))
        val chat = store.chats.get(chatId.value)?.takeIf { it.space_id == spaceId.value }
            ?: return@withContext Outcome.Failure(KiraError.InvalidRequest("chat not found in space"))
        val userRow = store.messages.get(userMessageId.value)
            ?.takeIf { it.chat_id == chatId.value && it.space_id == spaceId.value && it.role == MessageRole.USER.wire }
            ?: return@withContext Outcome.Failure(KiraError.InvalidRequest("user message not found"))
        val userMsg = userRow.toModel(store.messages.parts(userRow.id))
        val incognito = chat.incognito != 0L
        val preliminaryCandidates = when (
            val r = selectRouteChain(
                spaceId = spaceId,
                chatId = chatId,
                userMsg = userMsg,
                explicitRouteId = explicitRouteId,
                spaceDefault = space.default_route_id,
                complexity = TurnComplexity.COMPLEX_MAIN,
            )
        ) {
            is Outcome.Failure -> return@withContext r
            is Outcome.Success -> r.value
        }
        val resolved = preliminaryCandidates.first()
        val quickEstTokens = ((userMsg.text.length + (space.instructions?.length ?: 0)) / 4L).coerceAtLeast(100L)
        val estimatedMicros = CostCalculator.estimateMaxCostMicros(
            estimatedInputTokens = quickEstTokens,
            maxOutputTokens = resolved.capabilities.maxOutputTokens.toLong().coerceAtMost(4_096L),
            pricing = resolved.pricing,
        )
        if (budgetGuard.evaluate(resolved.account.id, estimatedMicros) is BudgetCheck.Blocked) {
            return@withContext Outcome.Failure(KiraError.Policy("spending budget limit exceeded"))
        }
        if (userMsg.state == MessageState.QUEUED || userMsg.state == MessageState.SENDING || userMsg.state == MessageState.FAILED || userMsg.state == MessageState.INTERRUPTED) {
            store.messages.transition(userMsg.id.value, userMsg.state.wire, MessageState.COMPLETE.wire)
        }
        val allMessages = store.messages.list(chatId.value)
        val previousReplyRow = allMessages
            .lastOrNull { it.role == MessageRole.ASSISTANT.wire && it.parent_id == userMsg.id.value }
        val resumedToolsBlock = previousReplyRow?.let { prev ->
            store.settings.get(partialToolsReceiptKey(MessageId(prev.id)))
                ?.takeIf { it.isNotBlank() }
        }
        // Avoid polluting `< 1/4 .. 4/4 >` with empty 0-token Interrupted/Failed sibling ghosts when retrying a pre-token drop.
        val previousReplyId = if (previousReplyRow != null && resumedToolsBlock == null &&
            (previousReplyRow.state == MessageState.INTERRUPTED.wire || previousReplyRow.state == MessageState.FAILED.wire) &&
            store.messages.parts(previousReplyRow.id).none { it.kind == PartKind.TEXT.wire && it.body.isNotBlank() }
        ) {
            val inheritedVersionOf = previousReplyRow.version_of
            runCatching { store.messages.deleteMessage(previousReplyRow.id) }
            inheritedVersionOf
        } else {
            previousReplyRow?.id
        }
        val assistant = startAssistantStream(
            spaceId = spaceId,
            chatId = chatId,
            userMessage = userMsg.copy(state = MessageState.COMPLETE),
            preliminaryCandidates = preliminaryCandidates,
            spaceInstructions = space.instructions,
            spaceDefaultRouteId = space.default_route_id,
            explicitRouteId = explicitRouteId,
            incognito = incognito,
            isHomeChat = false,
            assistantClientMsgId = "retry:${userMsg.id.value}:${store.newId()}",
            versionOf = previousReplyId,
            isThreadChat = chat.is_home == 0L,
            trailingVolatileBlock = resumedToolsBlock,
        )
        Outcome.Success(assistant)
    }

    /**
     * Continues a turn after the user approved one or more proposed read/web effects (such as `web.search` or
     * `web.url_read`). Reuses the original user prompt without inserting a synthetic user bubble and injects the
     * approved outputs as a volatile untrusted context suffix so Kira immediately delivers the real answer.
     */
    suspend fun continueAfterEffects(
        spaceId: SpaceId,
        chatId: ChatId,
        userMessageId: MessageId,
        approvedResultsBlock: String,
        explicitRouteId: RouteId? = null,
        resumeAssistantMessageId: MessageId? = null,
    ): Outcome<Message> = withContext(io) {
        if (approvedResultsBlock.isBlank()) {
            return@withContext Outcome.Failure(KiraError.InvalidRequest("approved results block is blank"))
        }
        cancel(chatId)
        val space = store.spaces.get(spaceId.value)
            ?: return@withContext Outcome.Failure(KiraError.InvalidRequest("space not found"))
        val chat = store.chats.get(chatId.value)?.takeIf { it.space_id == spaceId.value }
            ?: return@withContext Outcome.Failure(KiraError.InvalidRequest("chat not found in space"))
        val userRow = store.messages.get(userMessageId.value)
            ?.takeIf { it.chat_id == chatId.value && it.space_id == spaceId.value && it.role == MessageRole.USER.wire }
            ?: return@withContext Outcome.Failure(KiraError.InvalidRequest("user message not found"))
        val userMsg = userRow.toModel(store.messages.parts(userRow.id))
        val incognito = chat.incognito != 0L
        val preliminaryCandidates = when (
            val r = selectRouteChain(
                spaceId = spaceId,
                chatId = chatId,
                userMsg = userMsg,
                explicitRouteId = explicitRouteId,
                spaceDefault = space.default_route_id,
                complexity = TurnComplexity.COMPLEX_MAIN,
            )
        ) {
            is Outcome.Failure -> return@withContext r
            is Outcome.Success -> r.value
        }
        val resolved = preliminaryCandidates.first()
        val quickEstTokens = ((userMsg.text.length + approvedResultsBlock.length + (space.instructions?.length ?: 0)) / 4L).coerceAtLeast(100L)
        val estimatedMicros = CostCalculator.estimateMaxCostMicros(
            estimatedInputTokens = quickEstTokens,
            maxOutputTokens = resolved.capabilities.maxOutputTokens.toLong().coerceAtMost(4_096L),
            pricing = resolved.pricing,
        )
        if (budgetGuard.evaluate(resolved.account.id, estimatedMicros) is BudgetCheck.Blocked) {
            return@withContext Outcome.Failure(KiraError.Policy("spending budget limit exceeded"))
        }
        val targetResumeId = resumeAssistantMessageId
            ?: store.messages.list(chatId.value)
                .lastOrNull { it.role == MessageRole.ASSISTANT.wire && it.parent_id == userMsg.id.value }
                ?.id
                ?.let(::MessageId)
        // Continue in-place on the existing assistant message (preserving pre-pause text, tool worklog,
        // and cost) instead of forking a spurious `< 1/2 >` version branch.
        val assistant = startAssistantStream(
            spaceId = spaceId,
            chatId = chatId,
            userMessage = userMsg.copy(state = MessageState.COMPLETE),
            preliminaryCandidates = preliminaryCandidates,
            spaceInstructions = space.instructions,
            spaceDefaultRouteId = space.default_route_id,
            explicitRouteId = explicitRouteId,
            incognito = incognito,
            isHomeChat = false,
            assistantClientMsgId = "approved-continue:${userMsg.id.value}:${store.newId()}",
            versionOf = null,
            resumeAssistantMessageId = targetResumeId,
            isThreadChat = chat.is_home == 0L,
            trailingVolatileBlock = approvedResultsBlock,
        )
        Outcome.Success(assistant)
    }

    /**
     * Continues an assistant turn that paused gracefully after reaching the step budget (`STEP_LIMIT_CONTINUE_CODE`).
     * Reuses the original user prompt without adding a synthetic user bubble and injects the paused assistant's
     * progress summary so the model picks up directly from where it left off.
     */
    suspend fun continueAfterStepLimit(
        spaceId: SpaceId,
        chatId: ChatId,
        pausedAssistantMessageId: MessageId,
        explicitRouteId: RouteId? = null,
        marathon: Boolean = false,
    ): Outcome<Message> = withContext(io) {
        val pausedRow = store.messages.get(pausedAssistantMessageId.value)
            ?.takeIf { it.chat_id == chatId.value && it.space_id == spaceId.value && it.role == MessageRole.ASSISTANT.wire }
            ?: return@withContext Outcome.Failure(KiraError.InvalidRequest("paused assistant message not found"))
        val userMsgId = pausedRow.parent_id?.let(::MessageId)
            ?: return@withContext Outcome.Failure(KiraError.InvalidRequest("paused message has no parent user message"))
        val pausedText = store.messages.parts(pausedRow.id)
            .filter { it.kind == PartKind.TEXT.wire }
            .joinToString("\n") { it.body }
            .trim()
        val continuationBlock = buildString {
            if (marathon) {
                appendLine("## Step-Budget Continuation (User Tapped Continue Until Finished)")
                appendLine("[MARATHON_CONTINUE_UNTIL_FINISHED]")
                appendLine("The user tapped Continue until finished to run this task to completion without per-batch step pauses. Do NOT repeat steps already completed or loop on identical failing calls; pick up cleanly from your progress below and finish the entire task:")
            } else {
                appendLine("## Step-Budget Continuation (User Tapped Continue)")
                appendLine("The user tapped Continue to resume the task from where you paused after the previous step budget. Do NOT repeat steps already completed; pick up cleanly from your progress below and finish the remaining work:")
            }
            if (pausedText.isNotEmpty()) {
                appendLine("<previous_progress>")
                appendLine(pausedText.take(3_000))
                appendLine("</previous_progress>")
            }
        }.trim()
        continueAfterEffects(
            spaceId = spaceId,
            chatId = chatId,
            userMessageId = userMsgId,
            approvedResultsBlock = continuationBlock,
            explicitRouteId = explicitRouteId,
            resumeAssistantMessageId = pausedAssistantMessageId,
        )
    }

    /**
     * Cancels any active stream in [chatId], closes the HTTP stream, and guarantees every stuck
     * `streaming` / `sending` message row in [chatId] transitions to `stopped` even if the job is
     * slow to unwind or was already dropped from [activeTurns].
     */
    suspend fun cancel(chatId: ChatId): Boolean {
        val turn = activeLock.withLock {
            val removed = activeTurns.remove(chatId)
            if (removed != null) {
                _streamingChats.value = activeTurns.keys.toSet()
            }
            removed
        }
        if (turn != null) {
            turn.job.cancel()
            // Wait on the real-time IO dispatcher so virtual-clock tests never cut short NonCancellable flushParts(),
            // while still bounding cancellation wait on a truly hung network/tool call to 1.5 s wall time.
            withContext(io) {
                withTimeoutOrNull(1_500L) { turn.job.join() }
            }
        }
        var cleanedRows = false
        withContext(io) {
            val stuckMessages = store.messages.list(chatId.value).filter {
                it.state == MessageState.STREAMING.wire || it.state == MessageState.SENDING.wire
            }
            for (msg in stuckMessages) {
                cleanedRows = true
                val liveText = _liveReplies.value[msg.id]
                if (!liveText.isNullOrEmpty()) {
                    runCatching { store.messages.checkpoint(msg.id, 0, PartKind.TEXT.wire, liveText) }
                }
                _liveReplies.update { it - msg.id }
                runCatching {
                    store.messages.transition(msg.id, msg.state, MessageState.STOPPED.wire)
                }
            }
            store.runs.forChat(chatId.value)
                .filter { it.state == "running" }
                .forEach { run ->
                    runCatching { store.runs.transition(run.id, "running", "stopped") }
                }
        }
        return turn != null || cleanedRows
    }

    /** Awaits completion of the active stream in [chatId] (primarily for tests and deterministic workflows). */
    suspend fun awaitTurn(chatId: ChatId) {
        val job = activeLock.withLock { activeTurns[chatId]?.job } ?: return
        job.join()
    }

    /** Dispatches queued offline messages younger than 24 h (architecture §12). Returns IDs older than 24 h that need confirmation. */
    suspend fun flushOfflineQueue(
        spaceId: SpaceId,
        chatId: ChatId,
        explicitRouteId: RouteId? = null,
    ): List<MessageId> = withContext(io) {
        if (!isOnline()) return@withContext emptyList()
        val now = clock.nowMillis()
        val queued = store.messages.list(chatId.value)
            .filter { it.space_id == spaceId.value && it.role == MessageRole.USER.wire && it.state == MessageState.QUEUED.wire }
        val stale = mutableListOf<MessageId>()
        for (row in queued) {
            if (now - row.created_at > STALE_QUEUE_MILLIS) {
                stale += MessageId(row.id)
            } else {
                retry(spaceId, chatId, MessageId(row.id), explicitRouteId = explicitRouteId)
            }
        }
        stale
    }

    /**
     * Picks the model for a turn. A turn with files needs a model that reads them (vision for images, PDF input). A
     * manual choice is never switched silently, so a chosen model that can't read the file fails with
     * [ATTACHMENT_NOT_SUPPORTED], as does a turn that no configured model can read.
     *
     * A PDF is the exception (Issue #134): a model that reads PDFs natively is preferred, and without one a text model
     * gets the PDF's locally extracted text. A PDF with no readable text is then refused when the request is built,
     * with the reason, rather than sent empty.
     */
    private fun selectRouteChain(
        spaceId: SpaceId,
        chatId: ChatId,
        userMsg: Message,
        explicitRouteId: RouteId?,
        spaceDefault: String?,
        complexity: TurnComplexity = TurnComplexity.COMPLEX_MAIN,
    ): Outcome<List<ResolvedRoute>> {
        val requirements = requirementsFor(spaceId, chatId, userMsg)
        // HARD INVARIANT: complexity routing to FAST applies ONLY in pure Auto mode with no explicit model,
        // no space default, and no special attachment capability requirements.
        val preferredRole = if (
            explicitRouteId == null &&
            spaceDefault == null &&
            requirements == CapabilityRequirements() &&
            complexity == TurnComplexity.SIMPLE_FAST
        ) {
            ModelRole.FAST
        } else {
            ModelRole.MAIN
        }
        val primary = when (val chosen = selectRoute(requirements, preferredRole, explicitRouteId, spaceDefault)) {
            is Outcome.Failure -> return chosen
            is Outcome.Success -> chosen.value
        }
        if (explicitRouteId != null) return Outcome.Success(listOf(primary))
        val rawChain = routeSelector.selectChain(
            role = preferredRole,
            requirements = requirements,
            explicitRouteId = null,
            spaceDefaultRouteId = spaceDefault?.let(::RouteId),
        ).ifEmpty {
            if (requirements.pdf) {
                routeSelector.selectChain(
                    role = preferredRole,
                    requirements = requirements.copy(pdf = false),
                    explicitRouteId = null,
                    spaceDefaultRouteId = spaceDefault?.let(::RouteId),
                )
            } else {
                emptyList()
            }
        }
        val ordered = buildList {
            add(primary)
            rawChain.forEach { candidate ->
                if (none { it.route.id == candidate.route.id }) add(candidate)
            }
        }
        return Outcome.Success(ordered)
    }

    private fun selectRoute(
        requirements: CapabilityRequirements,
        preferredRole: ModelRole,
        explicitRouteId: RouteId?,
        spaceDefault: String?,
    ): Outcome<ResolvedRoute> {
        fun select(req: CapabilityRequirements) = routeSelector.select(
            role = preferredRole,
            requirements = req,
            explicitRouteId = explicitRouteId,
            spaceDefaultRouteId = spaceDefault?.let(::RouteId),
        )
        val chosen = select(requirements).let { first ->
            if (first is Outcome.Failure && requirements.pdf) select(requirements.copy(pdf = false)) else first
        }
        if (chosen is Outcome.Failure && requirements != CapabilityRequirements() && select(CapabilityRequirements()) is Outcome.Success) {
            return Outcome.Failure(KiraError.InvalidRequest(ATTACHMENT_NOT_SUPPORTED))
        }
        return chosen
    }

    private fun requirementsFor(spaceId: SpaceId, chatId: ChatId, userMsg: Message): CapabilityRequirements {
        val refs = userMsg.parts.filter { it.kind == PartKind.ATTACHMENT }.mapNotNull { it.ref }.toSet()
        if (refs.isEmpty()) return CapabilityRequirements()
        val mimes = store.messages.attachmentsForChat(spaceId.value, chatId.value).filter { it.sha256 in refs }.map { it.mime }
        return InferenceHistory.requirementsFor(mimes)
    }

    private fun hasImageAttachment(spaceId: SpaceId, chatId: ChatId, userMsg: Message): Boolean {
        val refs = userMsg.parts.filter { it.kind == PartKind.ATTACHMENT }.mapNotNull { it.ref }.toSet()
        if (refs.isEmpty()) return false
        return store.messages.attachmentsForChat(spaceId.value, chatId.value)
            .any { it.sha256 in refs && it.mime.startsWith("image/", ignoreCase = true) }
    }

    private fun loadActiveBranch(spaceId: SpaceId, chatId: ChatId, leafUserMessageId: MessageId): List<Message> {
        // One parts query for the whole chat, not one per message: the per-message reads made every turn slower as
        // the chat grew, before the provider saw the request (AT-ORCH-06).
        val (all, childBySourceMsgId, excludedIds) = store.read {
            val partsByMessage = store.messages.partsForChat(chatId.value).groupBy { it.message_id }
            val messages = store.messages.list(chatId.value).map { it.toModel(partsByMessage[it.id].orEmpty()) }
            val children = store.chats.listChildThreads(spaceId.value, chatId.value)
                .mapNotNull { child -> child.spawn_source_message_id?.let { it to child } }
                .toMap()
            Triple(messages, children, excludedContextMessageIds())
        }
        val filteredAll = all.filter { it.state == MessageState.COMPLETE || it.id == leafUserMessageId }
        val branch = ActiveBranchResolver.resolve(filteredAll, leafUserMessageId)
            .filter { m -> m.id == leafUserMessageId || m.id.value !in excludedIds }
        if (childBySourceMsgId.isEmpty()) return branch
        // Pair any unanswered Main Kira prompt that branched into a child thread with a synthetic assistant handoff
        // receipt so later unrelated prompts never re-execute the spawned thread's task in Main Kira.
        val paired = mutableListOf<Message>()
        for (i in branch.indices) {
            val msg = branch[i]
            paired += msg
            if (msg.role == MessageRole.USER && msg.id != leafUserMessageId) {
                val next = branch.getOrNull(i + 1)
                val spawned = childBySourceMsgId[msg.id.value]
                if (spawned != null && next?.role != MessageRole.ASSISTANT) {
                    val title = spawned.title?.takeIf { it.isNotBlank() } ?: "Focused Thread"
                    val summaryPart = spawned.summary_receipt?.trim()?.takeIf { it.isNotEmpty() }
                        ?.let { " Summary: ${it.take(280)}." }.orEmpty()
                    val handoffText =
                        "[Delegated to focused thread \"$title\" (id=${spawned.id}, status=${spawned.thread_status}).$summaryPart " +
                            "Already handled in that separate thread — do NOT re-execute or continue that task in Main Kira unless the user explicitly asks to repeat it here.]"
                    paired += Message(
                        id = MessageId("spawn-handoff:${spawned.id}"),
                        spaceId = spaceId,
                        chatId = chatId,
                        parentId = msg.id,
                        branchRootId = null,
                        versionOf = null,
                        role = MessageRole.ASSISTANT,
                        state = MessageState.COMPLETE,
                        routeId = null,
                        clientMessageId = ClientMessageId("spawn-handoff:${spawned.id}"),
                        errorCode = null,
                        parts = listOf(MessagePart(0, PartKind.TEXT, handoffText, null)),
                        createdAt = spawned.created_at,
                        updatedAt = spawned.updated_at,
                    )
                }
            }
        }
        return paired
    }

    private data class PendingCompaction(
        val spaceId: SpaceId,
        val chatId: ChatId,
        val anchorKey: String,
        val newAnchorId: String,
        val compactedUpToKey: String,
        val existingSummary: String?,
        val newlyEvicted: List<Message>,
        val lastEvictedId: String?,
    )

    private data class PreparedTurn(
        val context: PreparedTurnContext,
        val estimatedInputTokens: Long,
        val pendingAsyncCompaction: PendingCompaction? = null,
    )

    private suspend fun prepareTurnContext(
        spaceId: SpaceId,
        chatId: ChatId,
        spaceInstructions: String?,
        userText: String,
        activeHistory: List<Message>,
        contextWindow: Int,
        incognito: Boolean = false,
        triggerMessageId: MessageId? = null,
        precomputedRetrieval: Retrieval? = null,
        hasImageAttachment: Boolean = false,
        trailingVolatileBlock: String? = null,
    ): PreparedTurn {
        val tStart = kotlin.time.TimeSource.Monotonic.markNow()
        // Ephemeral/incognito chats never read personal memories or write rolling summaries (Phase 3C).
        val profileBlock = if (incognito) {
            ""
        } else {
            val isolated = MemoryIsolation.isIsolated(store, spaceId)
            val activeMemories = store.memories.listVisible(spaceId.value, isolated, MemoryStatus.ACTIVE.wire)
                .map { it.toDomain() }
            ProfileBlockBuilder.build(activeMemories)
        }
        val profileMs = tStart.elapsedNow().inWholeMilliseconds
        val tRet = kotlin.time.TimeSource.Monotonic.markNow()
        val retrieval = precomputedRetrieval ?: if (incognito) {
            Retrieval(emptyList())
        } else {
            retrieveFor(spaceId, chatId, userText, triggerMessageId)
        }
        val docExcerpts = if (incognito || !retrieval.spaceDocs) emptyList() else knowledgeSearch?.invoke(spaceId, userText).orEmpty()
        val lifeHubBlock = if (incognito || !retrieval.lifeHub) null else lifeHubContextProvider?.invoke(spaceId, userText, clock.nowMillis())
        val skillBlock = spaceSkillsProvider?.invoke(spaceId)?.takeIf { it.isNotBlank() }
        val retrievalMs = tRet.elapsedNow().inWholeMilliseconds
        val tAsm = kotlin.time.TimeSource.Monotonic.markNow()
        val parentThreadContext = store.settings.get("thread.parent_context.${chatId.value}")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { "## Parent Thread Context (Background Only — Do Not Quote or Repeat Verbatim)\n$it" }
        val effectiveSpaceInstructions = listOfNotNull(
            spaceInstructions?.trim()?.takeIf { it.isNotEmpty() },
            skillBlock,
            parentThreadContext,
        ).joinToString("\n\n").takeIf { it.isNotEmpty() }

        val contextPreset = ChatContextPreset.fromStorage(store.settings.get(CHAT_CONTEXT_SIZE_SETTING))
        val anchorKey = contextAnchorKey(chatId)
        val summaryKey = rollingSummaryKey(chatId)
        val previousAnchorId = if (incognito) null else store.settings.get(anchorKey)
        // Only apply a persisted rolling summary when a quantized anchor exists; otherwise nothing has been evicted yet.
        val existingSummary = if (incognito || previousAnchorId == null) null else store.settings.get(summaryKey)

        val assembled = ContextAssembler.assemble(
            spaceInstructions = effectiveSpaceInstructions,
            profileBlock = profileBlock,
            rollingSummary = existingSummary,
            recentHistory = activeHistory,
            retrievedMemories = retrieval.memories,
            historySnippets = docExcerpts,
            maxContextTokens = contextWindow,
            contextPreset = contextPreset,
            anchorMessageId = previousAnchorId,
        )

        // Quantized rolling summary: recompute ONLY when anchorMessageId rolls forward.
        // Forensic Audit P3: run normal compaction asynchronously post-turn (0ms blocking TTFT on the critical
        // path); only block synchronously when active history is approaching hard context-window overflow (>=85%).
        val newAnchorId = assembled.newAnchorMessageId
        var pendingCompaction: PendingCompaction? = null
        val stableSystemPrompt = if (!incognito && newAnchorId != previousAnchorId) {
            if (newAnchorId != null && assembled.evictedMessages.isNotEmpty()) {
                val compactedUpTo = store.settings.get(compactedUpToKey(chatId))
                val newlyEvicted = if (!compactedUpTo.isNullOrBlank()) {
                    val idx = assembled.evictedMessages.indexOfFirst { it.id.value == compactedUpTo }
                    if (idx >= 0 && idx < assembled.evictedMessages.lastIndex) {
                        assembled.evictedMessages.subList(idx + 1, assembled.evictedMessages.size)
                    } else if (idx == assembled.evictedMessages.lastIndex) {
                        emptyList()
                    } else {
                        assembled.evictedMessages
                    }
                } else {
                    assembled.evictedMessages
                }
                val activeHistoryTokens = activeHistory.sumOf { (it.text.length / 4L).coerceAtLeast(1L) }
                val hardOverflow = activeHistoryTokens >= (contextWindow.toLong() * 85L / 100L)
                if (newlyEvicted.isEmpty() && !existingSummary.isNullOrBlank()) {
                    store.settings.putQuiet(anchorKey, newAnchorId)
                    assembled.evictedMessages.lastOrNull()?.id?.value?.let { lastEvictedId ->
                        store.settings.putQuiet(compactedUpToKey(chatId), lastEvictedId)
                    }
                    ContextAssembler.buildSystemPrompt(
                        spaceInstructions = effectiveSpaceInstructions,
                        profileBlock = profileBlock,
                        rollingSummary = existingSummary,
                    )
                } else if (hardOverflow) {
                    val summary = compactEvictedHistory(spaceId, chatId, existingSummary, newlyEvicted.ifEmpty { assembled.evictedMessages })
                    store.settings.putQuiet(anchorKey, newAnchorId)
                    assembled.evictedMessages.lastOrNull()?.id?.value?.let { lastEvictedId ->
                        store.settings.putQuiet(compactedUpToKey(chatId), lastEvictedId)
                    }
                    ContextAssembler.buildSystemPrompt(
                        spaceInstructions = effectiveSpaceInstructions,
                        profileBlock = profileBlock,
                        rollingSummary = summary,
                    )
                } else {
                    pendingCompaction = PendingCompaction(
                        spaceId = spaceId,
                        chatId = chatId,
                        anchorKey = anchorKey,
                        newAnchorId = newAnchorId,
                        compactedUpToKey = compactedUpToKey(chatId),
                        existingSummary = existingSummary,
                        newlyEvicted = newlyEvicted.ifEmpty { assembled.evictedMessages },
                        lastEvictedId = assembled.evictedMessages.lastOrNull()?.id?.value,
                    )
                    // Keep the existing rolling summary for this turn so TTFT is never blocked; the async
                    // post-turn compaction persists the fresh checkpoint right after this reply finishes.
                    assembled.systemPrompt
                }
            } else {
                store.settings.deleteQuiet(anchorKey)
                store.settings.deleteQuiet(summaryKey)
                store.settings.deleteQuiet(compactedUpToKey(chatId))
                ContextAssembler.buildSystemPrompt(
                    spaceInstructions = effectiveSpaceInstructions,
                    profileBlock = profileBlock,
                    rollingSummary = null,
                )
            }
        } else {
            assembled.systemPrompt
        }

        val finalSystemPrompt = buildString {
            append(stableSystemPrompt)
            assembled.retrievedContextBlock?.let { block ->
                append("\n\n")
                append(block)
            }
            retrieval.note?.let { note ->
                append("\n\n")
                append(note)
            }
            retrieval.routingHint?.takeIf { it.isNotBlank() }?.let { hint ->
                append("\n\n")
                append(hint)
            }
            lifeHubBlock?.takeIf { it.isNotBlank() }?.let { block ->
                append("\n\n")
                append(block)
            }
            if (hasImageAttachment && !incognito) {
                append("\n\n")
                append(VISION_RECEIPT_LIFE_HUB_HINT)
            }
            // Last, after the cache-stable prefix: keep systemPrompt day-stable across normal turns so
            // provider prompt caches stay warm for 24h; only inject minute-level HH:MM on time/reminder turns.
            append("\n\n")
            append(currentTimeLine(clock.nowMillis(), timeZoneProvider(), includeClockTime = isTimeSensitiveTurn(userText)))
            trailingVolatileBlock?.takeIf { it.isNotBlank() }?.let { extra ->
                append("\n\n")
                append(extra)
            }
        }
        val trimmedHistory = assembled.historyMessages
        val activeToolTokens = toolTokenEstimator?.let { est ->
            runCatching { est(spaceId, chatId, userText) }.getOrDefault(0L)
        } ?: 0L
        val estTokens = estimatePromptTokens(finalSystemPrompt, trimmedHistory, activeToolTokens)
        if (dev.kira.core.logging.KiraLog.deepDebugEnabled) {
            val assembleMs = tAsm.elapsedNow().inWholeMilliseconds
            dev.kira.core.logging.KiraLog.d(
                "Perf",
                "prepare_turn chat=${chatId.value} profile_ms=$profileMs retrieval_ms=$retrievalMs assemble_ms=$assembleMs prompt_chars=${finalSystemPrompt.length} history_msgs=${trimmedHistory.size} tool_tokens=$activeToolTokens est_input_tokens=$estTokens compacted=${assembled.evictedMessages.isNotEmpty()}",
            )
        }
        return PreparedTurn(
            context = PreparedTurnContext(systemPrompt = finalSystemPrompt, historyMessages = trimmedHistory),
            estimatedInputTokens = estTokens,
            pendingAsyncCompaction = pendingCompaction,
        )
    }

    /** Suspends until any active post-turn async compaction for [chatId] finishes (used by tests and shutdown). */
    suspend fun awaitCompaction(chatId: ChatId) {
        activeLock.withLock { activeCompactions[chatId] }?.join()
    }

    private fun scheduleAsyncCompaction(pending: PendingCompaction) {
        val job = scope.launch(io) {
            try {
                compactEvictedHistory(pending.spaceId, pending.chatId, pending.existingSummary, pending.newlyEvicted)
                store.settings.putQuiet(pending.anchorKey, pending.newAnchorId)
                pending.lastEvictedId?.let { lastEvictedId ->
                    store.settings.putQuiet(pending.compactedUpToKey, lastEvictedId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                KiraLog.w("ConversationEngine", "async post-turn compaction failed chat=${pending.chatId.value}: ${t::class.simpleName}: ${t.message}")
            } finally {
                activeLock.withLock {
                    activeCompactions.remove(pending.chatId)
                }
            }
        }
        activeLock.withLock {
            activeCompactions[pending.chatId]?.cancel()
            activeCompactions[pending.chatId] = job
        }
    }

    /**
     * Compacts [newlyEvicted] turns into a structured persistent rolling summary checkpoint (`chat.summary.<chatId>`),
     * merging with [previousSummary] so early facts, entities, decisions, and URLs are retained across
     * multiple context rollovers. Uses the configured Fast/Main [contextCompactor] when online and falls back
     * deterministically when offline or unconfigured.
     */
    private suspend fun compactEvictedHistory(
        spaceId: SpaceId,
        chatId: ChatId,
        previousSummary: String?,
        newlyEvicted: List<Message>,
    ): String? {
        val key = rollingSummaryKey(chatId)
        val compactor = contextCompactor
        val modelSummary = if (compactor != null && isOnline() && newlyEvicted.isNotEmpty()) {
            runCatching {
                withTimeoutOrNull(COMPACTION_TIMEOUT_MS) {
                    compactor.invoke(spaceId, chatId, previousSummary, newlyEvicted)
                }
            }.getOrNull()?.trim()?.take(MAX_COMPACTED_SUMMARY_CHARS)?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        val finalSummary = modelSummary ?: buildDeterministicCompaction(previousSummary, newlyEvicted)
        if (!finalSummary.isNullOrBlank()) {
            store.settings.putQuiet(key, finalSummary)
            return finalSummary
        }
        store.settings.deleteQuiet(key)
        return null
    }

    private fun buildDeterministicCompaction(previousSummary: String?, newlyEvicted: List<Message>): String? {
        val newLines = newlyEvicted.mapNotNull { msg ->
            val snippet = msg.text.replace('\n', ' ').trim().take(160)
            if (snippet.isEmpty()) null else "- ${msg.role.wire}: $snippet"
        }
        val prevLines = previousSummary?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        if (prevLines.isEmpty() && newLines.isEmpty()) return null
        val merged = buildList {
            if (prevLines.isNotEmpty()) {
                addAll(prevLines.take(8))
                if (prevLines.size > 12) {
                    addAll(prevLines.takeLast(4))
                } else if (prevLines.size > 8) {
                    addAll(prevLines.drop(8))
                }
            }
            addAll(newLines.takeLast(12))
        }.distinct()
        return merged.joinToString("\n").take(MAX_COMPACTED_SUMMARY_CHARS).takeIf { it.isNotBlank() }
    }

    /**
     * Memories for this turn. With a [retrievalGate], turns it judges need none (small talk, a question with no
     * personal reference) add only the always-on profile block. A turn that does search uses the planner's queries
     * and always the user's own words as well: the planner writes short English keywords, which miss memories kept in
     * the user's language (memory eval 46876784713: "في أي شركة أعمل الآن؟" searched only "current employer" and
     * "work company", missed the Arabic fact the question itself finds, and the reply said it did not know).
     */
    private class Retrieval(
        val memories: List<RetrievedMemory>,
        val note: String? = null,
        val spaceDocs: Boolean = true,
        val lifeHub: Boolean = true,
        val routingHint: String? = null,
        val spawnThread: Boolean = false,
        val suggestedThreadTitle: String? = null,
        val complexity: TurnComplexity = TurnComplexity.COMPLEX_MAIN,
    )

    /**
     * The text of each memory this space may cite (active ones, and candidates still waiting for the user's
     * confirmation), by id: what a citation's claim is checked against.
     */
    private fun citableMemories(spaceId: SpaceId): Map<String, String> {
        val isolated = MemoryIsolation.isIsolated(store, spaceId)
        return listOf(MemoryStatus.ACTIVE, MemoryStatus.PENDING_CONFIRMATION)
            .flatMap { status -> store.memories.listVisible(spaceId.value, isolated, status.wire) }
            .map { it.toDomain() }
            .associate { it.id to "${it.subject} ${it.predicate} ${it.valueText} ${it.displayText}" }
    }

    /**
     * A turn that needs memory found none with its own words and the planner's: the question may use words no memory
     * shares (a dialect, Franco-Arabic, a synonym). One rewrite call, bounded by [RESCUE_BUDGET_MILLIS], gives new
     * queries; their hits pass the same relevance threshold as any other, so a question with no stored answer still
     * finds nothing. The rewriter never sees memories, only the user's text.
     */
    private fun hasVisibleMemories(spaceId: SpaceId): Boolean =
        store.memories.listVisible(spaceId.value, MemoryIsolation.isIsolated(store, spaceId), MemoryStatus.ACTIVE.wire).isNotEmpty()

    private suspend fun rescue(
        spaceId: SpaceId,
        chatId: ChatId,
        userText: String,
        tried: List<String>,
        triggerMessageId: MessageId?,
    ): List<RetrievedMemory> {
        val retriever = retriever ?: return emptyList()
        val rewriter = queryRewriter ?: return emptyList()
        val extra = try {
            val result = withTimeoutOrNull(RESCUE_BUDGET_MILLIS) {
                rewriter.rewriteForTurn(chatId, userText, triggerMessageId)
            }
            if (result == null) {
                KiraLog.w("ConversationEngine", "memory query rewrite timed out after ${RESCUE_BUDGET_MILLIS}ms chat=${chatId.value}")
            }
            result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            KiraLog.w("ConversationEngine", "memory query rewrite failed chat=${chatId.value}: ${e::class.simpleName}: ${e.message}")
            null
        }
            .orEmpty().map { it.trim() }.filter { it.isNotEmpty() && it !in tried }.distinct().take(MAX_RESCUE_QUERIES)
        if (extra.isEmpty()) return emptyList()
        val embeddings = embedBatch(extra, spaceId, chatId, triggerMessageId)
        return extra.zip(embeddings)
            .flatMap { (query, embedding) -> retriever.retrieve(spaceId, query, embedding, matchAnyTerm = true) }
            .sortedByDescending { it.rrfScore }
            .distinctBy { it.item.id }
            .take(MemoryRetriever.DEFAULT_MAX_RESULTS)
    }

    private suspend fun retrieveFor(
        spaceId: SpaceId,
        chatId: ChatId,
        userText: String,
        triggerMessageId: MessageId? = null,
        isHomeChat: Boolean = false,
        incognito: Boolean = false,
    ): Retrieval {
        val gate = retrievalGate
        val memRetriever = retriever
        if (gate == null) {
            val memories = memRetriever?.retrieve(
                spaceId, userText, embed(userText, spaceId, chatId, triggerMessageId), matchAnyTerm = true,
            ).orEmpty()
            return Retrieval(memories)
        }
        val trimmedUserText = userText.trim()
        val canPrefetchFallback = memRetriever != null &&
            trimmedUserText.isNotEmpty() &&
            gate.shouldPrefetchFallbackMemory(spaceId, userText)
        val canPrefetchEmb = !canPrefetchFallback &&
            memRetriever != null &&
            trimmedUserText.isNotEmpty() &&
            (turnQueryBatchEmbedder != null || turnQueryEmbedder != null || queryEmbedder != null) &&
            gate.shouldPrefetchQueryEmbedding(spaceId, userText)

        return when {
            canPrefetchFallback -> coroutineScope {
                val prefetched = async {
                    memRetriever!!.retrieve(spaceId, trimmedUserText, embed(trimmedUserText, spaceId, chatId, triggerMessageId), matchAnyTerm = true)
                }
                val d = gate.decideForTurn(spaceId, chatId, userText, triggerMessageId, isHomeChat = isHomeChat, incognito = incognito)
                val hits = if (!d.memory) {
                    prefetched.cancel()
                    null
                } else {
                    prefetched.await()
                }
                finishRetrieval(spaceId, chatId, userText, triggerMessageId, d, prefetchedUserHits = hits, prefetchedUserEmbedding = null)
            }
            canPrefetchEmb -> coroutineScope {
                val prefetchedEmb = async { embed(trimmedUserText, spaceId, chatId, triggerMessageId) }
                val d = gate.decideForTurn(spaceId, chatId, userText, triggerMessageId, isHomeChat = isHomeChat, incognito = incognito)
                if (!d.memory) prefetchedEmb.cancel()
                finishRetrieval(spaceId, chatId, userText, triggerMessageId, d, prefetchedUserHits = null, prefetchedUserEmbedding = if (d.memory) prefetchedEmb else null)
            }
            else -> {
                val d = gate.decideForTurn(spaceId, chatId, userText, triggerMessageId, isHomeChat = isHomeChat, incognito = incognito)
                finishRetrieval(spaceId, chatId, userText, triggerMessageId, d, prefetchedUserHits = null, prefetchedUserEmbedding = null)
            }
        }
    }

    private suspend fun finishRetrieval(
        spaceId: SpaceId,
        chatId: ChatId,
        userText: String,
        triggerMessageId: MessageId?,
        decision: RetrievalDecision,
        prefetchedUserHits: List<RetrievedMemory>?,
        prefetchedUserEmbedding: Deferred<Pair<String, FloatArray>?>?,
    ): Retrieval {
        val memRetriever = retriever
        if (!decision.memory || memRetriever == null) {
            prefetchedUserEmbedding?.cancel()
            return Retrieval(
                memories = emptyList(),
                spaceDocs = decision.spaceDocs,
                lifeHub = decision.lifeHub,
                routingHint = decision.routingHint,
                spawnThread = decision.spawnThread,
                suggestedThreadTitle = decision.suggestedThreadTitle,
                complexity = decision.complexity,
            )
        }
        val trimmedUserText = userText.trim()
        val extraQueries = if (prefetchedUserHits != null || prefetchedUserEmbedding != null) {
            decision.queries.map { it.trim() }.filter { it.isNotEmpty() && it != trimmedUserText }.distinct()
        } else {
            (decision.queries + trimmedUserText).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        }
        // Fetch any extra query embeddings concurrently while reusing any prefetched user-query embedding.
        val userHitsFromPrefetchedEmb = if (prefetchedUserEmbedding != null && trimmedUserText.isNotEmpty()) {
            val emb = runCatching { prefetchedUserEmbedding.await() }.getOrNull()
            memRetriever.retrieve(spaceId, trimmedUserText, emb, matchAnyTerm = true)
        } else {
            emptyList()
        }
        val extraFound = if (extraQueries.isEmpty()) {
            emptyList()
        } else {
            val embeddings = embedBatch(extraQueries, spaceId, chatId, triggerMessageId)
            extraQueries.zip(embeddings)
                .flatMap { (query, embedding) -> memRetriever.retrieve(spaceId, query, embedding, matchAnyTerm = true) }
        }
        val found = (extraFound + prefetchedUserHits.orEmpty() + userHitsFromPrefetchedEmb)
            .sortedByDescending { it.rrfScore }
            .distinctBy { it.item.id }
            .take(MemoryRetriever.DEFAULT_MAX_RESULTS)
        val triedQueries = (
            extraQueries + listOfNotNull(trimmedUserText.takeIf { prefetchedUserHits != null || prefetchedUserEmbedding != null })
            ).distinct()
        // The rewrite runs on the planner's route, so it is skipped when that route is paused, failed or off (the
        // latency gate's paused route waited 2.5 s per turn) and when the space holds no memory a rewrite could find
        // (a new user would otherwise pay for a call on every personal question).
        val memories = found.ifEmpty {
            if (!decision.rewriteAllowed || !hasVisibleMemories(spaceId)) emptyList()
            else rescue(spaceId, chatId, userText, triedQueries, triggerMessageId)
        }
        // The turn asked for personal context. When none was found, or the planner that would have searched better
        // did not answer, the model is told so rather than left to fill the gap with a confident guess.
        val note = when {
            memories.isEmpty() -> NO_MEMORY_MATCHED_NOTE
            decision.contextLimited -> LIMITED_MEMORY_SEARCH_NOTE
            else -> null
        }
        return Retrieval(
            memories = memories,
            note = note,
            spaceDocs = decision.spaceDocs,
            lifeHub = decision.lifeHub,
            routingHint = decision.routingHint,
            spawnThread = decision.spawnThread,
            suggestedThreadTitle = decision.suggestedThreadTitle,
            complexity = decision.complexity,
        )
    }

    /** Embeds multiple queries in one batched provider request when [turnQueryBatchEmbedder] is configured. */
    private suspend fun embedBatch(
        queries: List<String>,
        spaceId: SpaceId,
        chatId: ChatId,
        triggerMessageId: MessageId?,
    ): List<Pair<String, FloatArray>?> {
        if (queries.isEmpty()) return emptyList()
        if (queries.size == 1) return listOf(embed(queries.first(), spaceId, chatId, triggerMessageId))
        val batchEmb = turnQueryBatchEmbedder
        if (batchEmb != null) {
            return try {
                val res = withTimeoutOrNull(QUERY_EMBEDDING_BUDGET_MS) {
                    batchEmb(queries, spaceId, chatId, triggerMessageId)
                }
                if (res == null) {
                    KiraLog.w("ConversationEngine", "batch query embedding timed out or returned null count=${queries.size} chat=${chatId.value}")
                    List(queries.size) { null }
                } else {
                    val (modelId, vectors) = res
                    queries.indices.map { i -> vectors.getOrNull(i)?.let { modelId to it } }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                KiraLog.w("ConversationEngine", "batch query embedding failed count=${queries.size} chat=${chatId.value}: ${e::class.simpleName}: ${e.message}")
                List(queries.size) { null }
            }
        }
        return coroutineScope { queries.map { async { embed(it, spaceId, chatId, triggerMessageId) } }.awaitAll() }
    }

    /** The query's vector within [QUERY_EMBEDDING_BUDGET_MS], or null: a slow or failed call falls back to FTS only. */
    private suspend fun embed(
        query: String,
        spaceId: SpaceId,
        chatId: ChatId,
        triggerMessageId: MessageId?,
    ): Pair<String, FloatArray>? {
        val turnEmb = turnQueryEmbedder
        val simpleEmb = queryEmbedder
        if (turnEmb == null && simpleEmb == null) return null
        return try {
            val result = withTimeoutOrNull(QUERY_EMBEDDING_BUDGET_MS) {
                if (turnEmb != null) turnEmb(query, spaceId, chatId, triggerMessageId)
                else simpleEmb?.invoke(query, spaceId)
            }
            if (result == null) {
                KiraLog.w("ConversationEngine", "query embedding timed out or returned null chat=${chatId.value}")
            }
            result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            KiraLog.w("ConversationEngine", "query embedding failed chat=${chatId.value}: ${e::class.simpleName}: ${e.message}")
            null
        }
    }

    private fun estimatePromptTokens(
        systemPrompt: String?,
        history: List<Message>,
        activeToolTokens: Long = 0L,
    ): Long {
        val chars = (systemPrompt?.length ?: 0) + history.sumOf { it.text.length }
        return (chars / 4L + activeToolTokens.coerceAtLeast(0L)).coerceAtLeast(100L)
    }

    private fun startAssistantStream(
        spaceId: SpaceId,
        chatId: ChatId,
        userMessage: Message,
        preliminaryCandidates: List<ResolvedRoute>,
        spaceInstructions: String?,
        spaceDefaultRouteId: String?,
        explicitRouteId: RouteId?,
        incognito: Boolean,
        isHomeChat: Boolean,
        assistantClientMsgId: String,
        versionOf: String?,
        isThreadChat: Boolean = false,
        precomputedDecision: RetrievalDecision? = null,
        prefetchedEmbedding: Deferred<Pair<String, FloatArray>?>? = null,
        trailingVolatileBlock: String? = null,
        resumeAssistantMessageId: MessageId? = null,
    ): Message {
        val initialPrimary = preliminaryCandidates.first()
        val reopenedRow = resumeAssistantMessageId?.let { id ->
            store.messages.reopenForContinuation(id.value)
        }
        val isContinuation = reopenedRow != null
        val assistantRow = reopenedRow ?: store.messages.startAssistant(
            chatId = chatId.value,
            parentId = userMessage.id.value,
            routeId = initialPrimary.route.id.value,
            clientMsgId = assistantClientMsgId,
            versionOf = versionOf,
        )
        val priorParts = if (isContinuation) store.messages.parts(assistantRow.id) else emptyList()
        val priorText = priorParts
            .filter { it.kind == PartKind.TEXT.wire }
            .joinToString("\n") { it.body }
            .trimEnd()
        val priorReasoning = priorParts
            .filter { it.kind == PartKind.REASONING_SUMMARY.wire }
            .joinToString("\n\n") { it.body }
            .trimEnd()
        if (isThreadChat) {
            runCatching { store.chats.updateThreadMeta(chatId.value, ThreadStatus.RUNNING.wire) }
        }
        val assistantId = MessageId(assistantRow.id)

        // Start LAZY so the job is ALWAYS registered in activeTurns before running (fixes stuck-streaming race, Issue #25).
        val job = scope.launch(context = io, start = CoroutineStart.LAZY) {
            val turnStartMark = kotlin.time.TimeSource.Monotonic.markNow()
            val textBuf = StringBuilder(priorText)
            var needsContinuationTextBreak = isContinuation && priorText.isNotEmpty()
            val reasoningBuf = StringBuilder(priorReasoning)
            var needsContinuationReasoningBreak = isContinuation && priorReasoning.isNotEmpty()
            var lastCheckpoint = clock.nowMillis()
            var finalUsage: TokenUsage? = null
            var failedError: KiraError? = null
            var terminalState = MessageState.COMPLETE
            var stepLimitContinue = false
            var nextExtraPartIdx = maxOf(2L, store.messages.nextPartIdx(assistantId.value))
            var generatedImagesInTurn = 0
            var servedRoute = initialPrimary
            var estimatedInputTokens = ((userMessage.text.length + (spaceInstructions?.length ?: 0)) / 4L).coerceAtLeast(100L)
            if (isContinuation && priorText.isNotEmpty()) {
                _liveReplies.update { it + (assistantId.value to priorText) }
            }

            fun flushParts() {
                if (textBuf.isNotEmpty()) {
                    store.messages.checkpoint(assistantId.value, 0L, PartKind.TEXT.wire, textBuf.toString())
                }
                if (reasoningBuf.isNotEmpty()) {
                    store.messages.checkpoint(assistantId.value, 1L, PartKind.REASONING_SUMMARY.wire, reasoningBuf.toString())
                }
                lastCheckpoint = clock.nowMillis()
            }

            fun updateThreadTerminalMeta(finalState: MessageState, errorDetail: String? = null) {
                if (!isThreadChat) return
                runCatching {
                    val runIds = store.runs.forChat(chatId.value).mapTo(HashSet()) { it.id }
                    val hasPendingApproval = store.effects.inState("awaiting_approval")
                        .any { it.run_id != null && it.run_id in runIds }
                    val nextStatus = when {
                        hasPendingApproval -> ThreadStatus.WAITING_APPROVAL.wire
                        finalState == MessageState.COMPLETE -> ThreadStatus.COMPLETED.wire
                        finalState == MessageState.FAILED || finalState == MessageState.INTERRUPTED -> ThreadStatus.FAILED.wire
                        else -> ThreadStatus.IDLE.wire
                    }
                    val receipt = buildSummaryReceipt(textBuf.toString(), errorDetail)
                    store.chats.updateThreadMeta(chatId.value, nextStatus, receipt)
                }
            }

            suspend fun recordTerminalUsage() {
                // On cancelled/interrupted turns without a provider usage event, record a conservative estimate (Issue #21).
                val newTextLen = (textBuf.length - priorText.length).coerceAtLeast(0)
                val newReasoningLen = (reasoningBuf.length - priorReasoning.length).coerceAtLeast(0)
                val baseUsage = finalUsage ?: if (newTextLen > 0 || newReasoningLen > 0 || generatedImagesInTurn > 0) {
                    TokenUsage(
                        inputTokens = estimatedInputTokens,
                        outputTokens = ((newTextLen + newReasoningLen) / 4L).coerceAtLeast(1L),
                        generatedImageCount = generatedImagesInTurn,
                    )
                } else {
                    null
                }
                val effectiveUsage = baseUsage?.let { u ->
                    if (generatedImagesInTurn > u.generatedImageCount) u.copy(generatedImageCount = generatedImagesInTurn) else u
                }
                if (effectiveUsage == null && terminalState == MessageState.FAILED) return
                val linkedRunId = runCatching {
                    store.runs.forChat(chatId.value).lastOrNull { it.trigger_message_id == userMessage.id.value }?.id
                }.getOrNull()?.let { dev.kira.core.model.RunId(it) }
                val usageDedupeKey = if (isContinuation) {
                    "${assistantId.value}:cont:${linkedRunId?.value ?: store.newId()}"
                } else {
                    assistantId.value
                }
                usageService.enqueueRecord(
                    dedupeKey = usageDedupeKey,
                    spaceId = spaceId,
                    chatId = chatId,
                    runId = linkedRunId,
                    accountId = servedRoute.account.id,
                    routeId = servedRoute.route.id,
                    dialect = servedRoute.account.dialect,
                    modelId = servedRoute.route.modelId,
                    usage = effectiveUsage,
                    triggerMessageId = userMessage.id.value,
                    purpose = "chat",
                    latencyMs = turnStartMark.elapsedNow().inWholeMilliseconds,
                )
            }

            try {
                // Pre-stream retrieval, complexity-aware route selection, and single-pass context assembly run
                // inside the background job so send() releases UI/DB immediately on frame 1.
                val retrieval = when {
                    incognito -> {
                        prefetchedEmbedding?.cancel()
                        Retrieval(emptyList())
                    }
                    precomputedDecision != null -> finishRetrieval(
                        spaceId = spaceId,
                        chatId = chatId,
                        userText = userMessage.text,
                        triggerMessageId = userMessage.id,
                        decision = precomputedDecision,
                        prefetchedUserHits = null,
                        prefetchedUserEmbedding = prefetchedEmbedding,
                    )
                    else -> retrieveFor(
                        spaceId = spaceId,
                        chatId = chatId,
                        userText = userMessage.text,
                        triggerMessageId = userMessage.id,
                        isHomeChat = isHomeChat,
                        incognito = false,
                    )
                }
                val candidates = if (
                    retrieval.complexity == TurnComplexity.SIMPLE_FAST &&
                    explicitRouteId == null &&
                    spaceDefaultRouteId == null
                ) {
                    (
                        selectRouteChain(
                            spaceId = spaceId,
                            chatId = chatId,
                            userMsg = userMessage,
                            explicitRouteId = null,
                            spaceDefault = null,
                            complexity = TurnComplexity.SIMPLE_FAST,
                        ) as? Outcome.Success
                        )?.value ?: preliminaryCandidates
                } else {
                    preliminaryCandidates
                }
                val primary = candidates.first()
                servedRoute = primary
                if (primary.route.id != initialPrimary.route.id) {
                    runCatching { store.messages.setRouteId(assistantId.value, primary.route.id.value) }
                }

                val activeHistory = loadActiveBranch(spaceId, chatId, userMessage.id)
                    .filter { it.id != assistantId }
                val hasImg = hasImageAttachment(spaceId, chatId, userMessage)
                var prepared = prepareTurnContext(
                    spaceId = spaceId,
                    chatId = chatId,
                    spaceInstructions = spaceInstructions,
                    userText = userMessage.text,
                    activeHistory = activeHistory,
                    contextWindow = primary.capabilities.contextWindow,
                    incognito = incognito,
                    triggerMessageId = userMessage.id,
                    precomputedRetrieval = retrieval,
                    hasImageAttachment = hasImg,
                    trailingVolatileBlock = trailingVolatileBlock,
                )
                estimatedInputTokens = prepared.estimatedInputTokens

                val exactEstMicros = CostCalculator.estimateMaxCostMicros(
                    estimatedInputTokens = estimatedInputTokens,
                    maxOutputTokens = primary.capabilities.maxOutputTokens.toLong().coerceAtMost(4_096L),
                    pricing = primary.pricing,
                )
                if (budgetGuard.evaluate(primary.account.id, exactEstMicros) is BudgetCheck.Blocked) {
                    failedError = KiraError.Policy("spending budget limit exceeded")
                    terminalState = MessageState.FAILED
                } else {
                    var preparedWindow = primary.capabilities.contextWindow
                    // Forensic Audit P5: strictly cap combined route failover x pre-token retries at <= 3 total
                    // attempts (preventing the 3 routes x 4 attempts = 12 identical upload storm).
                    val cappedCandidates = candidates.take(MAX_COMBINED_ATTEMPTS)
                    for (attemptIdx in cappedCandidates.indices) {
                        val candidate = cappedCandidates[attemptIdx]
                        val attemptsForThisCandidate = if (attemptIdx == 0) {
                            (MAX_COMBINED_ATTEMPTS - (cappedCandidates.size - 1)).coerceAtLeast(1)
                        } else {
                            1
                        }
                        val preTokenRetriesForCandidate = (attemptsForThisCandidate - 1).coerceAtLeast(0)
                        if (attemptIdx > 0) {
                            val estMicros = CostCalculator.estimateMaxCostMicros(
                                estimatedInputTokens = estimatedInputTokens,
                                maxOutputTokens = candidate.capabilities.maxOutputTokens.toLong().coerceAtMost(4_096L),
                                pricing = candidate.pricing,
                            )
                            if (budgetGuard.evaluate(candidate.account.id, estMicros) is BudgetCheck.Blocked) {
                                continue
                            }
                            if (candidate.capabilities.contextWindow < preparedWindow) {
                                prepared = prepareTurnContext(
                                    spaceId = spaceId,
                                    chatId = chatId,
                                    spaceInstructions = spaceInstructions,
                                    userText = userMessage.text,
                                    activeHistory = activeHistory,
                                    contextWindow = candidate.capabilities.contextWindow,
                                    incognito = incognito,
                                    triggerMessageId = userMessage.id,
                                    precomputedRetrieval = retrieval,
                                    hasImageAttachment = hasImg,
                                    trailingVolatileBlock = trailingVolatileBlock,
                                )
                                preparedWindow = candidate.capabilities.contextWindow
                                estimatedInputTokens = prepared.estimatedInputTokens
                            }
                            failedError = null
                            terminalState = MessageState.COMPLETE
                        }
                        servedRoute = candidate
                        if (servedRoute.route.id != initialPrimary.route.id) {
                            runCatching { store.messages.setRouteId(assistantId.value, servedRoute.route.id.value) }
                        }
                        turnExecutor.executePrepared(
                            spaceId = spaceId,
                            chatId = chatId,
                            userMessage = userMessage,
                            assistantMessageId = assistantId,
                            route = candidate,
                            prepared = prepared.context.copy(maxPreTokenRetries = preTokenRetriesForCandidate),
                        ).collect { event ->
                            when (event) {
                                is InferenceEvent.TextDelta -> {
                                    if (needsContinuationTextBreak && event.text.isNotEmpty()) {
                                        textBuf.append("\n\n")
                                        needsContinuationTextBreak = false
                                    }
                                    textBuf.append(event.text)
                                    val live = textBuf.toString()
                                    _liveReplies.update { it + (assistantId.value to live) }
                                    if (clock.nowMillis() - lastCheckpoint >= checkpointIntervalMillis) {
                                        flushParts()
                                    }
                                }
                                is InferenceEvent.ReasoningSummaryDelta -> {
                                    if (needsContinuationReasoningBreak && event.text.isNotEmpty()) {
                                        reasoningBuf.append("\n\n")
                                        needsContinuationReasoningBreak = false
                                    }
                                    reasoningBuf.append(event.text)
                                    if (clock.nowMillis() - lastCheckpoint >= checkpointIntervalMillis) {
                                        flushParts()
                                    }
                                }
                                is InferenceEvent.Citation -> {
                                    val body = "${event.title ?: event.url}\n${event.url}"
                                    val idx = maxOf(nextExtraPartIdx, store.messages.nextPartIdx(assistantId.value))
                                    nextExtraPartIdx = idx + 1
                                    store.messages.checkpoint(assistantId.value, idx, PartKind.CITATION.wire, body, event.url)
                                }
                                is InferenceEvent.GeneratedImage -> {
                                    val saver = generatedImageSaver
                                    if (saver != null) {
                                        @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
                                        val bytes = runCatching { kotlin.io.encoding.Base64.decode(event.base64Data) }.getOrNull()
                                        if (bytes != null && bytes.isNotEmpty()) {
                                            val sha = runCatching { saver(spaceId, event.mimeType, bytes) }.getOrNull()
                                            if (!sha.isNullOrBlank()) {
                                                generatedImagesInTurn++
                                                val ext = when {
                                                    event.mimeType.contains("jpeg", ignoreCase = true) || event.mimeType.contains("jpg", ignoreCase = true) -> "jpg"
                                                    event.mimeType.contains("webp", ignoreCase = true) -> "webp"
                                                    else -> "png"
                                                }
                                                val fileName = "generated-image-$generatedImagesInTurn.$ext"
                                                val idx = maxOf(nextExtraPartIdx, store.messages.nextPartIdx(assistantId.value))
                                                nextExtraPartIdx = idx + 1
                                                store.messages.checkpoint(assistantId.value, idx, PartKind.ATTACHMENT.wire, fileName, sha)
                                                val genModelLabel = servedRoute.route.displayName.ifBlank { servedRoute.route.modelId }
                                                runCatching { store.settings.putQuiet("attachment.model.$sha", genModelLabel) }
                                            }
                                        }
                                    }
                                }
                                is InferenceEvent.Usage -> finalUsage = event.usage
                                is InferenceEvent.Completed -> {
                                    stepLimitContinue = event.stopReason == StopReason.MAX_TOKENS
                                    terminalState = when (event.stopReason) {
                                        StopReason.CANCELLED -> MessageState.STOPPED
                                        else -> MessageState.COMPLETE
                                    }
                                }
                                is InferenceEvent.Failed -> {
                                    failedError = event.error
                                    KiraLog.e(
                                        "ConversationEngine",
                                        "turn failed chat=${chatId.value} model=${candidate.route.modelId} dialect=${candidate.account.dialect.wire} err=${event.error::class.simpleName} key=${event.error.messageKey} detail=${event.error.detail.orEmpty()}",
                                    )
                                    terminalState = if (event.error is KiraError.Network || event.error is KiraError.ProviderUnavailable) {
                                        MessageState.INTERRUPTED
                                    } else {
                                        MessageState.FAILED
                                    }
                                }
                                is InferenceEvent.ThinkingBlock,
                                is InferenceEvent.OpaqueReasoning,
                                is InferenceEvent.ToolCallStart,
                                is InferenceEvent.ToolCallArgsDelta,
                                is InferenceEvent.ToolCallEnd,
                                -> Unit
                            }
                        }
                        val err = failedError
                        val canFailover = err != null &&
                            textBuf.length == priorText.length &&
                            reasoningBuf.length == priorReasoning.length &&
                            (err is KiraError.RateLimit || err is KiraError.ProviderUnavailable || err is KiraError.Network) &&
                            attemptIdx < candidates.lastIndex
                        if (!canFailover) break
                    }
                }
                if (terminalState == MessageState.COMPLETE && "[m:" in textBuf) {
                    val cited = textBuf.toString()
                    val citable = citableMemories(spaceId)
                    val kept = GroundingChecker.withoutUnsupportedCitations(cited) { citable[it] }
                    if (kept != cited) {
                        textBuf.setLength(0)
                        textBuf.append(kept)
                    }
                }
                // A reply that says it remembers something without citing a memory is marked, never passed off as recall.
                val newTextOnly = if (priorText.isEmpty()) {
                    textBuf.toString()
                } else {
                    textBuf.substring(priorText.length.coerceAtMost(textBuf.length))
                }
                if (terminalState == MessageState.COMPLETE && GroundingChecker.hasUngroundedRecallClaim(newTextOnly)) {
                    textBuf.append(GroundingChecker.ungroundedRecallNotice(newTextOnly))
                }
                flushParts()
                if (servedRoute.route.id != initialPrimary.route.id) {
                    runCatching { store.messages.setRouteId(assistantId.value, servedRoute.route.id.value) }
                }
                activeLock.withLock {
                    val detail = failedError?.detail?.trim()?.takeIf { it.isNotEmpty() }?.take(180)
                    if (detail != null && terminalState != MessageState.COMPLETE) {
                        lastFailureDetails[chatId] = detail
                    } else if (terminalState == MessageState.COMPLETE) {
                        lastFailureDetails.remove(chatId)
                    }
                }
                val persistedErrorCode = when {
                    failedError != null -> failedError?.messageKey
                    terminalState == MessageState.COMPLETE && stepLimitContinue -> STEP_LIMIT_CONTINUE_CODE
                    else -> null
                }
                store.messages.transition(assistantId.value, MessageState.STREAMING.wire, terminalState.wire, persistedErrorCode)
                updateThreadTerminalMeta(terminalState, failedError?.detail)
                recordTerminalUsage()
                prepared.pendingAsyncCompaction?.let { pending ->
                    scheduleAsyncCompaction(pending)
                }
            } catch (e: CancellationException) {
                prefetchedEmbedding?.cancel()
                withContext(NonCancellable) {
                    runCatching {
                        flushParts()
                        store.messages.transition(assistantId.value, MessageState.STREAMING.wire, MessageState.STOPPED.wire)
                        updateThreadTerminalMeta(MessageState.STOPPED)
                        recordTerminalUsage()
                    }
                }
                throw e
            } catch (t: Throwable) {
                prefetchedEmbedding?.cancel()
                withContext(NonCancellable) {
                    runCatching {
                        flushParts()
                        store.messages.transition(assistantId.value, MessageState.STREAMING.wire, MessageState.INTERRUPTED.wire, t::class.simpleName)
                        updateThreadTerminalMeta(MessageState.INTERRUPTED, t.message)
                        recordTerminalUsage()
                    }
                }
            } finally {
                prefetchedEmbedding?.cancel()
                // After the terminal write above, so the reply's text never goes back to an older checkpoint.
                _liveReplies.update { it - assistantId.value }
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
        job.start()
        return assistantRow.toModel(emptyList())
    }

    private fun buildSummaryReceipt(replyText: String, errorDetail: String?): String? {
        val cleaned = replyText
            .lineSequence()
            .map { it.trim().removePrefix("#").removePrefix("-").removePrefix("*").trim() }
            .firstOrNull { it.isNotEmpty() }
            ?.replace(Regex("\\s+"), " ")
            ?: errorDetail?.trim()?.takeIf { it.isNotEmpty() }
            ?: return null
        return if (cleaned.length <= SUMMARY_RECEIPT_MAX_CHARS) {
            cleaned
        } else {
            cleaned.take(SUMMARY_RECEIPT_MAX_CHARS - 1).trimEnd() + "…"
        }
    }

    companion object {
        private const val SUMMARY_RECEIPT_MAX_CHARS: Int = 140
        /** Maximum combined route failover x pre-token retry attempts per turn (prevents 3x4=12 upload storms). */
        const val MAX_COMBINED_ATTEMPTS: Int = 3
        /** Budget for memory-miss query rewrites (fast Flash-Lite minimal finishes ~350ms; 3s covers fallback routes). */
        const val RESCUE_BUDGET_MILLIS: Long = 3_000L
        const val MAX_RESCUE_QUERIES: Int = 6
        const val DEFAULT_CHECKPOINT_INTERVAL_MS: Long = 1_500L
        const val STALE_QUEUE_MILLIS: Long = 24L * 60 * 60 * 1000
        const val COMPACTION_TIMEOUT_MS: Long = 8_000L
        const val MAX_COMPACTED_SUMMARY_CHARS: Int = 2_400
        const val EXCLUDED_CONTEXT_PREFIX: String = "ctx.excluded_msg."
        const val PARTIAL_TOOLS_RECEIPT_PREFIX: String = "run.partial_tools."
        const val RESUMED_INTERRUPTED_TOOLS_SYNTHESIS_ONLY_MARKER: String = "[RESUMED_INTERRUPTED_TOOLS_SYNTHESIS_ONLY]"
        internal fun excludedContextKey(messageId: MessageId): String = "$EXCLUDED_CONTEXT_PREFIX${messageId.value}"
        fun partialToolsReceiptKey(assistantMessageId: MessageId): String = "$PARTIAL_TOOLS_RECEIPT_PREFIX${assistantMessageId.value}"
        internal fun contextAnchorKey(chatId: ChatId): String = "chat.context_anchor.${chatId.value}"
        internal fun rollingSummaryKey(chatId: ChatId): String = "chat.summary.${chatId.value}"
        internal fun compactedUpToKey(chatId: ChatId): String = "chat.compacted_upto.${chatId.value}"

        /** Stored on completed assistant messages that paused cleanly at the step budget so Chat renders a 1-tap Continue button. */
        const val STEP_LIMIT_CONTINUE_CODE = "step_limit_continue"

        /** [KiraError.InvalidRequest] detail: the turn has a file the model can't read. */
        const val ATTACHMENT_NOT_SUPPORTED = "attachment_not_supported_by_model"

        /** The most a query embedding may add to a memory turn before retrieval goes on with FTS only (T-R1-MEM-04). */
        const val QUERY_EMBEDDING_BUDGET_MS: Long = 1_000

        /** Appended to volatile prompt suffix ONLY on turns with an active image attachment (cache-safe on text turns). */
        const val VISION_RECEIPT_LIFE_HUB_HINT =
            "## Vision Extraction Hint\nWhen the attached image is a receipt, invoice, bill, ticket, or payment proof, " +
                "extract merchant/person, date, total amount & currency, and key items clearly, and offer or save a structured Life Hub entry when helpful."

        /** Added to the system prompt when a turn looked for personal memories and found none. */
        const val NO_MEMORY_MATCHED_NOTE =
            "## Memory Note\nNo stored memory matched this message. Do not state, assume or guess any personal fact " +
                "about the user (for example their diet, health, family, plans or preferences) that is not written in " +
                "this prompt. If the answer depends on one, say plainly that you don't know it yet and offer to remember it."

        /** Added when the planner did not answer, so memories were searched with the user's own words only. */
        const val LIMITED_MEMORY_SEARCH_NOTE =
            "## Memory Note\nMemories were searched with the user's words only, so some may be missing. Do not " +
                "state, assume or guess any personal fact about the user that is not written in this prompt. If the " +
                "answer depends on one, say plainly that you don't know it yet and offer to remember it."
    }
}

private val TIME_SENSITIVE_CUES = listOf(
    "remind", "reminder", "alarm", "schedule", "calendar", "meeting", "appointment",
    "today", "tomorrow", "tonight", "this morning", "this afternoon", "this evening",
    "what time", "current time", "right now", "o'clock", "deadline",
    "فكرني", "ذكرني", "تذكير", "موعد", "ميعاد", "اجتماع", "تقويم", "النهارده", "بكره", "بكرا", "غدا",
    "الساعة", "الساعه", "الوقت", "كام الساعة", "دقيقه", "دقائق", "ساعة", "جدول", "سجدجوال",
)
private val TIME_SENSITIVE_REGEX = Regex(
    """(?:\b\d{1,2}(?::\d{2})?\s*(?:am|pm)\b|\bin\s+\d+\s*(?:sec|secs|second|seconds|min|mins|minute|minutes|hr|hrs|hour|hours)\b|\b(?:at|by|before|after)\s+\d{1,2}(?::\d{2})?\b)""",
    RegexOption.IGNORE_CASE,
)

internal fun isTimeSensitiveTurn(userText: String): Boolean {
    val lower = userText.trim().lowercase()
    if (lower.isEmpty()) return false
    return TIME_SENSITIVE_CUES.any { cue -> cue in lower } || TIME_SENSITIVE_REGEX.containsMatchIn(lower)
}

/**
 * Day-stable date & timezone line for the system prompt (maximizing 24h provider prompt-cache hits).
 * Minute-level `HH:MM` is included only when [includeClockTime] is true (e.g. reminder/schedule turns)
 * so normal multi-turn chats never bust Gemini / OpenCode / OpenAI prefix caches every minute.
 */
@OptIn(ExperimentalTime::class)
internal fun currentTimeLine(nowMillis: Long, tz: TimeZone, includeClockTime: Boolean = false): String {
    val local = Instant.fromEpochMilliseconds(nowMillis).toLocalDateTime(tz)
    val day = local.dayOfWeek.name.lowercase().replaceFirstChar { it.uppercase() }
    val stamp = if (includeClockTime) {
        val hh = local.hour.toString().padStart(2, '0')
        val mm = local.minute.toString().padStart(2, '0')
        "$day ${local.date}, $hh:$mm (timezone ${tz.id})"
    } else {
        "$day ${local.date} (timezone ${tz.id})"
    }
    return "## Current Time\nThe user's local date and time is $stamp. " +
        "Use this date for relative times such as \"tomorrow at 9\". It is not a reason to compute by hand: for days " +
        "until a date or a date's weekday, call the datetime tool with that date; do other arithmetic with the calculator, " +
        "when they are offered."
}
