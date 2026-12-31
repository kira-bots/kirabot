package dev.kira.domain.orchestrator

import dev.kira.core.model.ChatId
import dev.kira.core.model.MessageId
import dev.kira.core.model.SpaceId
import dev.kira.domain.conversations.RetrievalDecision
import dev.kira.domain.conversations.RetrievalGate
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.TimeSource

/**
 * One routing decision per turn (T-R1-ORCH-02, architecture §6.2, memory plan §5–6).
 *
 * T0 ([DeterministicRouter]) runs first and makes no model call. T1 ([ContextPlanner]) runs when T0 says the turn
 * needs it, or when the space has memories and the turn is more than short small talk (T0 alone found the labeled
 * memory on 27% of the planner development set's turns, T0 with T1 on such turns on 80%), unless the space turned T1
 * off; when it fails, T0's heuristic plan is used. The resulting
 * [RetrievalPlan] decides both the turn's retrieval ([decide], asked by the conversation engine before it builds
 * the prompt) and the turn's tools ([scopesFor], asked by the orchestrator), so the planner runs at most once for a
 * turn.
 */
class TurnRouter(
    private val planner: ContextPlanner? = null,
    /** Optional dedicated single-pass Decision Model classifier (`gemini-decision-2`, `jev-1.16`, etc.). */
    private val decisionClassifier: DecisionTurnClassifier? = null,
    /** Per-space switch for T1; off leaves retrieval to T0's heuristics (architecture §6.2). */
    private val plannerEnabled: (SpaceId) -> Boolean = { true },
    private val webEnabled: (SpaceId) -> Boolean = { true },
    private val hasMcpServers: () -> Boolean = { false },
    private val hasT3Machines: () -> Boolean = { false },
    /** Memory subjects visible in the space: naming one retrieves memories about it. */
    private val knownEntities: (SpaceId) -> Set<String> = { emptySet() },
    /** Paired T3 machine names: naming one brings in the T3 tools. */
    private val knownT3Names: () -> Set<String> = { emptySet() },
    /** Whether the space has any memory T1's queries could find. */
    private val hasMemories: (SpaceId) -> Boolean = { false },
    /** Whether the space has uploaded documents for Space RAG. */
    private val hasSpaceDocs: (SpaceId) -> Boolean = { false },
    /** Whether the live browser port is supported on this platform. */
    private val browserSupported: () -> Boolean = { false },
    /** Whether a live browser session is currently active. */
    private val activeBrowserSession: () -> Boolean = { false },
    /** Whether at least one enabled `kira-daemon` workspace server is paired. */
    private val hasDaemons: () -> Boolean = { false },
    /** Debug-only self-diagnostics toolset gate; MUST always be false in Release builds. */
    private val debugDiagnosticsEnabled: () -> Boolean = { false },
    /**
     * Hydrates persisted Tier-2 scopes (`BROWSER`, `DAEMON`, `MCP`, `T3`) from the chat's stored tool
     * history so stickiness survives app restarts and process death instead of relying only on memory.
     */
    private val persistedScopesForChat: (ChatId) -> Set<ToolScope> = { emptySet() },
) : RetrievalGate {
    private class Planned(val text: String, val plan: RetrievalPlan, val route: TurnRoute)

    private val lock = Mutex()
    private val latest = mutableMapOf<ChatId, Planned>()
    /** Monotonically sticky Tier-2 tool scopes per thread so multi-turn tool workflows never oscillate and bust KV cache. */
    private val stickyTier2Scopes = mutableMapOf<ChatId, MutableSet<ToolScope>>()
    private val hydratedStickyChats = mutableSetOf<ChatId>()
    private val routes = ArrayDeque<TurnRoute>()

    /** How the most recent turns were routed, oldest first (diagnostics and the live benchmark). */
    suspend fun recentRoutes(): List<TurnRoute> = lock.withLock { routes.toList() }

    override fun shouldPrefetchFallbackMemory(spaceId: SpaceId, userText: String): Boolean {
        if (planner == null || !plannerEnabled(spaceId) || !hasMemories(spaceId)) return false
        val t0 = DeterministicRouter.route(userText, knownEntities(spaceId), knownT3Names = knownT3Names())
        return t0 is T0Decision.ProceedToModel &&
            t0.heuristicPlan.retrieveMemory &&
            (t0.needsPlanner || t0.plannerUseful)
    }

    override suspend fun maySpawnThread(spaceId: SpaceId, userText: String): Boolean {
        if (DecisionTurnClassifier.isExplicitNewChatRequest(userText)) return false
        if (DecisionTurnClassifier.shouldSpawnThreadHeuristic(userText, isHomeChat = true, incognito = false)) {
            return true
        }
        val classifier = decisionClassifier ?: return false
        val t0 = DeterministicRouter.route(userText, knownEntities(spaceId), knownT3Names = knownT3Names())
        if (t0 !is T0Decision.ProceedToModel || !t0.plannerUseful) return false
        return classifier.hasConfiguredTarget()
    }

    override suspend fun shouldPrefetchQueryEmbedding(spaceId: SpaceId, userText: String): Boolean {
        if (!hasMemories(spaceId)) return false
        val t0 = DeterministicRouter.route(userText, knownEntities(spaceId), knownT3Names = knownT3Names())
        // Forensic Audit P3: only fire speculative /embeddings prefetch when T0 explicitly flags retrieveMemory=true,
        // avoiding the 79% in-flight cancellation storm on unrelated turns.
        return t0 is T0Decision.ProceedToModel && t0.heuristicPlan.retrieveMemory
    }

    override suspend fun decide(spaceId: SpaceId, chatId: ChatId, userText: String): RetrievalDecision =
        decideForTurn(spaceId, chatId, userText, null)

    override suspend fun decideForTurn(
        spaceId: SpaceId,
        chatId: ChatId,
        userText: String,
        triggerMessageId: MessageId?,
        isHomeChat: Boolean,
        incognito: Boolean,
    ): RetrievalDecision {
        val planned = route(spaceId, chatId, userText, triggerMessageId, isHomeChat = isHomeChat, incognito = incognito)
        // T1 was asked because T0's plan is likely incomplete; when it did not answer (timeout, failure, bad output)
        // the engine tells the model that memory was searched with the user's words only.
        val limited = planned.route.tier == RouteTier.PLANNER_FALLBACK && planned.route.plannerRequired &&
            planned.route.fallbackReason != PlannerFallbackReason.DISABLED
        // The hard-case rewrite uses the planner's route: not when that route is paused, failed, missing or turned off.
        val rewriteAllowed = planned.route.fallbackReason !in REWRITE_BLOCKED
        // T1 was asked about a question in a space with memories and did not answer: T0's plan alone searched nothing
        // for questions it leaves to T1 ("How do I get to work?", "بروح الشغل ازاي؟"). On the dev and final2 sets every
        // chat-path question that searched no memory was such a fallback (runs 47554089773, 47555624041). The search
        // is local and its hits pass the relevance threshold; it never triggers the rewrite.
        val fallbackSearch = planned.route.tier == RouteTier.PLANNER_FALLBACK && !planned.plan.retrieveMemory &&
            planned.route.fallbackReason != PlannerFallbackReason.DISABLED &&
            DeterministicRouter.isQuestion(userText) && hasMemories(spaceId)
        return RetrievalDecision(
            memory = planned.plan.retrieveMemory || fallbackSearch,
            queries = planned.plan.memoryQueries,
            contextLimited = limited || fallbackSearch,
            rewriteAllowed = rewriteAllowed && !fallbackSearch,
            spaceDocs = planned.plan.retrieveSpaceDocs,
            lifeHub = planned.plan.retrieveLifeHub,
            enableWeb = planned.plan.enableWeb,
            routingHint = planned.plan.routingHint,
            spawnThread = planned.plan.spawnThread,
            suggestedThreadTitle = planned.plan.suggestedThreadTitle,
            complexity = planned.plan.complexity,
        )
    }

    override suspend fun carryPlan(fromChatId: ChatId, toChatId: ChatId) {
        lock.withLock {
            latest[fromChatId]?.let { latest[toChatId] = it }
            stickyTier2Scopes[fromChatId]?.takeIf { it.isNotEmpty() }?.let { inherited ->
                stickyTier2Scopes.getOrPut(toChatId) { mutableSetOf() }.addAll(inherited)
            }
        }
    }

    /** The tools offered for this turn, from the plan [decide] made for the same text, or a new one. */
    suspend fun scopesFor(spaceId: SpaceId, chatId: ChatId, userText: String): Set<ToolScope> {
        val needsHydrate = lock.withLock { chatId !in hydratedStickyChats }
        if (needsHydrate) {
            val persisted = runCatching { persistedScopesForChat(chatId) }
                .getOrDefault(emptySet())
                .filterTo(mutableSetOf()) { it in ToolSubsetter.TIER_2_SCOPES }
            lock.withLock {
                hydratedStickyChats.add(chatId)
                if (persisted.isNotEmpty()) {
                    stickyTier2Scopes.getOrPut(chatId) { mutableSetOf() }.addAll(persisted)
                }
            }
        }
        val (cachedPlan, existingSticky) = lock.withLock {
            latest[chatId]?.takeIf { it.text == userText }?.plan to stickyTier2Scopes[chatId]?.toSet().orEmpty()
        }
        val plan = cachedPlan ?: planFor(spaceId, chatId, userText)
        val resolved = ToolSubsetter.scopesFor(
            plan = plan,
            webEnabledInSpace = webEnabled(spaceId),
            hasMcpServers = hasMcpServers(),
            hasT3Machines = hasT3Machines(),
            browserSupported = browserSupported(),
            activeBrowserSession = activeBrowserSession(),
            hasDaemons = hasDaemons(),
            stickyScopes = existingSticky,
        )
        val withDaemonAdmin = if (hasDaemons() && (isDaemonAdminQuery(userText) || ToolScope.DAEMON_ADMIN in existingSticky)) {
            resolved + ToolScope.DAEMON + ToolScope.DAEMON_ADMIN
        } else {
            resolved
        }
        val withDebug = if (debugDiagnosticsEnabled() && (isDiagnosticsQuery(userText) || ToolScope.DEBUG_DIAGNOSTICS in existingSticky)) {
            withDaemonAdmin + ToolScope.DEBUG_DIAGNOSTICS
        } else {
            withDaemonAdmin
        }
        val newlySticky = withDebug.filterTo(mutableSetOf()) { it in ToolSubsetter.TIER_2_SCOPES }
        if (newlySticky.isNotEmpty()) {
            lock.withLock {
                stickyTier2Scopes.getOrPut(chatId) { mutableSetOf() }.addAll(newlySticky)
            }
        }
        return withDebug
    }

    private fun isDaemonAdminQuery(text: String): Boolean {
        val lower = text.lowercase()
        return listOf(
            "trigger", "webhook", "connector", "allowlist", "mcp", "secret", "vault", "env var",
            "kv", "key-value", "state store", "patch", "write file", "create file", "edit file",
            "save file", "fs_write", "fs_patch", "background", "job_id", "exec_status", "long-running",
            "circuit breaker", "kira-ctl", "loopback",
            "تريجر", "ويبهوك", "موصل", "سري", "خزنة", "متغير بيئة", "ملف", "خلفية", "مفتاح",
        ).any { it in lower }
    }

    private fun isDiagnosticsQuery(text: String): Boolean {
        val lower = text.lowercase()
        return listOf(
            "debug", "bug report", "diagnos", "log", "logs", "trace", "crash", "error", "inspect runtime",
            "why did", "what failed", "audit", "تشخيص", "لوق", "سجل", "خطأ", "عطل", "تقرير", "مشكلة",
        ).any { it in lower }
    }

    /** Runs T0 and, when needed, dedicated Decision Model or T1 for [userText], and remembers the plan for the chat's turn. */
    suspend fun planFor(
        spaceId: SpaceId,
        chatId: ChatId,
        userText: String,
        triggerMessageId: MessageId? = null,
        isHomeChat: Boolean = false,
        incognito: Boolean = false,
    ): RetrievalPlan = route(spaceId, chatId, userText, triggerMessageId, isHomeChat = isHomeChat, incognito = incognito).plan

    private suspend fun route(
        spaceId: SpaceId,
        chatId: ChatId,
        userText: String,
        triggerMessageId: MessageId?,
        isHomeChat: Boolean = false,
        incognito: Boolean = false,
    ): Planned {
        val route: TurnRoute
        val plan = when (
            val t0 = DeterministicRouter.route(userText, knownEntities(spaceId), knownT3Names = knownT3Names())
        ) {
            is T0Decision.ProceedToModel -> {
                val spaceHasMem = hasMemories(spaceId)
                val spaceHasDocs = hasSpaceDocs(spaceId)
                val fastPathSkipDecision = isTrivialFastPath(
                    userText = userText,
                    isHomeChat = isHomeChat,
                    hasMemories = spaceHasMem,
                    hasSpaceDocs = spaceHasDocs,
                    t0 = t0,
                )
                val decisionOutcome = if (decisionClassifier != null && t0.plannerUseful && !fastPathSkipDecision) {
                    decisionClassifier.classify(
                        spaceId = spaceId,
                        chatId = chatId,
                        userMessage = userText,
                        triggerMessageId = triggerMessageId,
                        heuristicPlan = t0.heuristicPlan,
                        memoryFromEntities = t0.memoryFromEntities,
                        hasSpaceDocs = spaceHasDocs,
                        hasMemories = spaceHasMem,
                        isHomeChat = isHomeChat,
                        incognito = incognito,
                    )
                } else {
                    null
                }
                when {
                    decisionOutcome != null -> {
                        route = TurnRoute(
                            chatId = chatId,
                            tier = RouteTier.DECISION_MODEL,
                            plannerMillis = decisionOutcome.latencyMs,
                            plannerRequired = t0.needsPlanner,
                            decisionModelId = decisionOutcome.modelId,
                            decisionIntent = decisionOutcome.routeIntent,
                        )
                        decisionOutcome.plan
                    }
                    planner != null && (t0.needsPlanner || (t0.plannerUseful && spaceHasMem)) -> {
                        val started = TimeSource.Monotonic.markNow()
                        val planned = planner.plan(
                            chatId, userText, t0.heuristicPlan, plannerEnabled(spaceId),
                            fallbackMemoryBinding = t0.memoryFromEntities,
                            triggerMessageId = triggerMessageId,
                        )
                        val fallback = planner.lastFallback?.takeIf { it.chatId == chatId }
                        route = TurnRoute(
                            chatId = chatId,
                            tier = if (fallback == null) RouteTier.PLANNED else RouteTier.PLANNER_FALLBACK,
                            plannerMillis = started.elapsedNow().inWholeMilliseconds,
                            fallbackReason = fallback?.reason,
                            plannerRequired = t0.needsPlanner,
                        )
                        planned
                    }
                    else -> {
                        route = TurnRoute(chatId, RouteTier.DETERMINISTIC)
                        t0.heuristicPlan
                    }
                }
            }
            // Slash commands, "stop" and whole-message math need no retrieval and only the base tools.
            else -> {
                route = TurnRoute(chatId, RouteTier.SHORTCUT)
                RetrievalPlan()
            }
        }
        val explicitNewChat = DecisionTurnClassifier.isExplicitNewChatRequest(userText)
        val heuristicSpawn = !explicitNewChat && DecisionTurnClassifier.shouldSpawnThreadHeuristic(
            userMessage = userText,
            isHomeChat = isHomeChat,
            incognito = incognito,
        )
        val finalPlan = when {
            explicitNewChat && plan.spawnThread -> plan.copy(spawnThread = false, suggestedThreadTitle = null)
            heuristicSpawn && !plan.spawnThread -> plan.copy(
                spawnThread = true,
                suggestedThreadTitle = plan.suggestedThreadTitle ?: dev.kira.domain.conversations.TitleService.heuristicTitle(userText),
            )
            else -> plan
        }
        val planned = Planned(userText, finalPlan, route.copy(plan = finalPlan))
        lock.withLock {
            latest[chatId] = planned
            routes.addLast(planned.route)
            while (routes.size > MAX_ROUTES) routes.removeFirst()
        }
        return planned
    }

    private companion object {
        const val MAX_ROUTES = 200

        /**
         * Zero-LLM fast path: skips the 300–800ms `DecisionTurnClassifier` network round-trip when
         * deterministic local signals already settle routing (short acknowledgements/continuations,
         * or brief follow-ups inside an already-spawned focused thread with no personal memories/docs).
         */
        private val TRIVIAL_CONTINUATIONS = setOf(
            "ok", "okay", "yes", "yep", "yeah", "no", "nope", "sure", "continue", "go ahead",
            "proceed", "do it", "sounds good", "got it", "understood", "retry", "try again",
            "تمام", "ماشي", "كمل", "كملي", "نعم", "اه", "ايوه", "ايوا", "لا", "حاضر", "جرب تاني",
        )

        fun isTrivialFastPath(
            userText: String,
            isHomeChat: Boolean,
            hasMemories: Boolean,
            hasSpaceDocs: Boolean,
            t0: T0Decision.ProceedToModel,
        ): Boolean {
            if (t0.needsPlanner) return false
            val trimmed = userText.trim()
            if (trimmed.isEmpty()) return true
            val lower = trimmed.lowercase().trimEnd('.', '!', '?', '؟')
            if (lower in TRIVIAL_CONTINUATIONS) return true
            val words = lower.split(Regex("\\s+")).filter { it.isNotEmpty() }
            // Inside an already-focused thread with no space memories or docs, short non-question continuations
            // don't need a remote Decision classifier call.
            if (!isHomeChat && !hasMemories && !hasSpaceDocs && words.size <= 6 && !DeterministicRouter.isQuestion(trimmed)) {
                return true
            }
            return false
        }

        /** Planner fallbacks after which the hard-case rewrite is not asked: its route is paused, broken or off. */
        val REWRITE_BLOCKED = setOf(
            PlannerFallbackReason.SLOW_ROUTE,
            PlannerFallbackReason.STREAM_FAILED,
            PlannerFallbackReason.NO_FAST_ROUTE,
            PlannerFallbackReason.NO_DIALECT_PORT,
            PlannerFallbackReason.DISABLED,
        )
    }
}

