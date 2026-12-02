package dev.kira.domain.orchestrator

import dev.kira.core.common.ArabicNormalizer
import dev.kira.core.model.ChatId
import dev.kira.core.model.MessageRole
import dev.kira.core.model.Outcome
import dev.kira.core.model.RouteId
import dev.kira.domain.providers.BackgroundCall
import dev.kira.domain.providers.BackgroundUsageSink
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.DialectRegistry
import dev.kira.domain.providers.InferenceEvent
import dev.kira.domain.providers.InferenceMessage
import dev.kira.domain.providers.InferencePart
import dev.kira.domain.providers.InferenceRequest
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.ResponseSchema
import dev.kira.domain.providers.RouteSelector
import dev.kira.domain.providers.StopReason
import dev.kira.domain.providers.TokenUsage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** T0 deterministic pre-router outcome (architecture §6.2, zero model calls). */
sealed interface T0Decision {
    data object CancelActiveTurn : T0Decision
    data class SlashCommand(val command: String, val args: String) : T0Decision
    data class PureMath(val expression: String) : T0Decision
    data class ProceedToModel(val needsPlanner: Boolean, val heuristicPlan: RetrievalPlan) : T0Decision
}

@Serializable
data class RetrievalPlan(
    val retrieveMemory: Boolean = false,
    val retrieveHistory: Boolean = false,
    val memoryQueries: List<String> = emptyList(),
    val historyQueries: List<String> = emptyList(),
    val t3Machines: List<String> = emptyList(),
    val mcpServers: List<String> = emptyList(),
    val enableWeb: Boolean = false,
    val enableCalendar: Boolean = false,
)

/**
 * T0 deterministic router + heuristic retrieval gate (T-R1-ORCH-02, memory plan §5 & §8).
 * Runs in < 1 ms with zero model calls.
 */
object DeterministicRouter {
    private val STOP_WORDS = setOf("stop", "cancel", "cancel that", "nevermind", "توقف", "قف", "الغاء", "الغي")
    private val MATH_ONLY = Regex("""^\s*[-+]?[\d.]+(\s*[-+*/^%]\s*[-+]?[\d.()]+\s*)+$""")
    private val MEMORY_SIGNALS = listOf(
        "my ", "i prefer", "i like", "i told you", "remember", "remind me", "what do i", "who is my",
        "do i ", "did i ", "have i ", " am i ",
        "عندي", "افضل", "احب", "تتذكر", "قلت لك", "قلتلي", "مفضل", "فكرني", "ذكرني",
    )

    /**
     * Arabic says "my" with a suffix: the people, places and things a user most often asks about. Matched as whole
     * words, since short forms like "امي" also occur inside other words.
     */
    private val ARABIC_MY_WORDS = setOf(
        "اختي", "اخويا", "اخوي", "امي", "ابويا", "ابوي", "مراتي", "زوجتي", "جوزي", "زوجي", "ابني", "بنتي",
        "صاحبي", "صاحبتي", "مديري", "دكتوري", "عربيتي", "سيارتي", "شغلي", "بيتي", "ميلادي",
    )
    private val WORD_SPLIT = Regex("""[\s\p{Punct}؟،]+""")

    /**
     * "my" in front of something Kira itself holds (notes, calendar, reminders, T3 agents and threads, reviews) is
     * answered by that thing's tool, not by stored memories.
     */
    private val MY_APP_OBJECT = Regex(
        """\bmy (next |first |last |upcoming |coding )?(notes?|lists?|checklists?|calendar|schedule|meetings?|appointments?|events?|reminders?|agents?|approval|review|threads?|machines?|t3)\b""",
    )

