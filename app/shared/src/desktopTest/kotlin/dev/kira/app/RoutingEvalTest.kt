package dev.kira.app

import dev.kira.core.model.ChatId
import dev.kira.core.model.SpaceId
import dev.kira.domain.orchestrator.DeterministicRouter
import dev.kira.domain.orchestrator.T0Decision
import dev.kira.domain.orchestrator.ToolScope
import dev.kira.domain.orchestrator.TurnRouter
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The router half of the routing eval (AT-ORCH-01/02) on all 300 labeled turns, with no model: T0's decisions, the
 * memory retrieval they ask for, and the tool scopes the turn is offered (a tool that is not offered cannot be
 * chosen). The model half, which tools the model actually calls, is `LiveRoutingEvalTest`.
 *
 * Context: the eval's memory subjects are known entities, two T3 machines are paired, an MCP server is connected
 * and web reading is on, so every scope can be offered.
 */
class RoutingEvalTest {
    private val router = TurnRouter(
        planner = null,
        webEnabled = { true },
        hasMcpServers = { true },
        hasT3Machines = { true },
        knownEntities = { RoutingEvalSet.KNOWN_ENTITIES },
        knownT3Names = { RoutingEvalSet.T3_MACHINES },
    )

    private data class Decided(
        val row: RoutingEvalSet.Row,
        val planner: Boolean,
        /** T1 would run in the eval's space, which has memories (TurnRouter: needsPlanner, or plannerUseful). */
        val plannerInSpace: Boolean,
        val memory: Boolean,
        val history: Boolean,
        val scopes: Set<ToolScope>,
    ) {
        /** Every required tool group has a tool whose scope is offered. */
        val offered get() = row.groups.filter { !it.optional }.all { g -> g.alternatives.any { RoutingEvalSet.scopeOf(it) in scopes } }
        val retrieves get() = memory || history
    }

    private data class Summary(
        val report: String,
        val offeredOk: Int,
        val needing: Int,
        val trivialOk: Int,
        val trivial: Int,
        val unneeded: Int,
        val total: Int,
    )

    @Test fun theRouterOffersTheRightToolsAndRetrievesOnlyWhenNeeded(): Unit = runBlocking {
        val rows = RoutingEvalSet.rows
        assertEquals(300, rows.size, "the routing set has 300 labeled turns")
        assertEquals(rows.size, rows.map { it.id }.toSet().size, "row IDs are unique")
        val s = evaluate(rows, "Routing eval, router half (T0, no model; ${rows.size} turns)", "Category") { it.category }
        println(s.report)
        System.getenv("KIRA_EVAL_REPORT")?.takeIf { it.isNotBlank() }?.let { java.io.File(it).apply { parentFile?.mkdirs() }.writeText(s.report) }
        assertTrue(s.offeredOk * 100 >= s.needing * 90, "required tool offered on fewer than 90% of tool turns.\n${s.report}")
        assertEquals(s.trivial, s.trivialOk, "trivial turns must be one plain model call.\n${s.report}")
        assertTrue(s.unneeded * 100 <= s.total * 15, "more than 15% of turns retrieve with nothing needed.\n${s.report}")
    }

    /**
     * The same measures on the held-out set, reported by slice. It asserts only that the set is well formed: the
     * numbers are evidence for the qualification report, and a miss here must not lead to tuning the router on
     * these rows (they would stop being held out).
     */
    @Test fun heldOutRoutingReport(): Unit = runBlocking {
        val rows = RoutingEvalSet.heldOut
        assertEquals(74, rows.size, "the held-out set has 74 labeled turns")
        assertEquals(rows.size, rows.map { it.id }.toSet().size, "row IDs are unique")
        assertTrue(rows.none { r -> RoutingEvalSet.rows.any { it.text == r.text } }, "no held-out turn repeats a development turn")
        val s = evaluate(rows, "Held-out routing eval, router half (T0, no model; ${rows.size} turns)", "Slice", RoutingEvalSet::sliceOf)
        println(s.report)
        System.getenv("KIRA_EVAL_HELDOUT_REPORT")?.takeIf { it.isNotBlank() }?.let { java.io.File(it).apply { parentFile?.mkdirs() }.writeText(s.report) }
    }

    /**
     * Development slice 3 (AT-ORCH-01 after held-out 2): every chit-chat turn is one plain call, and every control that
     * opens socially but asks for something keeps its tool and its memory search. It may be tuned against; the
     * frozen held-out 3 set is never read offline.
     */
    @Test fun socialTurnsOfDevelopmentSlice3AreOnePlainCall(): Unit = runBlocking {
        val rows = RoutingEvalSet.dev3
        assertEquals(48, rows.size, "development slice 3 has 48 labeled turns")
        assertEquals(rows.size, rows.map { it.id }.toSet().size, "row IDs are unique")
        val earlier = (RoutingEvalSet.rows + RoutingEvalSet.dev2 + RoutingEvalSet.heldOut + RoutingEvalSet.heldOut2).map { it.text }.toSet()
        assertTrue(rows.none { it.text in earlier }, "no slice 3 turn repeats an earlier turn")
        val s = evaluate(rows, "Routing eval slice 3, router half (T0, no model; ${rows.size} turns)", "Category") { it.category }
        println(s.report)
        assertEquals(s.trivial, s.trivialOk, "chit-chat turns must be one plain model call.\n${s.report}")
        assertEquals(s.needing, s.offeredOk, "every control's required tool must be offered.\n${s.report}")
        assertTrue(s.unneeded * 100 <= s.total * 15, "more than 15% of slice 3 turns retrieve with nothing needed.\n${s.report}")
    }

