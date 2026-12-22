package dev.kira.domain.orchestrator

import dev.kira.core.common.SimpleLock
import dev.kira.core.model.ChatId
import dev.kira.core.model.MessageId
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.domain.conversations.TitleService
import dev.kira.domain.conversations.TurnComplexity
import dev.kira.domain.providers.BackgroundCall
import dev.kira.domain.providers.BackgroundUsageSink
import dev.kira.domain.providers.DecisionAnswer
import dev.kira.domain.providers.DecisionQuestion
import dev.kira.domain.providers.DecisionRequest
import dev.kira.domain.providers.DialectPortResolver
import dev.kira.domain.providers.ResolvedRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/** Resolved target for single-pass dedicated Decisions API routing (`gemini-decision-2`, `jev-1.16`, etc.). */
data class DedicatedDecisionTarget(
    val route: ResolvedRoute,
    val apiBaseUrl: String? = null,
)

/** Calibrated single-pass routing decision returned by [DecisionTurnClassifier]. */
data class DecisionTurnOutcome(
    val plan: RetrievalPlan,
    val routeIntent: String,
    val probabilities: Map<String, Double>,
    val latencyMs: Long,
    val modelId: String,
)

/**
 * Smart single-pass turn router powered by dedicated Decision Models (`gemini-decision-2`, `gemini-decision-1`,
 * `jev-1.16`, `gpt-6-luna-decision` via Google Decisions API or OpenCode Go System One API).
 *
 * Hard guardrails:
 * 1. Runs ONLY when the user explicitly enabled Decision Model routing and selected a dedicated decision model.
 * 2. Hard cap of **1 call per user turn** (`triggerMessageId` dedupe cache — never loops or re-invokes mid-turn).
 * 3. Zero tools, zero prose output tokens, strict wall-clock timeout ([timeoutMillis]).
 * 4. Consecutive-failure circuit breaker automatically falls back to [ContextPlanner] / T0 heuristics without errors.
 * 5. Records exact token usage, latency, and cost under `purpose = "decision"` linked to [triggerMessageId].
 */
