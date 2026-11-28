package dev.kira.domain.orchestrator

import dev.kira.core.common.ArabicNormalizer
import dev.kira.core.model.ChatId
import dev.kira.core.model.MessageRole
import dev.kira.core.model.Outcome
import dev.kira.domain.providers.DialectRegistry
import dev.kira.domain.providers.InferenceEvent
import dev.kira.domain.providers.InferenceMessage
import dev.kira.domain.providers.InferencePart
import dev.kira.domain.providers.InferenceRequest
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.ResponseSchema
import dev.kira.domain.providers.RouteSelector
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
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
        "my ", "i prefer", "i like", "i told you", "remember", "what do i", "who is my",
        "عندي", "افضل", "احب", "تتذكر", "قلت لك", "قلتلي", "مفضل",
    )
    private val HISTORY_SIGNALS = listOf(
        "last time", "earlier", "previously", "you said", "we discussed", "as before",
        "المره الماضيه", "قبل كده", "سبق", "ناقشنا", "قلت لي",
    )
    private val T3_SIGNALS = listOf("t3", "agent", "thread", "machine", "pr ", "worktree", "الجهاز", "وكيل")
    private val CALENDAR_SIGNALS = listOf("calendar", "schedule", "meeting", "today", "tomorrow", "تقويم", "اجتماع", "مواعيد")

    fun route(
        rawMessage: String,
        knownEntities: Set<String> = emptySet(),
        chatBoundToT3: Boolean = false,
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
        val wantsMemory = MEMORY_SIGNALS.any { it in norm } || entityHits.isNotEmpty()
        val wantsHistory = HISTORY_SIGNALS.any { it in norm }
        val wantsT3 = chatBoundToT3 || T3_SIGNALS.any { it in norm }
        val wantsCalendar = CALENDAR_SIGNALS.any { it in norm }

        val wordCount = norm.split(' ').count { it.isNotBlank() }
        val isShortChitChat = wordCount <= 3 && !wantsMemory && !wantsHistory && !wantsT3 && !wantsCalendar
        val plan = RetrievalPlan(
            retrieveMemory = wantsMemory,
            retrieveHistory = wantsHistory,
            memoryQueries = if (wantsMemory) listOf(trimmed) else emptyList(),
            historyQueries = if (wantsHistory) listOf(trimmed) else emptyList(),
            t3Machines = if (wantsT3) listOf("*") else emptyList(),
            enableCalendar = wantsCalendar,
        )
        return T0Decision.ProceedToModel(
            needsPlanner = !isShortChitChat && (wantsMemory || wantsHistory || wantsT3 || wordCount >= 8),
            heuristicPlan = plan,
        )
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

/** Computes the minimal tool-scope set for a turn to keep prompt schemas small & cacheable (T-R1-ORCH-02). */
object ToolSubsetter {
    fun scopesFor(
        plan: RetrievalPlan,
        webEnabledInSpace: Boolean,
        hasMcpServers: Boolean,
        hasT3Machines: Boolean,
    ): Set<ToolScope> = buildSet {
        add(ToolScope.BASE)
        add(ToolScope.MEMORY)
        if (webEnabledInSpace && plan.enableWeb) add(ToolScope.WEB)
        if (plan.enableCalendar) add(ToolScope.CALENDAR)
        if (hasT3Machines && plan.t3Machines.isNotEmpty()) add(ToolScope.T3)
        if (hasMcpServers && plan.mcpServers.isNotEmpty()) add(ToolScope.MCP)
    }
}

/**
 * T1 Context Planner: calls the Fast route with a strict JSON schema (≤ 300 tokens, no tools) to decide
 * what retrieval should run. Falls back cleanly to [fallback] if no Fast route exists or parsing fails.
 */
class ContextPlanner(
    private val routeSelector: RouteSelector,
    private val dialects: DialectRegistry,
    private val topicCache: TopicHashCache = TopicHashCache(),
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun plan(
        chatId: ChatId,
        userMessage: String,
        fallback: RetrievalPlan,
        plannerEnabled: Boolean = true,
    ): RetrievalPlan {
        if (!plannerEnabled) return fallback
        val norm = ArabicNormalizer.normalizeText(userMessage)
        topicCache.lookup(chatId, norm)?.let { return it }

        val fastRoute = when (val r = routeSelector.select(ModelRole.FAST)) {
            is Outcome.Failure -> return fallback
            is Outcome.Success -> r.value
        }
        val port = when (val p = dialects.requirePort(fastRoute.account.dialect)) {
            is Outcome.Failure -> return fallback
            is Outcome.Success -> p.value
        }
        val req = InferenceRequest(
            route = fastRoute.route,
            account = fastRoute.account,
            systemPrompt = PLANNER_SYSTEM_PROMPT,
            messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text(userMessage)))),
            tools = emptyList(), // Planner NEVER gets tools (T-R1-ORCH-02 security rule)
            maxOutputTokens = 300,
            temperature = if (fastRoute.capabilities.reasoning) null else 0.0,
            responseSchema = ResponseSchema(name = "retrieval_plan", schema = PLANNER_SCHEMA, strict = true),
        )
        val out = StringBuilder()
        var failed = false
        port.stream(req).collect { ev ->
            when (ev) {
                is InferenceEvent.TextDelta -> out.append(ev.text)
                is InferenceEvent.Failed -> failed = true
                else -> Unit
            }
        }
        if (failed || out.isBlank()) return fallback
        val parsed = runCatching { json.decodeFromString<RetrievalPlan>(out.toString().trim()) }.getOrNull() ?: return fallback
        topicCache.put(chatId, norm, parsed)
        return parsed
    }

    companion object {
        private const val PLANNER_SYSTEM_PROMPT =
            "Decide what personal memory, chat history, T3 machines, MCP servers, web or calendar context " +
                "is needed to answer the user message. Return JSON matching the schema only."

        val PLANNER_SCHEMA = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            put(
                "properties",
                buildJsonObject {
                    put("retrieveMemory", buildJsonObject { put("type", "boolean") })
                    put("retrieveHistory", buildJsonObject { put("type", "boolean") })
                    put("memoryQueries", buildJsonObject { put("type", "array"); put("items", buildJsonObject { put("type", "string") }) })
                    put("historyQueries", buildJsonObject { put("type", "array"); put("items", buildJsonObject { put("type", "string") }) })
                    put("t3Machines", buildJsonObject { put("type", "array"); put("items", buildJsonObject { put("type", "string") }) })
                    put("mcpServers", buildJsonObject { put("type", "array"); put("items", buildJsonObject { put("type", "string") }) })
                    put("enableWeb", buildJsonObject { put("type", "boolean") })
                    put("enableCalendar", buildJsonObject { put("type", "boolean") })
                },
            )
            // OpenAI strict structured outputs require every property in `required` (Issue #19).
            put(
                "required",
                buildJsonArray {
                    add(kotlinx.serialization.json.JsonPrimitive("retrieveMemory"))
                    add(kotlinx.serialization.json.JsonPrimitive("retrieveHistory"))
                    add(kotlinx.serialization.json.JsonPrimitive("memoryQueries"))
                    add(kotlinx.serialization.json.JsonPrimitive("historyQueries"))
                    add(kotlinx.serialization.json.JsonPrimitive("t3Machines"))
                    add(kotlinx.serialization.json.JsonPrimitive("mcpServers"))
                    add(kotlinx.serialization.json.JsonPrimitive("enableWeb"))
                    add(kotlinx.serialization.json.JsonPrimitive("enableCalendar"))
                },
            )
        }
    }
}
