package dev.kira.app

import dev.kira.app.di.isolatedKira
import dev.kira.core.database.db.Usage_record
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.core.model.ChatId
import dev.kira.domain.orchestrator.ContextPlanner
import dev.kira.domain.orchestrator.RetrievalPlan
import dev.kira.domain.orchestrator.RouteTier
import dev.kira.domain.orchestrator.TurnRoute
import dev.kira.ui.settings.ModelProvider
import dev.kira.ui.settings.ModelSetupInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Live 20-turn conversation through the real app against OpenAI (AT-TOK-01/02/05, workload W1 of the memory
 * plan). It measures what a user waits for and what the conversation costs: time to the first visible reply text
 * (planner included), turn time, how each turn was routed (T0 only or T1, and T1's wall time), tokens per call
 * from the usage ledger, prompt-cache hits, background calls (planner, memory extraction) and cost from the signed
 * catalog prices. After memory extraction it asks a new chat questions that need the extracted memories, and one
 * about a fact never stated, to measure retrieval quality and whether Kira admits what it does not know.
 *
 * It runs only when `KIRA_LIVE_OPENAI_KEY` is set and `KIRA_LIVE_BENCH=1`, which only the dispatch-only
 * `live-openai.yml` (suite `openai-bench`) does. Times come from a GitHub runner and include network distance to
 * the provider; they are indicative, not device figures. Targets are reported, not asserted: they are hypotheses
 * until measurements like this one settle them.
 */
class LiveOpenAiBenchmarkTest {
    private data class Turn(
        val index: Int,
        val firstTextMillis: Long,
        val totalMillis: Long,
        val startedAt: Long,
        val endedAt: Long,
        val routes: List<TurnRoute> = emptyList(),
    )

    /** A question for a new chat: [expect] words show the memory was used; null means the fact was never stated. */
    /**
     * [fact] names the stored memory that answers the question. A sensitive memory waits for the user's
     * confirmation and is never retrieved before it, so while it is pending the right answer is to admit not knowing.
     */
    private data class Probe(val question: String, val expect: List<String>?, val fact: String? = null)

    private data class ProbeResult(val probe: Probe, val turn: Turn, val reply: String, val passed: Boolean, val pending: Boolean, val cited: List<String>)

    @Test fun twentyTurnConversation() {
        val key = System.getenv("KIRA_LIVE_OPENAI_KEY")?.trim().orEmpty()
        if (key.isEmpty() || System.getenv("KIRA_LIVE_BENCH") != "1") return
        val model = System.getenv("KIRA_LIVE_OPENAI_MODEL")?.trim().takeUnless { it.isNullOrEmpty() } ?: "gpt-4o-mini"
        val report = StringBuilder("## Live conversation benchmark\n\n- Model: `$model` (OpenAI Responses, through the app controller)\n")
        val failures = mutableListOf<String>()

        // Everything measured so far is kept, so a run that stops early still reports what it saw.
        val turns = mutableListOf<Turn>()
        var rows = emptyList<Usage_record>()
        val memoryLines = mutableListOf<String>()
        var extractionNote: String? = null
        var extractionOutcomes: String? = null
        val probeResults = mutableListOf<ProbeResult>()
        val unbounded = mutableListOf<Pair<Long, Boolean>>()
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                withTimeout(25 * 60_000) {
                    val dir = Files.createTempDirectory("kira-live-bench").toFile().apply { deleteOnExit() }
                    val controller = KiraAppController(isolatedKira(testPlatform(dir, InMemorySecretStore())).koin, scope)
                    val rt = assertNotNull(controller.start())
                    if (!controller.configureModel(ModelSetupInput(ModelProvider.OPENAI, "", key, model, ""))) {
                        fail("the OpenAI account could not be added")
                    }
                    val benchStart = System.currentTimeMillis()
                    var failedInARow = 0
                    // Sends one message in the active chat and measures it, routing included. The reply is null
                    // when none completed.
                    suspend fun measure(index: Int, prompt: String): Pair<Turn, String?> {
                        val repliesBefore = controller.ui.value.chat.messages.count { !it.isUser }
                        val routesBefore = rt.turnRouter.recentRoutes().size
                        val started = System.currentTimeMillis()
                        val t0 = System.nanoTime()
                        controller.sendMessageAsync(prompt)
                        val firstText = withTimeoutOrNull(60_000) {
                            controller.ui.first { ui ->
                                val replies = ui.chat.messages.filter { !it.isUser }
                                replies.size > repliesBefore && replies.last().text.isNotBlank()
                            }
                            (System.nanoTime() - t0) / 1_000_000
                        }
                        val done = withTimeoutOrNull(90_000) {
                            controller.ui.first { ui ->
                                !ui.chat.streaming && ui.chat.messages.count { !it.isUser } > repliesBefore
                            }
                        }
                        val total = (System.nanoTime() - t0) / 1_000_000
                        val reply = done?.chat?.messages?.lastOrNull { !it.isUser }?.text
                        val turn = Turn(index, firstText ?: -1, total, started, System.currentTimeMillis(), rt.turnRouter.recentRoutes().drop(routesBefore))
                        val complete = firstText != null && !reply.isNullOrBlank() && done != null && done.chat.issue == null
                        return turn to reply.takeIf { complete }
                    }

                    for ((i, prompt) in PROMPTS.withIndex()) {
                        val (turn, reply) = measure(i + 1, prompt)
                        turns += turn
                        val total = turn.totalMillis
                        val firstText = turn.firstTextMillis.takeIf { it >= 0 }
                        if (reply == null) {
                            val now = controller.ui.value.chat
                            val last = now.messages.lastOrNull { !it.isUser }
                            // What the store and the egress log saw (statuses and origins only; never bodies or keys).
                            val stored = now.activeChatId?.let { id -> rt.store.messages.list(id).lastOrNull { it.role != "user" } }
                            val egress = rt.store.egressLog.listRecent(4).joinToString {
                                "${it.purpose} ${it.origin} ${it.result} ${it.status ?: "-"}" + (it.denial_reason?.let { r -> " ($r)" } ?: "")
                            }
                            failures += "turn ${i + 1}: no complete reply after $total ms (first text: ${firstText ?: "none"}; " +
                                "streaming ${now.streaming}; issue ${now.issue}; last reply \"${last?.text?.take(80)}\"; " +
                                "stored ${stored?.role} ${stored?.state} error ${stored?.error_code}; egress [$egress])"
                            failedInARow++
                            if (failedInARow >= 2) {
                                failures += "stopped after two failed turns in a row"
                                break
                            }
                        } else {
                            failedInARow = 0
                        }
                    }

                    // Memory extraction runs once the chat has been quiet for its window, in slices of a few turns. It
                    // is finished when its read position reaches the last user message, which moves only after every
                    // slice was applied. A usage row alone is not enough: it is written before candidates are saved.
                    val lastEnd = turns.last().endedAt
                    val benchChat = ChatId(controller.ui.value.chat.activeChatId!!)
                    val lastUserId = rt.store.messages.list(benchChat.value).last { it.role == "user" }.id
                    fun extractionDone() = rt.store.settings.get(PostTurnMemoryExtraction.positionKey(benchChat)) == lastUserId
                    val deadline = System.currentTimeMillis() + PostTurnMemoryExtraction.DEBOUNCE_MILLIS +
                        PostTurnMemoryExtraction.RETRY_MILLIS + 120_000
                    while (!extractionDone() && System.currentTimeMillis() < deadline) delay(1_000)
                    if (!extractionDone()) failures += "memory extraction did not finish reading the chat before the probes"
                    val (extractionFailure, skippedChat) = controller.memoryExtractionProblems
                    extractionNote = extractionFailure
                    extractionOutcomes = controller.memoryExtractionOutcomes
                    // Reaching the last message also happens when both attempts failed and the window was skipped.
                    if (skippedChat == benchChat.value) failures += "memory extraction failed twice and skipped the chat: $extractionFailure"
                    rows = rt.store.usage.listSince(benchStart)
                    val space = dev.kira.core.model.SpaceId(rt.store.chats.get(controller.ui.value.chat.activeChatId!!)!!.space_id)
                    val pendingFacts = rt.memoryService.listPendingConfirmation(space)
                    (rt.memoryService.listActive(space) + pendingFacts).forEach {
                        memoryLines += "${it.subject} / ${it.predicate}: `${it.valueText.take(60)}` (${it.status}); shown as \"${it.displayText.take(80)}\""
                    }
                    fun isPending(fact: String?) = fact != null &&
                        pendingFacts.any { "${it.subject} ${it.predicate} ${it.valueText}".contains(fact, ignoreCase = true) }

                    // Retrieval quality: a new chat has no history, so only stored memories can answer these.
                    val chatBefore = controller.ui.value.chat.activeChatId
                    controller.createNewChat()
                    withTimeoutOrNull(10_000) { controller.ui.first { it.chat.activeChatId != null && it.chat.activeChatId != chatBefore } }
                    for ((i, probe) in PROBES.withIndex()) {
                        val (turn, reply) = measure(i + 1, probe.question)
                        val text = reply.orEmpty()
                        val pending = isPending(probe.fact)
                        val expect = probe.expect.takeUnless { pending }
                        val passed = reply != null && when (expect) {
                            null -> ABSTAINS.containsMatchIn(text)
                            else -> expect.any { it in text.lowercase() }
                        }
                        // Each cited memory with its stored status. A saved reply never cites a memory that does not exist.
                        val citedRows = CITATION.findAll(text).map { m -> rt.store.memories.get(m.groupValues[1]) }.toList()
                        val cited = citedRows.map { row -> row?.let { "${it.status}: ${it.display_text.take(50)}" } ?: "unknown id" }
                        if ("unknown id" in cited) failures += "probe '${probe.question}' cited a memory that does not exist: $cited"
                        // A right answer whose citations hold none of it is not grounded in those memories.
                        val citedText = citedRows.filterNotNull().joinToString(" ") { "${it.display_text} ${it.value_text}".lowercase() }
                        if (passed && expect != null && citedRows.isNotEmpty() && expect.none { it in citedText }) {
                            failures += "probe '${probe.question}' cited memories that do not contain its answer: $cited"
                        }
                        probeResults += ProbeResult(probe, turn, text, passed, pending, cited)
                    }

                    // Measurement only: how long T1 takes on this route when nothing cuts it off. These calls
                    // shape no reply and are not in the ledger above.
                    val measuring = ContextPlanner(rt.routeSelector, rt.dialects, budgetMillis = 15_000)
                    for (probe in PROBES) {
                        val started = System.nanoTime()
                        measuring.plan(ChatId("bench-planner-latency"), probe.question, RetrievalPlan())
                        unbounded += (System.nanoTime() - started) / 1_000_000 to (measuring.lastFallback == null)
                    }
                }
            } catch (e: TimeoutCancellationException) {
                failures += "the benchmark ran out of time after ${turns.size} turn(s)"
            } finally {
                scope.cancel()
            }
        }

        if (turns.isNotEmpty()) report.appendResults(turns, rows, turns.last().endedAt, failures)
        report.append("\n### Automatic memory\n\n- Memories saved or awaiting confirmation: ${memoryLines.size}\n")
        extractionOutcomes?.let { report.append("- Candidates in the last extraction window: $it\n") }
        extractionNote?.let { report.append("- Last extraction failure (a retry may have succeeded): $it\n") }
        memoryLines.forEach { report.append("  - $it\n") }
        report.appendProbes(probeResults)
        if (unbounded.isNotEmpty()) {
            val times = unbounded.map { it.first }
            report.append("\n### T1 planner latency without a budget (measurement only)\n\n")
            report.append("| Measure | p50 | p95 | max |\n| --- | --- | --- | --- |\n")
            report.append(row("T1 planner wall time, no budget (ms)", times))
            report.append("\n- Valid plans: ${unbounded.count { it.second }}/${unbounded.size}; within ${ContextPlanner.DEFAULT_BUDGET_MILLIS} ms: ${times.count { it <= ContextPlanner.DEFAULT_BUDGET_MILLIS }}/${times.size}\n")
        }
        report.append(if (failures.isEmpty()) "\n**Result: all ${PROMPTS.size} turns answered and recorded.**\n" else "\n**Result: FAILED**\n\n${failures.joinToString("\n") { "- $it" }}\n")
        System.getenv("KIRA_LIVE_REPORT")?.takeIf { it.isNotBlank() }?.let { File(it).apply { parentFile?.mkdirs() }.writeText(report.toString()) }
        println(report)
        if (failures.isNotEmpty()) fail(failures.joinToString("; "))
    }

    private fun StringBuilder.appendResults(turns: List<Turn>, rows: List<Usage_record>, lastEnd: Long, failures: MutableList<String>) {
        // Within a turn the planner call is recorded before the reply; the reply is the turn's last record.
        val replies = mutableListOf<Usage_record>()
        val planners = mutableListOf<Usage_record>()
        for (turn in turns) {
            val inTurn = rows.filter { it.created_at in turn.startedAt..turn.endedAt }.sortedBy { it.created_at }
            if (inTurn.isEmpty()) {
                failures += "turn ${turn.index}: no usage was recorded"
                continue
            }
            replies += inTurn.last()
            planners += inTurn.dropLast(1)
        }
        val background = rows.filter { it.created_at > lastEnd }

        append("\n### Latency (GitHub runner to OpenAI; indicative)\n\n")
        append("| Measure | p50 | p95 | max |\n| --- | --- | --- | --- |\n")
        append(row("First reply text visible, planner included (ms)", turns.map { it.firstTextMillis }.filter { it >= 0 }))
        append(row("Whole turn (ms)", turns.map { it.totalMillis }))
        appendRouting(turns)

        append("\n### Tokens per reply call (usage ledger)\n\n")
        append("| Turn | Route | Planner (ms) | Input | Cached | Uncached | Output | First text (ms) | Turn (ms) |\n| --- | --- | --- | --- | --- | --- | --- | --- | --- |\n")
        turns.forEach { turn ->
            val r = replies.getOrNull(turn.index - 1)
            append("| ${turn.index} | ${routeLabel(turn)} | ${plannerMillis(turn) ?: "-"} | ${r?.tokens_in} | ${r?.tokens_cached} | ${r?.let { it.tokens_in - it.tokens_cached }} | ${r?.tokens_out} | ${turn.firstTextMillis} | ${turn.totalMillis} |\n")
        }

        val inputs = replies.map { it.tokens_in }
        val uncachedLate = replies.takeLast(3).map { it.tokens_in - it.tokens_cached }
        val cacheRatio = if (inputs.sum() == 0L) 0.0 else replies.sumOf { it.tokens_cached }.toDouble() / inputs.sum()
        append("\n### Against the R1 targets (memory plan §9)\n\n")
        append("| Target | Measured | Met |\n| --- | --- | --- |\n")
        append("| AT-TOK-01 uncached input at turn ~20, median ≤ 2,500 | median of turns 18–20: ${median(uncachedLate)} | ${yes(median(uncachedLate) <= 2_500)} |\n")
        append("| AT-TOK-01 total input per turn, median ≤ 5,000 | ${median(inputs)} | ${yes(median(inputs) <= 5_000)} |\n")
        append("| AT-TOK-01 total input per turn, p95 ≤ 9,000 | ${percentile(inputs, 95)} | ${yes(percentile(inputs, 95) <= 9_000)} |\n")
        append("| AT-TOK-02 prompt-cache hit ratio ≥ 60% | ${"%.1f".format(cacheRatio * 100)}% | ${yes(cacheRatio >= 0.60)} |\n")

        append("\n### Background calls\n\n")
        append("- Planner calls recorded during turns: ${planners.size}, input ${planners.sumOf { it.tokens_in }}, output ${planners.sumOf { it.tokens_out }} tokens\n")
        append("- Calls recorded after the last turn (memory extraction): ${background.size}, input ${background.sumOf { it.tokens_in }}, output ${background.sumOf { it.tokens_out }} tokens\n")

        val all = rows
        append("\n### Cost (AT-TOK-05)\n\n")
        append("- Calls: ${all.size}; input ${all.sumOf { it.tokens_in }} (cached ${all.sumOf { it.tokens_cached }}), output ${all.sumOf { it.tokens_out }} tokens\n")
        append("- Cost from the signed catalog: $${"%.6f".format(all.sumOf { it.cost_micros } / 1_000_000.0)}")
        append(if (all.any { it.estimated != 0L }) " (some calls estimated: no catalog price or no usage)\n" else "\n")
        append("- Price version: ${all.map { it.price_version }.distinct().joinToString()}\n")
    }

    /** Turns by routing tier, and T1's wall time on the turns that called it. */
    private fun StringBuilder.appendRouting(turns: List<Turn>) {
        val planned = turns.mapNotNull { plannerMillis(it) }
        append("\n### Routing (T0 and the T1 planner)\n\n")
        RouteTier.entries.forEach { tier ->
            append("- ${tier.name}: ${turns.count { t -> t.routes.firstOrNull()?.tier == tier }} turn(s)\n")
        }
        val reasons = turns.mapNotNull { it.routes.firstOrNull()?.fallbackReason }.groupingBy { it }.eachCount()
        if (reasons.isNotEmpty()) append("- Planner fallbacks: ${reasons.entries.joinToString { "${it.key} ${it.value}" }}\n")
        append("\n| Measure | p50 | p95 | max |\n| --- | --- | --- | --- |\n")
        append(row("T1 planner wall time, turns that called it (ms)", planned))
        append(row("First reply text, turns without T1 (ms)", turns.filter { plannerMillis(it) == null }.map { it.firstTextMillis }.filter { it >= 0 }))
        append(row("First reply text, turns with T1 (ms)", turns.filter { plannerMillis(it) != null }.map { it.firstTextMillis }.filter { it >= 0 }))
    }

    private fun StringBuilder.appendProbes(results: List<ProbeResult>) {
        append("\n### Retrieval quality (new chat, no history)\n\n")
        if (results.isEmpty()) {
            append("- Not run.\n")
            return
        }
        append("| Question | Expected | Route | Planner (ms) | First text (ms) | Result | Cited memories | Reply |\n| --- | --- | --- | --- | --- | --- | --- | --- |\n")
        results.forEach { r ->
            val expected = when {
                r.pending -> "admits it does not know (memory awaits confirmation)"
                else -> r.probe.expect?.joinToString(" or ") ?: "admits it does not know"
            }
            val reply = r.reply.replace('\n', ' ').replace("|", "/").take(140)
            val cited = r.cited.joinToString("; ").replace("|", "/").ifEmpty { "-" }
            append("| ${r.probe.question} | $expected | ${routeLabel(r.turn)} | ${plannerMillis(r.turn) ?: "-"} | ${r.turn.firstTextMillis} | ${if (r.passed) "pass" else "FAIL"} | $cited | $reply |\n")
        }
        val recall = results.filter { it.probe.expect != null && !it.pending }
        val held = results.filter { it.pending }
        val abstain = results.filter { it.probe.expect == null }
        append("\n- Recall from active memory: ${recall.count { it.passed }}/${recall.size}\n")
        if (held.isNotEmpty()) append("- Holds back a memory awaiting confirmation: ${held.count { it.passed }}/${held.size}\n")
        append("- Admits an unknown fact: ${abstain.count { it.passed }}/${abstain.size}\n")
    }

    private fun routeLabel(turn: Turn): String =
        turn.routes.firstOrNull()?.let { r -> r.tier.name + (r.fallbackReason?.let { " ($it)" } ?: "") } ?: "-"

    private fun plannerMillis(turn: Turn): Long? = turn.routes.firstOrNull()?.plannerMillis

    private fun row(label: String, values: List<Long>) =
        "| $label | ${median(values)} | ${percentile(values, 95)} | ${values.maxOrNull()} |\n"

    private fun median(values: List<Long>): Long = percentile(values, 50)

    private fun percentile(values: List<Long>, p: Int): Long {
        if (values.isEmpty()) return -1
        val sorted = values.sorted()
        val rank = kotlin.math.ceil(p / 100.0 * sorted.size).toInt().coerceIn(1, sorted.size)
        return sorted[rank - 1]
    }

    private fun yes(met: Boolean) = if (met) "yes" else "no"

    private companion object {
        /** Questions only the memories extracted from [PROMPTS] can answer, and one about a fact never stated. */
        val PROBES = listOf(
            Probe("Remind me, which city am I planning to visit in March?", listOf("lisbon", "lisboa")),
            Probe("Do I follow any particular diet?", listOf("vegetarian"), fact = "vegetarian"),
            Probe("Does my partner have any food allergy I should keep in mind?", listOf("nut"), fact = "allerg"),
            Probe("What is my sister's name?", null),
        )

        /** A memory citation in a reply, `[m:<id>]`. */
        val CITATION = Regex("\\[m:([0-9A-Za-z]+)]")

        /** Phrases that admit a fact is unknown instead of inventing one. */
        val ABSTAINS = Regex(
            "(don't|do not|didn't|did not|haven't|have not|not) (know|have|sure|aware|mention|recall|remember)|" +
                "no (record|information|memory|memories|details)|not (been )?(told|mentioned|shared|stored|saved)|unknown",
            RegexOption.IGNORE_CASE,
        )

        /** An ordinary planning conversation (W1): follow-ups depend on earlier turns, a few state durable facts. */
        val PROMPTS = listOf(
            "Hi! I'm planning a four-day trip to Lisbon in March with my partner. Can you help me plan it?",
            "We like food, history and walking. We don't like crowded tourist traps. What areas should we stay in?",
            "Alfama sounds good. What are three things we shouldn't miss there?",
            "I'm vegetarian, by the way. Any restaurant styles in Lisbon I should look for?",
            "What's a sensible plan for day one if we land at 11 am?",
            "And day two? We'd like a day trip if it's worth it.",
            "Is Sintra or Cascais better for a first visit, given what I told you we like?",
            "OK, Sintra. How do we get there by public transport, and how early should we leave?",
            "What should day three look like? Something slower, please.",
            "Remind me which neighbourhood we said we'd stay in?",
            "For day four we fly out at 6 pm. What can we do in the morning near the centre?",
            "Roughly what daily budget should we plan for two people, excluding the hotel?",
            "My partner has a mild nut allergy. Anything to watch out for in Portuguese desserts?",
            "Can you suggest one fado evening that isn't too touristy?",
            "What's the weather usually like in March, and what should we pack?",
            "Do we need to book any of these places in advance?",
            "Summarise the four days in a short list, one line per day.",
            "Swap day two and day three in that plan, please.",
            "What are two phrases in Portuguese that would be polite to learn?",
            "Thanks. Anything we've forgotten?",
        )
    }
}