class DecisionTurnClassifier(
    private val resolveTarget: suspend () -> DedicatedDecisionTarget?,
    private val dialects: DialectPortResolver,
    private val usageSink: BackgroundUsageSink? = null,
    private val isOnline: () -> Boolean = { true },
    private val timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
) {
    private class BreakerState(var consecutiveFailures: Int = 0, var skipsLeft: Int = 0)

    private val lock = SimpleLock()
    private val breakers = mutableMapOf<String, BreakerState>()
    private val turnCache = linkedMapOf<String, DecisionTurnOutcome>()

    /** True when online and a dedicated decision model target is configured locally (zero network calls). */
    suspend fun hasConfiguredTarget(): Boolean = isOnline() && resolveTarget() != null

    suspend fun classify(
        spaceId: SpaceId,
        chatId: ChatId,
        userMessage: String,
        triggerMessageId: MessageId?,
        heuristicPlan: RetrievalPlan,
        memoryFromEntities: Boolean,
        hasSpaceDocs: Boolean,
        hasMemories: Boolean,
        isHomeChat: Boolean = false,
        incognito: Boolean = false,
    ): DecisionTurnOutcome? {
        if (!isOnline()) return null
        val trimmed = userMessage.trim()
        if (trimmed.isEmpty()) return null

        // Hard anti-loop cap: at most 1 decision API call per user turn.
        val cacheKey = triggerMessageId?.value?.takeIf { it.isNotBlank() }
        if (cacheKey != null) {
            lock.withLock { turnCache[cacheKey] }?.let { return it }
        }

        val target = resolveTarget() ?: return null
        val port = (dialects.requirePort(target.route.account.dialect) as? Outcome.Success)?.value ?: return null
        val breakerKey = "${target.route.account.id.value}:${target.route.route.modelId}"

        val skipped = lock.withLock {
            val st = breakers.getOrPut(breakerKey) { BreakerState() }
            if (st.skipsLeft > 0) {
                st.skipsLeft--
                true
            } else {
                false
            }
        }
        if (skipped) {
            return null
        }

        val stateText = buildStateContext(
            userMessage = trimmed,
            hasMemories = hasMemories,
            hasSpaceDocs = hasSpaceDocs,
        )
        val allowSpawnQuestion = isHomeChat && !incognito && !isExplicitNewChatRequest(trimmed)
        val questions = if (allowSpawnQuestion) {
            ROUTING_QUESTIONS + (Q_SPAWN_THREAD to SPAWN_THREAD_QUESTION)
        } else {
            ROUTING_QUESTIONS
        }
        val req = DecisionRequest(
            account = target.route.account,
            modelId = target.route.route.modelId,
            stateText = stateText,
            questions = questions,
            apiBaseUrl = target.apiBaseUrl,
        )

        val result = try {
            withTimeoutOrNull(timeoutMillis) { port.decide(req) }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            null
        }

        val success = (result as? Outcome.Success)?.value
        if (success == null) {
            recordFailure(breakerKey)
            return null
        }

        recordSuccess(breakerKey)
        runCatching {
            usageSink?.record(
                BackgroundCall(
                    purpose = DECISION_PURPOSE,
                    route = target.route,
                    usage = success.usage,
                    chatId = chatId,
                    spaceId = spaceId,
                    triggerMessageId = triggerMessageId,
                    latencyMs = success.latencyMs,
                    costMicrosOverride = success.costMicrosOverride,
                ),
            )
        }

        fun noul(key: String): Double = (success.answers[key] as? DecisionAnswer.Noul)?.probability ?: 0.0
        val pWeb = noul(Q_WEB)
        val pMemory = noul(Q_MEMORY)
        val pNotes = noul(Q_NOTES_REMINDERS)
        val pDocs = noul(Q_SPACE_DOCS)
        val pHistory = noul(Q_HISTORY)
        val pCalendar = noul(Q_CALENDAR)
        val pT3Mcp = noul(Q_T3_MCP)
        val pSpawn = if (allowSpawnQuestion) noul(Q_SPAWN_THREAD) else 0.0
        val intent = (success.answers[Q_INTENT] as? DecisionAnswer.Choice)?.choice ?: INTENT_DIRECT

        val enableWeb = pWeb >= WEB_THRESHOLD || intent == INTENT_WEB
        val retrieveMemory = memoryFromEntities || (hasMemories && (pMemory >= MEMORY_THRESHOLD))
        val retrieveSpaceDocs = hasSpaceDocs && (pDocs >= DOCS_THRESHOLD)
        val retrieveLifeHub = pNotes >= NOTES_THRESHOLD || intent == INTENT_PERSONAL
        val retrieveHistory = heuristicPlan.retrieveHistory || pHistory >= HISTORY_THRESHOLD
        val enableCalendar = heuristicPlan.enableCalendar || pCalendar >= CALENDAR_THRESHOLD
        val t3Machines = if (heuristicPlan.t3Machines.isNotEmpty() || pT3Mcp >= T3_MCP_THRESHOLD) listOf("*") else emptyList()
        val mcpServers = if (heuristicPlan.mcpServers.isNotEmpty() || pT3Mcp >= T3_MCP_THRESHOLD) listOf("*") else emptyList()
        val spawnThread = allowSpawnQuestion && (
            pSpawn >= SPAWN_THREAD_THRESHOLD ||
                shouldSpawnThreadHeuristic(trimmed, isHomeChat = true, incognito = false)
            )
        val suggestedTitle = if (spawnThread) TitleService.heuristicTitle(trimmed) else null

        val complexityAnswer = success.answers[Q_COMPLEXITY] as? DecisionAnswer.Choice
        val complexityConfidence = complexityAnswer?.confidence
            ?: complexityAnswer?.probabilities?.get(COMPLEXITY_SIMPLE_FAST)
            ?: 0.0
        val complexity = if (
            complexityAnswer?.choice == COMPLEXITY_SIMPLE_FAST &&
            complexityConfidence >= COMPLEXITY_CONFIDENCE_THRESHOLD &&
            intent != INTENT_ACTION &&
            !spawnThread
        ) {
            TurnComplexity.SIMPLE_FAST
        } else {
            TurnComplexity.COMPLEX_MAIN
        }
        val routingHint = buildRoutingHint(enableWeb = enableWeb, retrieveSpaceDocs = retrieveSpaceDocs, retrieveNotes = pNotes >= NOTES_THRESHOLD)

        val plan = RetrievalPlan(
            retrieveMemory = retrieveMemory,
            retrieveHistory = retrieveHistory,
            memoryQueries = if (retrieveMemory) (heuristicPlan.memoryQueries + trimmed).map(String::trim).filter(String::isNotEmpty).distinct() else emptyList(),
            historyQueries = if (retrieveHistory) (heuristicPlan.historyQueries + trimmed).map(String::trim).filter(String::isNotEmpty).distinct() else emptyList(),
            t3Machines = t3Machines,
            mcpServers = mcpServers,
            enableWeb = enableWeb,
            enableCalendar = enableCalendar,
            enableDaemon = heuristicPlan.enableDaemon || pT3Mcp >= T3_MCP_THRESHOLD || intent == INTENT_ACTION,
            enableBrowser = heuristicPlan.enableBrowser,
            retrieveSpaceDocs = retrieveSpaceDocs,
            retrieveLifeHub = retrieveLifeHub,
            routingHint = routingHint,
            spawnThread = spawnThread,
            suggestedThreadTitle = suggestedTitle,
            complexity = complexity,
        )

        val probs = buildMap<String, Double> {
            put(Q_WEB, pWeb)
            put(Q_MEMORY, pMemory)
            put(Q_NOTES_REMINDERS, pNotes)
            put(Q_SPACE_DOCS, pDocs)
            put(Q_HISTORY, pHistory)
            put(Q_CALENDAR, pCalendar)
            put(Q_T3_MCP, pT3Mcp)
            if (allowSpawnQuestion) put(Q_SPAWN_THREAD, pSpawn)
            if (complexityAnswer != null) put(Q_COMPLEXITY, complexityConfidence)
        }
        val outcome = DecisionTurnOutcome(
            plan = plan,
            routeIntent = intent,
            probabilities = probs,
            latencyMs = success.latencyMs,
            modelId = success.modelId,
        )

        if (cacheKey != null) {
            lock.withLock {
                turnCache[cacheKey] = outcome
                while (turnCache.size > MAX_CACHED_TURNS) {
                    val firstKey = turnCache.keys.firstOrNull() ?: break
                    turnCache.remove(firstKey)
                }
            }
        }
        return outcome
    }

    private fun recordFailure(key: String) = lock.withLock {
        val st = breakers.getOrPut(key) { BreakerState() }
        st.consecutiveFailures++
        if (st.consecutiveFailures >= BREAKER_FAILURE_THRESHOLD) {
            st.skipsLeft = BREAKER_SKIP_TURNS
            st.consecutiveFailures = 0
        }
    }

    private fun recordSuccess(key: String) = lock.withLock {
        breakers[key]?.let {
            it.consecutiveFailures = 0
            it.skipsLeft = 0
        }
    }

    private fun buildStateContext(
        userMessage: String,
        hasMemories: Boolean,
        hasSpaceDocs: Boolean,
    ): String = buildString {
        appendLine("User message to route for personal AI assistant Kira:")
        appendLine(userMessage.take(MAX_STATE_CHARS))
        appendLine()
        append("Workspace state: has_saved_memories=").append(hasMemories)
        append(", has_space_documents=").append(hasSpaceDocs)
    }

    private fun buildRoutingHint(
        enableWeb: Boolean,
        retrieveSpaceDocs: Boolean,
        retrieveNotes: Boolean,
    ): String? {
        val lines = mutableListOf<String>()
        if (enableWeb) {
            lines += "This turn likely requires current, regional, or open-web information. Prefer calling web_search to verify facts and provide real URLs rather than guessing from stale training data."
        }
        if (retrieveSpaceDocs) {
            lines += "The user may be referring to uploaded documents in this Space; use knowledge_search if the excerpt above is incomplete."
        }
        if (retrieveNotes) {
            lines += "Check local notes, reminders, or Life Hub items with the matching tools when answering or updating personal items."
        }
        if (lines.isEmpty()) return null
        return "## Routing Hint\n" + lines.joinToString("\n")
    }

    private fun fmt(p: Double): String {
        val pct = (p * 100.0).toInt().coerceIn(0, 100)
        return "$pct%"
    }

    companion object {
        const val DECISION_PURPOSE = "decision"
        const val DEFAULT_TIMEOUT_MILLIS = 3_000L
        const val BREAKER_FAILURE_THRESHOLD = 3
        const val BREAKER_SKIP_TURNS = 5
        private const val MAX_CACHED_TURNS = 64
        private const val MAX_STATE_CHARS = 2_000

        const val Q_WEB = "needs_web_search"
        const val Q_MEMORY = "needs_memory"
        const val Q_NOTES_REMINDERS = "needs_notes_reminders"
        const val Q_SPACE_DOCS = "needs_space_docs"
        const val Q_HISTORY = "needs_history"
        const val Q_CALENDAR = "needs_calendar"
        const val Q_T3_MCP = "needs_t3_or_mcp"
        const val Q_INTENT = "route_intent"
        const val Q_SPAWN_THREAD = "should_spawn_thread"
        const val Q_COMPLEXITY = "turn_complexity"

        const val INTENT_DIRECT = "direct_chat"
        const val INTENT_WEB = "web_lookup"
        const val INTENT_PERSONAL = "personal_assistant"
        const val INTENT_ACTION = "action_or_coding"

        const val COMPLEXITY_SIMPLE_FAST = "simple_fast"
        const val COMPLEXITY_COMPLEX_MAIN = "complex_main"

        const val WEB_THRESHOLD = 0.55
        const val MEMORY_THRESHOLD = 0.50
        const val NOTES_THRESHOLD = 0.55
        const val DOCS_THRESHOLD = 0.55
        const val HISTORY_THRESHOLD = 0.60
        const val CALENDAR_THRESHOLD = 0.55
        const val T3_MCP_THRESHOLD = 0.55
        const val SPAWN_THREAD_THRESHOLD = 0.55
        const val COMPLEXITY_CONFIDENCE_THRESHOLD = 0.75

        val SPAWN_THREAD_QUESTION: DecisionQuestion.Noul = DecisionQuestion.Noul(
            instructions = "The user sent this message in the Main Kira home stream. Does it start an open-ended discussion, deep-dive into news/controversies/events, multi-turn topic conversation (e.g. 'عايز اتكلم معاك في موضوع...', 'let's discuss...'), research, coding/debugging, planning, shopping comparison, document analysis, or browser task that belongs in its own dedicated child thread rather than a quick 1-shot inline reply?",
            trueDescription = "Open-ended discussion, news/controversy deep-dive, multi-turn topic ('want to talk about...', 'عايز اتكلم معاك في موضوع...'), research, coding, planning, shopping, or browser task that warrants its own dedicated thread",
            falseDescription = "Quick 1-shot command or trivial reply: greeting, thanks ('شكراً'), simple reminder ('فكرني الساعة 6'), quick note, clock/math, or brief factual ping best kept inline in Main Kira",
        )

        private val QUICK_INLINE_PATTERNS = listOf(
            Regex("""^(hi|hello|hey|thanks|thank you|thx|ok|okay|cool|nice|good morning|good night|bye)\b[.!?]*$""", RegexOption.IGNORE_CASE),
            Regex("""^(remind me|set a reminder|add a reminder|what time|what day|timer|alarm)\b""", RegexOption.IGNORE_CASE),
        )

        private val AR_QUICK_INLINE_PREFIXES = listOf(
            "فكرني", "ذكرني", "حط تذكير", "اضف تذكير", "سجل ملاحظه", "سجل ملاحظة",
            "شكرا", "شكراً", "تمام", "ماشي", "اوكي", "اهلا", "أهلاً", "هاي", "سلام",
            "صباح الخير", "مساء الخير", "كام الساعه", "كام الساعة", "الساعه كام", "الساعة كام",
        ).map { dev.kira.core.common.ArabicNormalizer.normalizeText(it) }

        private val EN_SPAWN_TOPIC_CUES = listOf(
            "let's talk about", "lets talk about", "let's discuss", "lets discuss",
            "i want to talk about", "want to talk with you about", "can we discuss",
            "deep dive", "walk me through", "tell me the whole story", "what's going on with",
            "why are people", "help me plan", "help me research", "let's plan", "let's build",
            "let's debug", "help me compare", "help me decide", "shopping for",
        )

        private val AR_SPAWN_TOPIC_CUES = listOf(
            "اتكلم معاك في موضوع", "نتكلم في موضوع", "نتكلم عن موضوع", "اتكلم عن موضوع",
            "عايز اتكلم معاك", "عاوز اتكلم معاك", "عابز اتكلم معاك", "حابب اتكلم معاك",
            "عايز نتكلم", "عاوز نتكلم", "عابز نتكلم", "في موضوع", "الناس قالبه",
            "الناس زعلانه", "ايه قصه", "ايه حكايه", "احكيلي عن", "اشرحلي بالتفصيل",
            "ساعدني نخطط", "ساعدني نبحث", "عايز نخطط", "عاوز نخطط", "نقارن بين",
        ).map { dev.kira.core.common.ArabicNormalizer.normalizeText(it) }

        private val EXPLICIT_NEW_CHAT_EN = listOf(
            "create a new chat", "create new chat", "start a new chat", "start new chat",
            "open a new chat", "open new chat", "make a new chat", "make new chat",
            "create a new thread", "create new thread", "start a new thread", "open a new thread",
            "branch a new chat", "branch a new thread", "spawn a new chat", "spawn a chat",
        )

        private val EXPLICIT_NEW_CHAT_AR = listOf(
            "كريت شات", "تكريت شات", "اعمل شات", "تعمل شات", "افتح شات", "تفتح شات",
            "انشئ شات", "انشاء شات", "ابدا شات", "ابدأ شات", "شات جديد",
            "اعمل محادثه", "تعمل محادثه", "افتح محادثه", "انشئ محادثه", "محادثه جديده",
            "كريت ثريد", "اعمل ثريد", "افتح ثريد", "ثريد جديد",
        ).map { dev.kira.core.common.ArabicNormalizer.normalizeText(it) }

        /**
         * True when the user explicitly asked Kira to create/open a new chat or thread.
         * In that case `kira_thread_spawn` owns creation exclusively so auto-spawn NEVER collides
         * and creates a duplicate second chat for the same message.
         */
        fun isExplicitNewChatRequest(userMessage: String): Boolean {
            val trimmed = userMessage.trim()
            if (trimmed.isEmpty()) return false
            val lower = trimmed.lowercase()
            if (EXPLICIT_NEW_CHAT_EN.any { it in lower }) return true
            val normAr = dev.kira.core.common.ArabicNormalizer.normalizeText(lower)
            return EXPLICIT_NEW_CHAT_AR.any { it in normAr }
        }

        /**
         * EN + AR broad-discussion and multi-turn topic heuristic so open-ended discussions in `Main Kira`
         * reliably auto-spawn a focused thread while quick 1-shot commands stay inline.
         */
        fun shouldSpawnThreadHeuristic(
            userMessage: String,
            isHomeChat: Boolean,
            incognito: Boolean,
        ): Boolean {
            if (!isHomeChat || incognito) return false
            val trimmed = userMessage.trim()
            if (trimmed.length < 18) return false
            if (trimmed.startsWith("/")) return false
            if (isExplicitNewChatRequest(trimmed)) return false
            if (QUICK_INLINE_PATTERNS.any { it.containsMatchIn(trimmed) }) return false
            val normAr = dev.kira.core.common.ArabicNormalizer.normalizeText(trimmed.lowercase())
            if (AR_QUICK_INLINE_PREFIXES.any { normAr == it || normAr.startsWith("$it ") }) return false
            val lower = trimmed.lowercase()
            if (EN_SPAWN_TOPIC_CUES.any { it in lower }) return true
            if (AR_SPAWN_TOPIC_CUES.any { it in normAr }) return true
            return false
        }

        val ROUTING_QUESTIONS: Map<String, DecisionQuestion> = linkedMapOf(
            Q_WEB to DecisionQuestion.Noul(
                instructions = "Does answering this user message accurately require searching the live open internet (recent events, live news, prices, weather, local businesses/restaurants, GitHub repos, library docs, URLs, or external facts after training)?",
                trueDescription = "Needs live/current or external web lookup beyond static general knowledge",
                falseDescription = "Can be answered directly from general knowledge, personal stores, or local tools without web search",
            ),
            Q_MEMORY to DecisionQuestion.Noul(
                instructions = "Does answering this user message depend on recalling personal facts, preferences, diet, family, friends, work, home, habits, or past details the user previously told the assistant?",
                trueDescription = "Depends on stored personal context about the user",
                falseDescription = "General question, writing, math, coding, or standalone request needing no personal profile lookup",
            ),
            Q_NOTES_REMINDERS to DecisionQuestion.Noul(
                instructions = "Is the user asking about, creating, updating, checking off, or deleting personal notes, checklists, reminders, tasks, debts/exchanges, or Life Hub items?",
                trueDescription = "Involves personal notes, checklists, reminders, or Life Hub tracking",
                falseDescription = "Does not involve notes, reminders, or Life Hub items",
            ),
            Q_SPACE_DOCS to DecisionQuestion.Noul(
                instructions = "Is the user asking about uploaded documents, PDFs, files, or knowledge stored in the current Space?",
                trueDescription = "Refers to or depends on uploaded Space documents or files",
                falseDescription = "Does not refer to uploaded Space documents",
            ),
            Q_HISTORY to DecisionQuestion.Noul(
                instructions = "Does this message refer back to an earlier conversation, previous chat, or something previously discussed?",
                trueDescription = "Explicitly references prior conversations",
                falseDescription = "Self-contained turn not asking to search old chats",
            ),
            Q_CALENDAR to DecisionQuestion.Noul(
                instructions = "Does this message involve checking or managing calendar events, schedule, meetings, appointments, or free/busy time?",
                trueDescription = "Involves calendar schedule or meetings",
                falseDescription = "Does not involve calendar events",
            ),
            Q_T3_MCP to DecisionQuestion.Noul(
                instructions = "Does this message ask to inspect or run coding agents on a connected T3 machine, check PRs/repos on a paired machine, or call external MCP tools?",
                trueDescription = "Requires paired T3 coding agent or external MCP tool",
                falseDescription = "Does not require T3 machines or MCP tools",
            ),
            Q_INTENT to DecisionQuestion.Choice(
                instructions = "Pick the primary handling mode for this user message.",
                criteria = linkedMapOf(
                    INTENT_DIRECT to "Direct conversational reply, explanation, writing, translation, brainstorming, or static general knowledge",
                    INTENT_WEB to "Requires live open-web search, current news, docs, URLs, places, or verification",
                    INTENT_PERSONAL to "Involves personal memories, notes, reminders, Life Hub items, calendar, or Space documents",
                    INTENT_ACTION to "Requires external coding agents (T3) or external MCP tool execution",
                ),
            ),
            Q_COMPLEXITY to DecisionQuestion.Choice(
                instructions = "Classify whether this message can be answered accurately by a fast lightweight model or requires the main flagship reasoning model.",
                criteria = linkedMapOf(
                    COMPLEXITY_SIMPLE_FAST to "Greeting, thanks, brief acknowledgement, trivial conversion/translation, or quick simple factual reply needing no deep reasoning or multi-step planning",
                    COMPLEXITY_COMPLEX_MAIN to "Coding, debugging, architecture, multi-step analysis, nuanced writing, planning, tool orchestration, or anything where higher reasoning quality matters",
                ),
            ),
        )
    }
}
