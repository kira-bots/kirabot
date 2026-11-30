package dev.kira.domain.orchestrator

import dev.kira.core.model.ChatId
import dev.kira.core.model.SpaceId
import dev.kira.domain.conversations.RetrievalDecision
import dev.kira.domain.conversations.RetrievalGate
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One routing decision per turn (T-R1-ORCH-02, architecture §6.2, memory plan §5–6).
 *
 * T0 ([DeterministicRouter]) runs first and makes no model call. T1 ([ContextPlanner]) runs only when T0 says the
 * turn needs it and the space has not turned it off; when it fails, T0's heuristic plan is used. The resulting
 * [RetrievalPlan] decides both the turn's retrieval ([decide], asked by the conversation engine before it builds
 * the prompt) and the turn's tools ([scopesFor], asked by the orchestrator), so the planner runs at most once for a
 * turn.
 */
class TurnRouter(
    private val planner: ContextPlanner? = null,
    /** Per-space switch for T1; off leaves retrieval to T0's heuristics (architecture §6.2). */
    private val plannerEnabled: (SpaceId) -> Boolean = { true },
    private val webEnabled: (SpaceId) -> Boolean = { true },
    private val hasMcpServers: () -> Boolean = { false },
    private val hasT3Machines: () -> Boolean = { false },
    /** Memory subjects visible in the space: naming one retrieves memories about it. */
    private val knownEntities: (SpaceId) -> Set<String> = { emptySet() },
    /** Paired T3 machine names: naming one brings in the T3 tools. */
    private val knownT3Names: () -> Set<String> = { emptySet() },
) : RetrievalGate {
    private class Planned(val text: String, val plan: RetrievalPlan)

    private val lock = Mutex()
    private val latest = mutableMapOf<ChatId, Planned>()

    override suspend fun decide(spaceId: SpaceId, chatId: ChatId, userText: String): RetrievalDecision {
        val plan = planFor(spaceId, chatId, userText)
        return RetrievalDecision(memory = plan.retrieveMemory, queries = plan.memoryQueries)
    }

    /** The tools offered for this turn, from the plan [decide] made for the same text, or a new one. */
    suspend fun scopesFor(spaceId: SpaceId, chatId: ChatId, userText: String): Set<ToolScope> {
        val plan = lock.withLock { latest[chatId]?.takeIf { it.text == userText }?.plan }
            ?: planFor(spaceId, chatId, userText)
        return ToolSubsetter.scopesFor(plan, webEnabled(spaceId), hasMcpServers(), hasT3Machines())
    }

    /** Runs T0 and, when needed, T1 for [userText], and remembers the plan for the chat's turn. */
    suspend fun planFor(spaceId: SpaceId, chatId: ChatId, userText: String): RetrievalPlan {
        val plan = when (
            val t0 = DeterministicRouter.route(userText, knownEntities(spaceId), knownT3Names = knownT3Names())
        ) {
            is T0Decision.ProceedToModel -> when {
                t0.needsPlanner && planner != null ->
                    planner.plan(chatId, userText, t0.heuristicPlan, plannerEnabled(spaceId))
                else -> t0.heuristicPlan
            }
            // Slash commands, "stop" and whole-message math need no retrieval and only the base tools.
            else -> RetrievalPlan()
        }
        lock.withLock { latest[chatId] = Planned(userText, plan) }
        return plan
    }
}
