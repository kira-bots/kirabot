package dev.kira.app

import dev.kira.app.di.isolatedKira
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.memory.MemoryType
import dev.kira.domain.notifications.CalendarEventDto
import dev.kira.domain.notifications.CalendarPort
import dev.kira.domain.orchestrator.PlannerFallbackReason
import dev.kira.domain.orchestrator.RouteTier
import dev.kira.ui.settings.ModelProvider
import dev.kira.ui.settings.ModelSetupInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.fail

/**
 * The model half of the routing eval (AT-ORCH-01/02): every turn of `evals/routing.tsv` that needs no paired T3
 * machine or MCP server, sent through the real app to a real model, each in a new chat. For each turn it records
 * the tools the model called (from the run journal), the model calls the turn made (from the usage ledger, planner
 * included) and the retrieval the router chose. The eval's memories and a Groceries note are stored first, and the
 * calendar returns three events. Memory extraction is held back so the turns stay independent.
 *
 * - AT-ORCH-01: chit-chat turns use 0 tools and 1 model call.
 * - AT-ORCH-02: tool selection correct on ≥ 90% of turns, a tool outside the labels on ≤ 10% of turns, and
 *   retrieval with nothing needed on ≤ 15% of turns.
 *
 * The provider is `KIRA_LIVE_ROUTING_PROVIDER` (`gemini`, the default, or `opencode`), so the same labeled turns
 * check that routing decides the same way whichever provider the user set up.
 *
 * Runs only when `KIRA_LIVE_GEMINI_KEY` (or `KIRA_LIVE_OPENCODE_KEY` for `opencode`) is set and
 * `KIRA_LIVE_ROUTING=1`, which only the dispatch-only `live-openai.yml` suite `routing` does. Spend: about 250
 * short turns on a small model.
 */
class LiveRoutingEvalTest {
    private data class Result(
        val row: RoutingEvalSet.Row,
        val tools: List<String>,
        val modelCalls: Int,
        val retrievedMemory: Boolean,
        val tier: RouteTier?,
        val fallbackReason: PlannerFallbackReason?,
        val reply: String?,
        val costMicros: Long,
        val tokensIn: Long,
    ) {
        val answered get() = !reply.isNullOrBlank()
        val selectionCorrect get() = answered && row.selectionCorrect(tools)
        val calledOutsideLabels get() = tools.any { !row.allows(it) }
    }