/** Which tier decided a turn (architecture §6.2). */
enum class RouteTier {
    /** A slash command, "stop" or whole-message math: no model routing at all. */
    SHORTCUT,

    /** T0's deterministic plan, with no planner call. */
    DETERMINISTIC,

    /** Dedicated single-pass Decision Model (`gemini-decision-2`, `jev-1.16`, etc.) routed the turn. */
    DECISION_MODEL,

    /** T1 answered, or its topic cache did. */
    PLANNED,

    /** T1 ran but its plan was not used; [TurnRoute.fallbackReason] says why. */
    PLANNER_FALLBACK,
}

/** How one turn was routed and how long T1 or Decision Model took, for diagnostics and the live benchmark. */
data class TurnRoute(
    val chatId: ChatId,
    val tier: RouteTier,
    /** Wall time spent in T1 or Decision Model, or null when neither ran. */
    val plannerMillis: Long? = null,
    val fallbackReason: PlannerFallbackReason? = null,
    /** The plan the turn used: its retrieval and, through [ToolSubsetter], its tools (routing eval, AT-ORCH-01/02). */
    val plan: RetrievalPlan = RetrievalPlan(),
    /** T0 asked for T1 (its own plan is likely incomplete), rather than T1 running because the space has memories. */
    val plannerRequired: Boolean = false,
    val decisionModelId: String? = null,
    val decisionIntent: String? = null,
)