    private suspend fun evaluate(
        rows: List<RoutingEvalSet.Row>,
        title: String,
        groupLabel: String,
        groupOf: (RoutingEvalSet.Row) -> String,
    ): Summary {
        val space = SpaceId("eval")
        val decided = rows.map { row ->
            val chat = ChatId("eval-${row.id}")
            val t0 = DeterministicRouter.route(row.text, RoutingEvalSet.KNOWN_ENTITIES, knownT3Names = RoutingEvalSet.T3_MACHINES)
            val plan = router.planFor(space, chat, row.text)
            Decided(
                row = row,
                planner = t0 is T0Decision.ProceedToModel && t0.needsPlanner,
                plannerInSpace = t0 is T0Decision.ProceedToModel && (t0.needsPlanner || t0.plannerUseful),
                memory = plan.retrieveMemory,
                history = plan.retrieveHistory,
                scopes = router.scopesFor(space, chat, row.text),
            )
        }

        fun pct(n: Int, of: Int) = if (of == 0) "-" else "%.1f%%".format(100.0 * n / of)
        val report = StringBuilder("## $title\n\n")
        report.append("| $groupLabel | Turns | Tool offered | Retrieves | Planner asked | Extra Tier-2 scopes (T3/MCP/Daemon/Browser) |\n| --- | --- | --- | --- | --- | --- |\n")
        decided.groupBy { groupOf(it.row) }.forEach { (group, ds) ->
            val needing = ds.filter { it.row.needsTool }
            val extra = ds.count { d ->
                val wanted = d.row.groups.flatMap { g -> g.alternatives.map(RoutingEvalSet::scopeOf) }.toSet()
                (ToolScope.T3 in d.scopes && ToolScope.T3 !in wanted) || (ToolScope.MCP in d.scopes && ToolScope.MCP !in wanted)
            }
            report.append(
                "| $group | ${ds.size} | ${if (needing.isEmpty()) "-" else "${needing.count { it.offered }}/${needing.size}"} | " +
                    "${ds.count { it.retrieves }} | ${ds.count { it.planner }} | $extra |\n",
            )
        }

        val needing = decided.filter { it.row.needsTool }
        val offeredOk = needing.count { it.offered }
        val trivial = decided.filter { it.row.isTrivial }
        // plannerInSpace, not planner: the live eval's space has memories, so T1 runs wherever it is useful, and a
        // chit-chat turn T1 sees is more than one model call (held-out 2, run 46893320013).
        // Tier-1 Core (BASE, MEMORY, CALENDAR, WEB) stays constant across all turns so provider KV caches stay warm;
        // Tier-2 heavy scopes (T3, MCP, DAEMON, BROWSER) stay excluded on trivial/chitchat turns.
        fun plain(d: Decided) = !d.plannerInSpace && !d.retrieves &&
            ToolScope.T3 !in d.scopes && ToolScope.MCP !in d.scopes &&
            ToolScope.DAEMON !in d.scopes && ToolScope.BROWSER !in d.scopes
        val trivialOk = trivial.count(::plain)
        val needMemory = decided.filter { it.row.retrieval == "mem" }
        val needHistory = decided.filter { it.row.retrieval == "hist" }
        val unneeded = decided.filter { it.row.retrieval == "-" && it.retrieves }
        val retrieving = decided.count { it.retrieves }
        val plannerShare = decided.count { it.planner }
        val multistep = decided.filter { it.row.category == "multistep" }

        report.append("\n| Measure | Result | Target |\n| --- | --- | --- |\n")
        report.append("| Turns whose required tool is offered | $offeredOk/${needing.size} (${pct(offeredOk, needing.size)}) | ≥ 90% (a tool not offered cannot be chosen; AT-ORCH-02) |\n")
        report.append("| Trivial turns with no planner, no retrieval and no extra scopes | $trivialOk/${trivial.size} | all (1 model call, AT-ORCH-01) |\n")
        report.append("| Memory retrieved where stored facts are needed | ${needMemory.count { it.memory }}/${needMemory.size} | reported |\n")
        report.append("| History retrieval asked where an earlier chat is needed | ${needHistory.count { it.history }}/${needHistory.size} | reported (history_search is always offered) |\n")
        report.append("| Turns that retrieve with nothing needed | ${unneeded.size}/${rows.size} (${pct(unneeded.size, rows.size)}) | ≤ 15% of turns (AT-ORCH-02) |\n")
        report.append("| Of the turns that retrieve, needed nothing | ${unneeded.size}/$retrieving (${pct(unneeded.size, retrieving)}) | reported |\n")
        report.append("| Turns that ask the planner | $plannerShare/${rows.size} (${pct(plannerShare, rows.size)}) | reported |\n")
        if (multistep.isNotEmpty()) {
            report.append("| Multi-step turns that ask the planner | ${multistep.count { it.planner }}/${multistep.size} | reported |\n")
        }

        fun list(title: String, ds: List<Decided>) {
            if (ds.isEmpty()) return
            report.append("\n$title:\n")
            ds.forEach { d -> report.append("- ${d.row.id} ${d.row.category}: \"${d.row.text}\" (scopes ${d.scopes.sorted()}, memory ${d.memory}, history ${d.history}, planner ${d.planner})\n") }
        }
        list("Required tool not offered", needing.filter { !it.offered })
        list("Trivial turns routed beyond one plain call", trivial.filterNot(::plain))
        list("Stored facts needed but memory not retrieved", needMemory.filter { !it.memory })
        list("Retrieved with nothing needed", unneeded)
        return Summary(report.toString(), offeredOk, needing.size, trivialOk, trivial.size, unneeded.size, rows.size)
    }
}