    @Test fun routingEvalOnALiveModel() {
        if (System.getenv("KIRA_LIVE_ROUTING") != "1") return
        val provider = when (System.getenv("KIRA_LIVE_ROUTING_PROVIDER")?.trim()?.lowercase()) {
            null, "", "gemini" -> ModelProvider.GEMINI
            "opencode", "opencode_go" -> ModelProvider.OPENCODE_GO
            else -> fail("KIRA_LIVE_ROUTING_PROVIDER must be gemini or opencode")
        }
        val key = when (provider) {
            ModelProvider.OPENCODE_GO -> System.getenv("KIRA_LIVE_OPENCODE_KEY")
            else -> System.getenv("KIRA_LIVE_GEMINI_KEY")
        }?.trim().orEmpty().ifEmpty { System.getenv("KIRA_LIVE_KEY")?.trim().orEmpty() }
        if (key.isEmpty()) return
        val defaultModel = if (provider == ModelProvider.OPENCODE_GO) DEFAULT_OPENCODE_CHAT_MODEL else "gemini-3.5-flash-lite"
        val model = System.getenv("KIRA_LIVE_MODEL")?.trim().takeUnless { it.isNullOrEmpty() }
            ?: System.getenv("KIRA_LIVE_GEMINI_MODEL")?.trim().takeUnless { it.isNullOrEmpty() }
            ?: defaultModel
        val (setName, set) = RoutingEvalSet.selected()
        val rows = set.filter { it.category !in RoutingEvalSet.NEEDS_SERVERS }
        val results = mutableListOf<Result>()
        val failures = mutableListOf<String>()

        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                withTimeout(55 * 60_000) {
                    val dir = Files.createTempDirectory("kira-live-routing").toFile().apply { deleteOnExit() }
                    val platform = testPlatform(dir, InMemorySecretStore(), calendar = EvalCalendar)
                    // Extraction would read every chat and add calls and memories between turns.
                    val controller = KiraAppController(isolatedKira(platform).koin, scope, memoryDebounceMillis = 24 * 3_600_000L)
                    val rt = assertNotNull(controller.start())
                    if (!controller.configureModel(ModelSetupInput(provider, "", key, model, ""))) fail("the ${provider.label} account could not be added")
                    val space = SpaceId(rt.store.spaces.list().first().id)
                    RoutingEvalSet.MEMORIES.forEach { (subject, predicate, value) ->
                        val type = if (subject == "user") MemoryType.FACT else MemoryType.PERSON
                        val saved = rt.memoryService.saveExplicit(space, type, subject, predicate, value, displayText = value)
                        if (saved is Outcome.Failure) fail("seeding memory '$subject $predicate' failed: ${saved.error}")
                    }
                    rt.store.notes.createNote(space.value, "Groceries", "Weekly shopping")

                    var failedInARow = 0
                    for (row in rows) {
                        controller.createNewChat()
                        val started = System.currentTimeMillis()
                        val done = withTimeoutOrNull(120_000) { controller.sendMessage(row.text) } != null
                        val chat = controller.ui.value.chat
                        val chatId = chat.activeChatId
                        val tools = chatId?.let { id -> rt.store.runs.forChat(id).flatMap { rt.store.runs.toolCalls(it.id) }.map { it.tool } }.orEmpty()
                        // Usage is written by the outbox worker after the reply (UsageService.enqueueRecord), stamped
                        // with the call's time. Reading at once missed a not-yet-written row for good: run 46813959970
                        // counted 4 answered chit-chat turns as 0 model calls. Run the due jobs here (claiming makes this
                        // safe beside the background worker) and let any job it already holds finish. Jobs due later,
                        // such as the trash purge, are not waited for.
                        rt.outboxWorker.drain()
                        withTimeoutOrNull(5_000) { while (rt.store.outbox.count("running") > 0) delay(50) }
                        val usage = rt.store.usage.listSince(started).filter { it.created_at <= System.currentTimeMillis() }
                        // By chat: the router keeps only its latest 200 routes, so counting from the end drifts.
                        val route = rt.turnRouter.recentRoutes().lastOrNull { it.chatId.value == chatId }
                        val reply = chat.messages.lastOrNull { !it.isUser }?.text?.takeIf { done && chat.issue == null }
                        val result = Result(
                            row = row,
                            tools = tools,
                            modelCalls = usage.size,
                            retrievedMemory = route?.plan?.retrieveMemory == true,
                            tier = route?.tier,
                            fallbackReason = route?.fallbackReason,
                            reply = reply,
                            costMicros = usage.sumOf { it.cost_micros },
                            tokensIn = usage.sumOf { it.tokens_in },
                        )
                        results += result
                        if (!result.answered) {
                            failures += "${row.id}: no reply (done $done, issue ${chat.issue}, tools $tools)"
                            if (++failedInARow >= 3) {
                                failures += "stopped after three turns in a row without a reply"
                                break
                            }
                        } else {
                            failedInARow = 0
                        }
                    }
                }
            } catch (e: TimeoutCancellationException) {
                failures += "the eval ran out of time after ${results.size} of ${rows.size} turns"
            } finally {
                scope.cancel()
            }
        }

        val report = report(provider, model, setName, rows.size, results, failures)
        System.getenv("KIRA_LIVE_REPORT")?.takeIf { it.isNotBlank() }?.let { File(it).apply { parentFile?.mkdirs() }.writeText(report) }
        println(report)
        if (failures.isNotEmpty()) fail(failures.joinToString("; "))
    }

    private fun report(provider: ModelProvider, model: String, setName: String, planned: Int, results: List<Result>, failures: MutableList<String>): String {
        fun pct(n: Int, of: Int) = if (of == 0) "-" else "%.1f%%".format(100.0 * n / of)
        val out = StringBuilder("## Routing eval, model half (${provider.label} `$model`, $setName set, through the app)\n\n")
        out.append("- Turns: ${results.size} of $planned planned (the $setName set minus the T3 and MCP turns, which need a paired machine or a server).\n")
        out.append("- Model calls in all: ${results.sumOf { it.modelCalls }}; input tokens ${results.sumOf { it.tokensIn }}; cost ${"$%.4f".format(results.sumOf { it.costMicros } / 1e6)} (catalog prices).\n\n")
        out.append("| Category | Turns | Selection correct | Tool outside labels | Mean model calls | Retrieved memory |\n| --- | --- | --- | --- | --- | --- |\n")
        results.groupBy { it.row.category }.forEach { (category, rs) ->
            out.append(
                "| $category | ${rs.size} | ${rs.count { it.selectionCorrect }} | ${rs.count { it.calledOutsideLabels }} | " +
                    "${"%.2f".format(rs.map { it.modelCalls }.average())} | ${rs.count { it.retrievedMemory }} |\n",
            )
        }

        if (results.any { RoutingEvalSet.isHeldOut(it.row) }) {
            out.append("\n| Slice | Turns | Selection correct | Tool outside labels | Mean model calls | Asked the planner |\n| --- | --- | --- | --- | --- | --- |\n")
            results.groupBy { RoutingEvalSet.sliceOf(it.row) }.forEach { (slice, rs) ->
                out.append(
                    "| $slice | ${rs.size} | ${rs.count { it.selectionCorrect }} (${pct(rs.count { it.selectionCorrect }, rs.size)}) | " +
                        "${rs.count { it.calledOutsideLabels }} | ${"%.2f".format(rs.map { it.modelCalls }.average())} | " +
                        "${rs.count { it.tier == RouteTier.PLANNED || it.tier == RouteTier.PLANNER_FALLBACK }} |\n",
                )
            }
        }

        val trivial = results.filter { it.row.isTrivial }
        val trivialOk = trivial.count { it.answered && it.tools.isEmpty() && it.modelCalls == 1 }
        val correct = results.count { it.selectionCorrect }
        val outside = results.count { it.calledOutsideLabels }
        val unneeded = results.count { it.row.retrieval == "-" && it.retrievedMemory }
        val needMemory = results.filter { it.row.retrieval == "mem" }
        out.append("\n| Measure | Result | Target |\n| --- | --- | --- |\n")
        out.append("| Chit-chat turns with 0 tools and 1 model call | $trivialOk/${trivial.size} | all (AT-ORCH-01) |\n")
        out.append("| Tool selection correct | $correct/${results.size} (${pct(correct, results.size)}) | ≥ 90% (AT-ORCH-02) |\n")
        out.append("| Turns calling a tool outside the labels | $outside/${results.size} (${pct(outside, results.size)}) | ≤ 10% (AT-ORCH-02) |\n")
        out.append("| Turns retrieving memory with nothing needed | $unneeded/${results.size} (${pct(unneeded, results.size)}) | ≤ 15% (AT-ORCH-02) |\n")
        out.append("| Memory retrieved where stored facts are needed | ${needMemory.count { it.retrievedMemory }}/${needMemory.size} | reported |\n")
        out.append("| Turns that asked the planner | ${results.count { it.tier == RouteTier.PLANNED || it.tier == RouteTier.PLANNER_FALLBACK }}/${results.size} | reported |\n")
        val fallbacks = results.filter { it.tier == RouteTier.PLANNER_FALLBACK }
        out.append("| Planner turns that fell back to T0's plan | ${fallbacks.size} (${fallbacks.groupingBy { it.fallbackReason }.eachCount().entries.joinToString { "${it.key}: ${it.value}" }.ifEmpty { "none" }}) | reported |\n")

        val wrong = results.filter { it.answered && !it.selectionCorrect }
        if (wrong.isNotEmpty()) {
            out.append("\nSelection not as labeled:\n")
            wrong.forEach { r -> out.append("- ${r.row.id} ${r.row.category}: \"${r.row.text}\" called ${r.tools.ifEmpty { listOf("nothing") }}\n") }
        }
        val heavyTrivial = trivial.filter { !(it.answered && it.tools.isEmpty() && it.modelCalls == 1) }
        if (heavyTrivial.isNotEmpty()) {
            out.append("\nChit-chat turns beyond one plain call:\n")
            heavyTrivial.forEach { r -> out.append("- ${r.row.id}: \"${r.row.text}\" tools ${r.tools}, ${r.modelCalls} model calls, route ${r.tier}\n") }
        }

        if (trivialOk < trivial.size) failures += "AT-ORCH-01: $trivialOk/${trivial.size} chit-chat turns used 0 tools and 1 model call"
        if (correct * 100 < results.size * 90) failures += "AT-ORCH-02: tool selection correct on ${pct(correct, results.size)} of turns"
        if (outside * 100 > results.size * 10) failures += "AT-ORCH-02: ${pct(outside, results.size)} of turns called a tool outside the labels"
        if (unneeded * 100 > results.size * 15) failures += "AT-ORCH-02: ${pct(unneeded, results.size)} of turns retrieved memory with nothing needed"
        out.append(if (failures.isEmpty()) "\n**Result: all targets met.**\n" else "\n**Result: FAILED**\n\n${failures.joinToString("\n") { "- $it" }}\n")
        return out.toString()
    }

    /** Three events around now, so calendar turns have something to read. */
    private object EvalCalendar : CalendarPort {
        override val isSupported = true
        override suspend fun readEvents(fromEpochMillis: Long, toEpochMillis: Long): Outcome<List<CalendarEventDto>> {
            val hour = 3_600_000L
            val now = System.currentTimeMillis()
            val events = listOf(
                CalendarEventDto("e1", "1:1 with Omar", now + 3 * hour, now + 4 * hour, calendarName = "Work"),
                CalendarEventDto("e2", "Design review", now + 26 * hour, now + 27 * hour, location = "Room 4", calendarName = "Work"),
                CalendarEventDto("e3", "Dentist cleaning with Dr. Haddad", now + 74 * hour, now + 75 * hour, calendarName = "Personal"),
            )
            return Outcome.Success(events.filter { it.endEpochMillis >= fromEpochMillis && it.startEpochMillis <= toEpochMillis })
        }
    }
}