    /** Asking for a reminder ("remind me to …", "فكرني بكره …") is a request, not a recall question. */
    private val REMINDER_REQUEST = Regex(
        """\b(remind me (to|in|at|on|tomorrow|tonight|every|about)\b|set (a |an )?reminder|ping me\b)|(فكرني|ذكرني).*(بكره|الساعه|بعد|يوم|النهارده|كل)|حط تذكير""",
    )
    private val REMINDER_WORDS = setOf("remind me", "فكرني", "ذكرني")

    /** An explicit request to save something is handled by `memory_save`; the words alone do not need a search. */
    private val SAVE_REQUEST = Regex("""^(please |can you |could you )?(remember|keep in mind|save (this|that) to memory|note to memory|افتكر|احفظ في الذاكره)""")

    /** First-person questions that a calendar answers when the turn is about the calendar ("do I have a meeting"). */
    private val SELF_QUESTION_WORDS = setOf("do i ", " am i ", "انا ")
    private val QUESTION_STARTS = listOf(
        "what", "which", "who", "whom", "whose", "when", "where", "why", "how", "do ", "does ", "did ", "is ",
        "are ", "can ", "could ", "remind me", "tell me",
        "ما ", "ماذا", "من ", "متى", "اين", "كيف", "هل ", "لماذا", "ليه", "امتى", "فين",
    )
    private val HISTORY_SIGNALS = listOf(
        "last time", "earlier", "previously", "you said", "we discussed", "as before",
        "المره الماضيه", "قبل كده", "سبق", "ناقشنا", "قلت لي",
    )
    private val T3_SIGNALS = listOf("t3", "agent", "thread", "machine", "pr ", "worktree", "الجهاز", "وكيل")
    private val CALENDAR_SIGNALS = listOf(
        "calendar", "schedule", "meeting", "appointment", "event", "today", "tomorrow", "this week", "next week",
        "am i free", "am i busy", "booked",
        "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
        "تقويم", "اجتماع", "مواعيد", "موعد", "النهارده", "بكره", "الاسبوع", "فاضي", "مشغول",
        "السبت", "الاحد", "الاثنين", "الاتنين", "الثلاثاء", "التلات", "الاربعاء", "الاربع", "الخميس", "الجمعه",
    )

    fun route(
        rawMessage: String,
        knownEntities: Set<String> = emptySet(),
        chatBoundToT3: Boolean = false,
        /** T3 machine and project names: naming one brings in the T3 tools (memory plan §5). */
        knownT3Names: Set<String> = emptySet(),
    ): T0Decision {
        val trimmed = rawMessage.trim()
        val norm = ArabicNormalizer.normalizeText(trimmed)
        if (norm in STOP_WORDS) return T0Decision.CancelActiveTurn
        if (trimmed.startsWith("/")) {
            val spaceIdx = trimmed.indexOf(' ')
            val cmd = if (spaceIdx == -1) trimmed.substring(1).lowercase() else trimmed.substring(1, spaceIdx).lowercase()
            val args = if (spaceIdx == -1) "" else trimmed.substring(spaceIdx + 1).trim()
            return T0Decision.SlashCommand(cmd, args)
        }
        if (MATH_ONLY.matches(trimmed)) return T0Decision.PureMath(trimmed)

        val entityHits = knownEntities.filter { e -> e.isNotBlank() && ArabicNormalizer.normalizeText(e) in norm }
        val wantsHistory = HISTORY_SIGNALS.any { it in norm }
        val t3NameHit = knownT3Names.any { n -> n.isNotBlank() && ArabicNormalizer.normalizeText(n) in norm }
        val wantsT3 = chatBoundToT3 || t3NameHit || T3_SIGNALS.any { it in norm }
        val wantsCalendar = CALENDAR_SIGNALS.any { it in norm }
        // Memory words, without the ones this turn uses for something else (routing eval, AT-ORCH-02: a search
        // that finds nothing the turn needs still costs prompt tokens and can mislead the model).
        val memoryText = " " + MY_APP_OBJECT.replace(norm, " ").replace("how do i ", " ") + " "
        val ignored = buildSet {
            if (REMINDER_REQUEST.containsMatchIn(norm)) addAll(REMINDER_WORDS)
            if (wantsCalendar) addAll(SELF_QUESTION_WORDS)
        }
        val words = norm.split(WORD_SPLIT)
        val wordSignals = MEMORY_SIGNALS.filter { it in memoryText } +
            listOfNotNull("انا ".takeIf { norm.startsWith(it) }, "my".takeIf { words.any { w -> w in ARABIC_MY_WORDS } })
        val wantsMemory = (!SAVE_REQUEST.containsMatchIn(norm) && wordSignals.any { it !in ignored }) || entityHits.isNotEmpty()

        val wordCount = norm.split(' ').count { it.isNotBlank() }
        val isShortChitChat = wordCount <= 3 && !wantsMemory && !wantsHistory && !wantsT3 && !wantsCalendar
        val isQuestion = '?' in trimmed || '؟' in trimmed || QUESTION_STARTS.any { norm.startsWith(it) }
        val signalKinds = listOf(wantsMemory, wantsHistory, wantsT3, wantsCalendar).count { it }
        val plan = RetrievalPlan(
            retrieveMemory = wantsMemory,
            retrieveHistory = wantsHistory,
            memoryQueries = if (wantsMemory) listOf(trimmed) else emptyList(),
            historyQueries = if (wantsHistory) listOf(trimmed) else emptyList(),
            t3Machines = if (wantsT3) listOf("*") else emptyList(),
            enableCalendar = wantsCalendar,
        )
        // T1 is only worth its latency where T0's plan is likely wrong (AT-ORCH-01/06): a recall question, whose raw
        // words are a poor keyword query for the stored memory ("my diet" vs "vegetarian"); a generic T3 word with
        // no machine named or bound ("agent", "thread"); or several kinds of context at once. Anything else (small
        // talk, a plain request, a statement that mentions "my", a named machine) keeps T0's plan with no model call.
        val needsPlanner = when {
            isShortChitChat || signalKinds == 0 -> false
            signalKinds >= 2 -> true
            wantsT3 && !chatBoundToT3 && !t3NameHit -> true
            (wantsMemory || wantsHistory) && isQuestion -> true
            else -> false
        }
        return T0Decision.ProceedToModel(needsPlanner = needsPlanner, heuristicPlan = plan)
    }
}

/** 3-turn topic hash cache avoiding redundant retrieval calls on follow-ups (T-R1-ORCH-02, memory plan §5). */
class TopicHashCache(private val maxTurnsValid: Int = 3) {
    private data class Entry(val topicHash: String, val plan: RetrievalPlan, var turnsRemaining: Int)

    private val entries = mutableMapOf<ChatId, Entry>()

    fun lookup(chatId: ChatId, normalizedText: String): RetrievalPlan? {
        val hash = topicHash(normalizedText)
        val existing = entries[chatId] ?: return null
        if (existing.topicHash == hash && existing.turnsRemaining > 0) {
            existing.turnsRemaining--
            return existing.plan
        }
        return null
    }

    fun put(chatId: ChatId, normalizedText: String, plan: RetrievalPlan) {
        entries[chatId] = Entry(topicHash(normalizedText), plan, maxTurnsValid)
    }

    private fun topicHash(normalized: String): String =
        normalized.split(' ').filter { it.length > 3 }.sorted().distinct().take(6).joinToString("|")
}

/**
 * Computes the minimal tool-scope set for a turn to keep prompt schemas small & cacheable (T-R1-ORCH-02,
 * memory plan §6 "Tool subsetting"): the base and memory tools always; web tools when web is enabled; T3 tools
 * when T3 is mentioned or the chat is bound and a machine is paired; MCP tools when a server is in scope; calendar
 * tools when the plan asks for the calendar. R1 has no per-space server assignment, so every enabled MCP server is
 * in scope.
 */
object ToolSubsetter {
    fun scopesFor(
        plan: RetrievalPlan,
        webEnabledInSpace: Boolean,
        hasMcpServers: Boolean,
        hasT3Machines: Boolean,
    ): Set<ToolScope> = buildSet {
        add(ToolScope.BASE)
        add(ToolScope.MEMORY)
        if (webEnabledInSpace) add(ToolScope.WEB)
        if (plan.enableCalendar) add(ToolScope.CALENDAR)
        if (hasT3Machines && plan.t3Machines.isNotEmpty()) add(ToolScope.T3)
        if (hasMcpServers) add(ToolScope.MCP)
    }
}

/** Diagnostic reason emitted whenever [ContextPlanner] falls back to the heuristic plan (Issue #34). */
enum class PlannerFallbackReason {
    DISABLED,
    NO_FAST_ROUTE,
    NO_DIALECT_PORT,
    STREAM_FAILED,
    TRUNCATED_MAX_TOKENS,
    EMPTY_OUTPUT,
    INVALID_JSON,

    /** T1 did not answer within its latency budget ([ContextPlanner.DEFAULT_BUDGET_MILLIS], AT-ORCH-06). */
    TIMEOUT,

    /**
     * T1 was not called: its route missed the budget [ContextPlanner.SLOW_ROUTE_TIMEOUTS] times in a row, so the
     * next [ContextPlanner.SLOW_ROUTE_SKIPS] eligible turns keep T0's plan without waiting, then T1 is tried again.
     */
    SLOW_ROUTE,
}

data class PlannerFallbackEvent(
    val chatId: ChatId,
    val routeId: RouteId?,
    val modelId: String?,
    val reason: PlannerFallbackReason,
    val detail: String? = null,
)

/**
 * T1 Context Planner: calls the Fast route with a strict JSON schema (no tools) to decide
 * what retrieval should run.
 * - Bounded by [budgetMillis] (600 ms, AT-ORCH-06). On timeout, failure or bad output the turn uses T0's heuristic
 *   plan. A plan T1 does return is merged with T0's: T1 can add memory queries, the T3 tools or the calendar, but
 *   never drops what T0's deterministic signals asked for, so planning can only widen a turn's context. Neither
 *   path grants anything: tool approvals, space isolation and memory visibility are enforced where tools run and
 *   memories are read, not here.
 * - On reasoning Fast routes (`gpt-5*`, `o1*`, `o3*`, `o4*`, etc.), uses minimal/low reasoning effort,
 *   skips reasoning summaries, and raises `maxOutputTokens` to 1,024 so internal reasoning does not
 *   exhaust the cap before JSON output (Issue #34).
 * - Records every fallback with a typed [PlannerFallbackReason] for diagnostics and usage visibility.
 */
class ContextPlanner(
    private val routeSelector: RouteSelector,
    private val dialects: DialectRegistry,
    private val topicCache: TopicHashCache = TopicHashCache(),
    private val onFallback: ((PlannerFallbackEvent) -> Unit)? = null,
    /** Records each planner call's token usage, so planning is counted like the turn it serves. */
    private val usageSink: BackgroundUsageSink? = null,
    /** The most T1 may add to a turn before it falls back to T0's plan (AT-ORCH-06). */
    private val budgetMillis: Long = DEFAULT_BUDGET_MILLIS,
) {
    private val json = Json { ignoreUnknownKeys = true }

    /** Per Fast route: budget misses in a row and turns left to skip T1 (see [PlannerFallbackReason.SLOW_ROUTE]). */
    private class RouteSpeed(var timeoutsInARow: Int = 0, var skipsLeft: Int = 0)

    private val speeds = mutableMapOf<String, RouteSpeed>()
    private val speedLock = Mutex()

    /** Most recent fallback recorded by [plan], or null if the last call succeeded or hit cache. */
    var lastFallback: PlannerFallbackEvent? = null
        private set

    private fun recordFallback(
        chatId: ChatId,
        routeId: RouteId?,
        modelId: String?,
        reason: PlannerFallbackReason,
        detail: String? = null,
    ): RetrievalPlan? {
        val event = PlannerFallbackEvent(chatId, routeId, modelId, reason, detail)
        lastFallback = event
        onFallback?.invoke(event)
        return null
    }

    suspend fun plan(
        chatId: ChatId,
        userMessage: String,
        fallback: RetrievalPlan,
        plannerEnabled: Boolean = true,
    ): RetrievalPlan {
        if (!plannerEnabled) {
            recordFallback(chatId, null, null, PlannerFallbackReason.DISABLED)
            return fallback
        }
        val norm = ArabicNormalizer.normalizeText(userMessage)
        topicCache.lookup(chatId, norm)?.let {
            lastFallback = null
            return mergeWithHeuristic(it, fallback)
        }

        val fastRoute = when (val r = routeSelector.select(ModelRole.FAST)) {
            is Outcome.Failure -> {
                recordFallback(chatId, null, null, PlannerFallbackReason.NO_FAST_ROUTE, r.error.detail)
                return fallback
            }
            is Outcome.Success -> r.value
        }
        val port = when (val p = dialects.requirePort(fastRoute.account.dialect)) {
            is Outcome.Failure -> {
                recordFallback(chatId, fastRoute.route.id, fastRoute.route.modelId, PlannerFallbackReason.NO_DIALECT_PORT, p.error.detail)
                return fallback
            }
            is Outcome.Success -> p.value
        }
        val modelId = fastRoute.route.modelId
        val skipped = speedLock.withLock {
            val speed = speeds.getOrPut(fastRoute.route.id.value) { RouteSpeed() }
            if (speed.skipsLeft > 0) {
                speed.skipsLeft -= 1
                speed.skipsLeft
            } else {
                null
            }
        }
        if (skipped != null) {
            recordFallback(chatId, fastRoute.route.id, modelId, PlannerFallbackReason.SLOW_ROUTE, "$skipped more turn(s) before T1 is tried again")
            return fallback
        }
        val req = buildRequest(
            route = fastRoute.route,
            account = fastRoute.account,
            userMessage = userMessage,
            capabilitiesReasoning = fastRoute.capabilities.reasoning,
        )
        val out = StringBuilder()
        var failureDetail: String? = null
        var stopReason: StopReason? = null
        var usage: TokenUsage? = null
        // The call runs on the caller's dispatcher but in its own job: the turn waits for it only up to the budget,
        // and a call past it is cancelled and finishes unwinding, and records its usage, without holding the turn.
        val call = CoroutineScope(currentCoroutineContext() + SupervisorJob()).async {
            try {
                port.stream(req).collect { ev ->
                    when (ev) {
                        is InferenceEvent.TextDelta -> out.append(ev.text)
                        is InferenceEvent.Failed -> failureDetail = ev.error.detail
                        is InferenceEvent.Completed -> stopReason = ev.stopReason
                        is InferenceEvent.Usage -> usage = ev.usage
                        else -> Unit
                    }
                }
            } finally {
                // A cancelled call was still sent; without a usage event the ledger marks it estimated.
                withContext(NonCancellable) { usageSink?.record(BackgroundCall(PLANNER_PURPOSE, fastRoute, usage, chatId = chatId)) }
            }
        }
        // The turn waits for the budget and no longer: cancelling does not wait for the HTTP call to unwind.
        val finished = try {
            withTimeoutOrNull(budgetMillis) { call.await() } != null
        } catch (cancelled: CancellationException) {
            call.cancel()
            throw cancelled
        }
        if (!finished) call.cancel()
        speedLock.withLock {
            val speed = speeds.getOrPut(fastRoute.route.id.value) { RouteSpeed() }
            if (finished) {
                speed.timeoutsInARow = 0
            } else if (++speed.timeoutsInARow >= SLOW_ROUTE_TIMEOUTS) {
                speed.skipsLeft = SLOW_ROUTE_SKIPS
            }
        }
        if (!finished) {
            recordFallback(chatId, fastRoute.route.id, modelId, PlannerFallbackReason.TIMEOUT, "$budgetMillis ms")
            return fallback
        }
        if (failureDetail != null) {
            recordFallback(chatId, fastRoute.route.id, modelId, PlannerFallbackReason.STREAM_FAILED, failureDetail)
            return fallback
        }
        if (out.isBlank()) {
            val reason = if (stopReason == StopReason.MAX_TOKENS) {
                PlannerFallbackReason.TRUNCATED_MAX_TOKENS
            } else {
                PlannerFallbackReason.EMPTY_OUTPUT
            }
            recordFallback(chatId, fastRoute.route.id, modelId, reason, stopReason?.name)
            return fallback
        }
        val parsed = runCatching { json.decodeFromString<RetrievalPlan>(out.toString().trim()) }.getOrNull()
        if (parsed == null) {
            recordFallback(chatId, fastRoute.route.id, modelId, PlannerFallbackReason.INVALID_JSON, stopReason?.name)
            return fallback
        }
        lastFallback = null
        topicCache.put(chatId, norm, parsed)
        return mergeWithHeuristic(parsed, fallback)
    }

    companion object {
        const val PLANNER_PURPOSE: String = "context_planner"

        /** AT-ORCH-06: T1 adds at most this much to a turn's time to first token. */
        const val DEFAULT_BUDGET_MILLIS: Long = 600

        /** Budget misses in a row after which a route's T1 calls are paused (the live bench saw 4 of 4 miss). */
        const val SLOW_ROUTE_TIMEOUTS: Int = 2

        /** Eligible turns that keep T0's plan without calling a paused route, before T1 is tried again. */
        const val SLOW_ROUTE_SKIPS: Int = 8

        /** T1's plan, widened by everything T0's deterministic [heuristic] plan asked for. */
        fun mergeWithHeuristic(planned: RetrievalPlan, heuristic: RetrievalPlan): RetrievalPlan = RetrievalPlan(
            retrieveMemory = planned.retrieveMemory || heuristic.retrieveMemory,
            retrieveHistory = planned.retrieveHistory || heuristic.retrieveHistory,
            memoryQueries = (
                (if (planned.retrieveMemory) planned.memoryQueries else emptyList()) +
                    (if (heuristic.retrieveMemory) heuristic.memoryQueries else emptyList())
                ).map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
            historyQueries = (planned.historyQueries + heuristic.historyQueries).distinct(),
            t3Machines = (planned.t3Machines + heuristic.t3Machines).distinct(),
            mcpServers = (planned.mcpServers + heuristic.mcpServers).distinct(),
            enableWeb = planned.enableWeb || heuristic.enableWeb,
            enableCalendar = planned.enableCalendar || heuristic.enableCalendar,
        )
        /** Request option the Gemini adapter reads as `thinkingConfig.thinkingLevel` (GeminiAdapter.THINKING_LEVEL). */
        const val GEMINI_THINKING_LEVEL_OPTION: String = "thinking_level"
        const val GEMINI_PLANNER_THINKING_LEVEL: String = "minimal"
        const val STANDARD_PLANNER_MAX_TOKENS: Int = 300
        const val REASONING_PLANNER_MAX_TOKENS: Int = 1_024

        /** Builds the exact [InferenceRequest] used by [ContextPlanner] (shared by live smoke probes, Issue #34). */
        fun buildRequest(
            route: dev.kira.domain.providers.ProviderRoute,
            account: dev.kira.domain.providers.ProviderAccount,
            userMessage: String,
            capabilitiesReasoning: Boolean = false,
        ): InferenceRequest {
            val isReasoning = capabilitiesReasoning || isReasoningModelId(route.modelId)
            val plannerOptions = if (isReasoning && account.dialect == Dialect.GEMINI) {
                // Gemini thinks by default, and its thoughts alone overran the budget; "minimal" is its lowest level.
                buildJsonObject { put(GEMINI_THINKING_LEVEL_OPTION, GEMINI_PLANNER_THINKING_LEVEL) }
            } else if (isReasoning) {
                val effort = if (route.modelId.lowercase().startsWith("gpt-5")) "minimal" else "low"
                buildJsonObject {
                    put("reasoning_effort", effort)
                    put("skip_reasoning_summary", true)
                }
            } else {
                JsonObject(emptyMap())
            }
            return InferenceRequest(
                route = route,
                account = account,
                systemPrompt = PLANNER_SYSTEM_PROMPT,
                messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text(userMessage)))),
                tools = emptyList(), // Planner NEVER gets tools (T-R1-ORCH-02 security rule)
                maxOutputTokens = if (isReasoning) REASONING_PLANNER_MAX_TOKENS else STANDARD_PLANNER_MAX_TOKENS,
                temperature = if (isReasoning) null else 0.0,
                responseSchema = ResponseSchema(name = "retrieval_plan", schema = PLANNER_SCHEMA, strict = true),
                options = plannerOptions,
            )
        }

        internal fun isReasoningModelId(modelId: String): Boolean {
            val id = modelId.lowercase()
            return id.startsWith("o1") ||
                id.startsWith("o3") ||
                id.startsWith("o4") ||
                id.startsWith("gpt-5") ||
                id.contains("deepseek-r1") ||
                id.contains("qwq") ||
                id.contains("thinking")
        }

        // Only the fields the app acts on, so the reply is short and arrives fast (AT-ORCH-06). Memory search is by
        // keyword over memories that are mostly stored in English, and the turn also searches with the user's own
        // words, so the planner's queries are short English keyword phrases. Tuned on planner-dev.tsv only.
        internal const val PLANNER_SYSTEM_PROMPT =
            "You plan context for a personal assistant. Set retrieveMemory to true when a good answer depends on " +
                "something personal about the user: their preferences, diet, health, family, friends, pets, home, " +
                "work, car, devices, hobbies, plans or what they told you before. That includes requests, not only " +
                "questions (\"suggest a lunch that suits me\", \"my dog is sick, where do I take him?\"), and any " +
                "language, Arabic included. Set it to false for general knowledge, writing, translation, math and " +
                "small talk. memoryQueries: 1-3 short English keyword phrases naming the fact to look up, e.g. " +
                "\"diet food\", \"sister birthday\", \"dog vet clinic\". t3Machines: [\"*\"] only for coding " +
                "agents on the user's machines. enableCalendar: only for the user's schedule, meetings or free time. " +
                "Return JSON matching the schema only."

        val PLANNER_SCHEMA = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            put(
                "properties",
                buildJsonObject {
                    put("retrieveMemory", buildJsonObject { put("type", "boolean") })
                    put("memoryQueries", buildJsonObject { put("type", "array"); put("items", buildJsonObject { put("type", "string") }) })
                    put("t3Machines", buildJsonObject { put("type", "array"); put("items", buildJsonObject { put("type", "string") }) })
                    put("enableCalendar", buildJsonObject { put("type", "boolean") })
                },
            )
            // OpenAI strict structured outputs require every property in `required` (Issue #19).
            put(
                "required",
                buildJsonArray {
                    add(kotlinx.serialization.json.JsonPrimitive("retrieveMemory"))
                    add(kotlinx.serialization.json.JsonPrimitive("memoryQueries"))
                    add(kotlinx.serialization.json.JsonPrimitive("t3Machines"))
                    add(kotlinx.serialization.json.JsonPrimitive("enableCalendar"))
                },
            )
        }
    }
}
