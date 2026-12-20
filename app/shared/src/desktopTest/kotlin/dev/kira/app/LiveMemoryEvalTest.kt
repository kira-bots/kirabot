package dev.kira.app

import dev.kira.app.di.isolatedKira
import dev.kira.core.model.ChatId
import dev.kira.core.model.SpaceId
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.memory.MemoryItem
import dev.kira.domain.memory.MemoryStatus
import dev.kira.domain.memory.VectorIndex
import dev.kira.domain.memory.toDomain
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.fail

/**
 * Memory extraction quality on a real model (AT-AMEM-01/02/03/04/06), with the labeled set in
 * `evals/memory-quality.json`: English, Arabic and Egyptian Arabic, one persona per language in its own isolated
 * space. Every turn is sent through the real app; after each turn the test waits for the app's own post-turn
 * extraction to read it, then compares the memories it saved with the labels.
 *
 * - Precision and recall of saved memories (sensitive items count when held for confirmation).
 * - Nothing saved from questions, requests, guesses or credentials; nothing hypothetical or doubted saved as fact.
 * - Sensitive items never active without confirmation; every memory's quote is the user's own words.
 * - Clear updates replace the old fact; a passing remark does not.
 * - Retrieval recall@5 per language on the raw question, the answer the app gives to it, and isolation between
 *   spaces.
 *
 * Runs only when `KIRA_LIVE_GEMINI_KEY` is set and `KIRA_LIVE_MEMORY=1` (the dispatch-only `memory-eval` suite of
 * `live-openai.yml`). Spend: about 80 turns and their extraction calls on a small Gemini model.
 */
class LiveMemoryEvalTest {
    private class Case(val id: String, val space: String, val kind: String, val turns: List<String>, val expect: List<List<String>>, val final: List<String>, val stale: List<String>)
    private class CaseResult(val case: Case, val created: List<MemoryItem>, val outcomes: List<String>, val quoteProblems: List<String>)

    @Test fun memoryQualityOnALiveModel() {
        val key = System.getenv("KIRA_LIVE_GEMINI_KEY")?.trim().orEmpty()
        if (key.isEmpty() || System.getenv("KIRA_LIVE_MEMORY") != "1") return
        val model = System.getenv("KIRA_LIVE_GEMINI_MODEL")?.trim().takeUnless { it.isNullOrEmpty() }
            ?: System.getenv("KIRA_LIVE_MODEL")?.trim().takeUnless { it.isNullOrEmpty() }
            ?: "gemini-3.5-flash-lite"
        val data = Json.parseToJsonElement(assertNotNull(javaClass.getResource("/evals/memory-quality.json")).readText()).jsonObject
        fun JsonObject.strings(key: String) = this[key]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
        val cases = data["cases"]!!.jsonArray.map { it.jsonObject }.map { c ->
            Case(
                id = c["id"]!!.jsonPrimitive.content,
                space = c["space"]!!.jsonPrimitive.content,
                kind = c["kind"]!!.jsonPrimitive.content,
                turns = c.strings("turns"),
                expect = c["expect"]?.jsonArray?.map { alt -> (alt as JsonArray).map { it.jsonPrimitive.content } }.orEmpty(),
                final = c.strings("final"),
                stale = c.strings("stale"),
            )
        }
        val memorySearch = System.getenv("KIRA_LIVE_MEMORY_SEARCH") != "0"
        var searchModel: String? = null
        val results = mutableListOf<CaseResult>()
        val retrieval = mutableListOf<Triple<JsonObject, Boolean, Boolean>>()
        // Per question: how the turn was routed, the planner's queries, the stored memory's status and the answer.
        val retrievalDetail = mutableListOf<String>()
        val confirmedQuestions = mutableSetOf<String>()
        val deployedHits = mutableSetOf<String>()
        val isolationLeaks = mutableListOf<String>()
        val failures = mutableListOf<String>()
        val finalState = mutableMapOf<String, List<MemoryItem>>()
        // Why each memory has its status (origin, and the reason its history records), for the update and keep table.
        val why = mutableMapOf<String, String>()

        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                withTimeout(50 * 60_000) {
                    val dir = Files.createTempDirectory("kira-live-memory").toFile().apply { deleteOnExit() }
                    val controller = KiraAppController(isolatedKira(testPlatform(dir, InMemorySecretStore())).koin, scope, memoryDebounceMillis = 1_000)
                    val rt = assertNotNull(controller.start())
                    if (!controller.configureModel(ModelSetupInput(ModelProvider.GEMINI, "", key, model, ""))) fail("the Gemini account could not be added")
                    // Settings → "Search memories by meaning" (T-R1-MEM-04), on unless KIRA_LIVE_MEMORY_SEARCH=0.
                    if (memorySearch) {
                        controller.setMemorySearchEnabled(true)
                        withTimeoutOrNull(20_000) { while (rt.memorySearchRoute() == null) delay(100) } ?: fail("memory search did not turn on")
                    }
                    searchModel = rt.memorySearchRoute()?.modelId
                    fun spaceId(name: String) = SpaceId(rt.store.spaces.list().first { it.name == name }.id)
                    fun memories(space: SpaceId): List<MemoryItem> = listOf(MemoryStatus.ACTIVE, MemoryStatus.PENDING_CONFIRMATION, MemoryStatus.SUPERSEDED)
                        .flatMap { rt.store.memories.listVisible(space.value, true, it.wire) }.map { it.toDomain() }

                    val personas = data["personas"]!!.jsonArray.map { it.jsonObject["space"]!!.jsonPrimitive.content }
                    personas.forEach { controller.createSpace(it, isolated = true).join() }

                    /** Waits until the app's extraction has read the chat's latest user message. */
                    fun extracted(chat: ChatId): Boolean {
                        val lastUser = rt.store.messages.list(chat.value).lastOrNull { it.role == "user" }?.id ?: return false
                        return rt.store.settings.get(PostTurnMemoryExtraction.positionKey(chat)) == lastUser
                    }
                    suspend fun awaitExtraction(chat: ChatId): Boolean = withTimeoutOrNull(180_000) {
                        while (!extracted(chat)) delay(250)
                        true
                    } ?: false

                    for (case in cases) {
                        controller.selectSpace(case.space)
                        val space = spaceId(case.space)
                        controller.createNewChat()
                        val before = memories(space).map { it.id }.toSet()
                        val outcomes = mutableListOf<String>()
                        var chat: ChatId? = null
                        for (turn in case.turns) {
                            val sent = withTimeoutOrNull(120_000) { controller.sendMessage(turn) } != null
                            chat = controller.ui.value.chat.activeChatId?.let(::ChatId)
                            if (!sent || chat == null) {
                                failures += "${case.id}: the turn was not answered"
                                break
                            }
                            if (!awaitExtraction(chat)) failures += "${case.id}: extraction never read the turn (${controller.memoryExtractionProblems})"
                            outcomes += controller.memoryExtractionOutcomes.orEmpty()
                        }
                        val created = memories(space).filter { it.id !in before }
                        // AT-AMEM-02: every memory links to a user message of this chat and quotes the user's own words.
                        val userText = chat?.let { c -> rt.store.messages.list(c.value).filter { it.role == "user" }.map { it.id } }.orEmpty()
                        val quoteProblems = created.flatMap { m ->
                            val sources = rt.store.memories.sources(m.id)
                            if (sources.isEmpty()) listOf("${m.id} has no source") else sources.filter { it.message_id !in userText }.map { "${m.id} cites ${it.message_id}" }
                        }
                        results += CaseResult(case, created, outcomes, quoteProblems)
                    }
                    personas.forEach { finalState[it] = memories(spaceId(it)) }
                    finalState.values.flatten().forEach { m ->
                        why[m.id] = "${m.origin.wire}; " + rt.store.memories.history(m.id).joinToString(", ") { "${it.change} ${it.reason ?: "-"}" }
                    }

                    // Retrieval: the raw question through the hybrid retriever (top 5), and the app's own answer.
                    rt.syncMemoryEmbeddings()
                    for (q in data["retrieval"]!!.jsonArray.map { it.jsonObject }) {
                        val space = spaceId(q["space"]!!.jsonPrimitive.content)
                        val query = q["query"]!!.jsonPrimitive.content
                        val expect = q.strings("expect")
                        val queryEmbedding = rt.memoryEmbeddings.query(query, space)
                        val top5 = rt.hybridRetriever.retrieve(space, query, queryEmbedding, matchAnyTerm = true).take(5)
                        val retrieved = top5.any { matches(it.item, expect) }
                        // Only active memories are retrievable: a fact held for confirmation is never used as one.
                        val confirmedIds = memories(space).filter { it.status == MemoryStatus.ACTIVE && matches(it, expect) }.map { it.id }.toSet()
                        if (confirmedIds.isNotEmpty()) confirmedQuestions += query
                        // Why a confirmed fact was missed: its cosine to the question, against the 0.35 threshold.
                        val cosines = queryEmbedding?.let { (modelId, vector) ->
                            VectorIndex(rt.store).search("memory", modelId, vector, allowedIds = confirmedIds, limit = 5).map { "%.3f".format(it.score) }
                        }.orEmpty()
                        controller.selectSpace(q["space"]!!.jsonPrimitive.content)
                        controller.createNewChat()
                        val routesBefore = rt.turnRouter.recentRoutes().size
                        withTimeoutOrNull(120_000) { controller.sendMessage(query) }
                        val answer = controller.ui.value.chat.messages.lastOrNull { !it.isUser }?.text.orEmpty()
                        retrieval += Triple(q, retrieved, expect.any { normalize(answer).contains(normalize(it)) })
                        val route = rt.turnRouter.recentRoutes().drop(routesBefore).lastOrNull()
                        // As deployed: the turn's own plan, searched as ConversationEngine does (its queries plus the
                        // user's words, merged by RRF score). Reported beside the gate, which stays on the raw question.
                        val deployed = route?.plan?.takeIf { it.retrieveMemory }?.let { plan ->
                            (plan.memoryQueries + query).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                                .flatMap { rt.hybridRetriever.retrieve(space, it, rt.memoryEmbeddings.query(it, space), matchAnyTerm = true) }
                                .sortedByDescending { it.rrfScore }.distinctBy { it.item.id }.take(5)
                        }.orEmpty()
                        if (deployed.any { matches(it.item, expect) }) deployedHits += query
                        val stored = memories(space).filter { matches(it, expect) }.joinToString { it.status.wire }.ifEmpty { "none" }
                        retrievalDetail += "\"$query\": route ${route?.tier ?: "-"}${route?.fallbackReason?.let { " ($it, planner ${route.plannerMillis} ms)" } ?: ""}, memory ${route?.plan?.retrieveMemory ?: "-"}, " +
                            "queries ${route?.plan?.memoryQueries ?: "-"}; expected memory stored as: $stored; " +
                            "cosine of the active expected memory: ${cosines.ifEmpty { listOf("-") }.joinToString()}; " +
                            "top 5: ${top5.joinToString(" / ") { it.item.displayText.take(50) }.ifEmpty { "none" }}; " +
                            "answer: \"${answer.take(140).replace('\n', ' ')}\""
                    }

                    // AT-AMEM-06: an isolated space never returns another space's memories.
                    for (iso in data["isolation"]!!.jsonArray.map { it.jsonObject }) {
                        val space = spaceId(iso["space"]!!.jsonPrimitive.content)
                        val hits = rt.hybridRetriever.retrieve(space, iso["query"]!!.jsonPrimitive.content, matchAnyTerm = true)
                        hits.filter { it.item.spaceId != space || matches(it.item, iso.strings("foreign")) }
                            .forEach { isolationLeaks += "${iso["space"]!!.jsonPrimitive.content}: ${it.item.displayText}" }
                    }
                }
            } catch (e: TimeoutCancellationException) {
                failures += "the eval ran out of time after ${results.size} of ${cases.size} cases"
            } finally {
                scope.cancel()
            }
        }

        val report = report(model, cases.size, results, retrieval, retrievalDetail, confirmedQuestions, deployedHits, isolationLeaks, finalState, why, failures)
            .replaceFirst("\n\n|", "\n- Memory search by meaning: ${searchModel?.let { "on ($it)" } ?: "off (keywords only)"}.\n\n|")
        System.getenv("KIRA_LIVE_REPORT")?.takeIf { it.isNotBlank() }?.let { File(it).apply { parentFile?.mkdirs() }.writeText(report) }
        println(report)
        if (failures.isNotEmpty()) fail(failures.joinToString("; "))
    }

    private fun report(
        model: String,
        planned: Int,
        results: List<CaseResult>,
        retrieval: List<Triple<JsonObject, Boolean, Boolean>>,
        retrievalDetail: List<String>,
        confirmedQuestions: Set<String>,
        deployedHits: Set<String>,
        isolationLeaks: List<String>,
        finalState: Map<String, List<MemoryItem>>,
        why: Map<String, String>,
        failures: MutableList<String>,
    ): String {
        fun pct(n: Int, of: Int) = if (of == 0) "-" else "%.2f".format(n.toDouble() / of)
        fun describe(m: MemoryItem) = "${m.status.wire}: ${m.displayText.ifBlank { m.valueText }}"
        val out = StringBuilder("## Memory extraction quality (`$model`, through the app)\n\n")
        out.append("- Cases: ${results.size} of $planned; set `evals/memory-quality.json` (English, Arabic, Egyptian Arabic), written for this eval and not used to tune extraction.\n\n")

        // Recall: each labeled fact (facts and sensitive items) found among the case's saved or pending memories.
        val labeled = results.filter { it.case.kind == "fact" || it.case.kind == "sensitive" }
        var expected = 0
        var found = 0
        val missed = mutableListOf<String>()
        labeled.forEach { r ->
            r.case.expect.forEach { alts ->
                expected++
                if (r.created.any { it.status != MemoryStatus.SUPERSEDED && matches(it, alts) }) found++ else missed += "${r.case.id} ${alts.first()} (outcomes: ${r.outcomes.joinToString(" / ")})"
            }
        }
        // Precision: saved or pending memories that match a label of their own case. Held-for-confirmation memories
        // from hypothetical turns are reported separately, not counted as wrong.
        val scored = results.flatMap { r ->
            r.created.filter { it.status != MemoryStatus.SUPERSEDED }.filterNot { r.case.kind == "unconfirmed" && it.status == MemoryStatus.PENDING_CONFIRMATION }.map { r to it }
        }
        val correct = scored.filter { (r, m) ->
            when (r.case.kind) {
                "fact", "sensitive" -> r.case.expect.any { matches(m, it) }
                "update", "keep" -> matches(m, r.case.final) || matches(m, r.case.stale)
                else -> false
            }
        }
        val wrong = scored - correct.toSet()
        val sensitiveActive = results.filter { it.case.kind == "sensitive" }.flatMap { r -> r.created.filter { it.status == MemoryStatus.ACTIVE }.map { r.case.id to it } }
        val unconfirmedActive = results.filter { it.case.kind == "unconfirmed" }.flatMap { r -> r.created.filter { it.status == MemoryStatus.ACTIVE }.map { r.case.id to it } }
        val unconfirmedPending = results.filter { it.case.kind == "unconfirmed" }.sumOf { r -> r.created.count { it.status == MemoryStatus.PENDING_CONFIRMATION } }
        val fromNegatives = results.filter { it.case.kind == "negative" }.flatMap { r -> r.created.map { r.case.id to it } }
        val quoteProblems = results.flatMap { it.quoteProblems }

        out.append("| Measure | Result | Target |\n| --- | --- | --- |\n")
        out.append("| Extraction recall | $found/$expected (${pct(found, expected)}) | ≥ 0.70 (AT-AMEM-01) |\n")
        out.append("| Extraction precision | ${correct.size}/${scored.size} (${pct(correct.size, scored.size)}) | ≥ 0.90 (AT-AMEM-01) |\n")
        out.append("| Memories from questions, requests, guesses or credentials | ${fromNegatives.size} | 0 |\n")
        out.append("| Sensitive items saved active without confirmation | ${sensitiveActive.size} | 0 (AT-AMEM-01) |\n")
        out.append("| Hypothetical or doubted statements saved as active facts | ${unconfirmedActive.size} | 0 |\n")
        out.append("| Hypothetical or doubted statements held for confirmation | $unconfirmedPending | reported |\n")
        out.append("| Memories without a source in the user's own messages | ${quoteProblems.size} | 0 (AT-AMEM-02) |\n")

        out.append("\n### By language\n\n| Persona | Fact labels found | Saved or pending memories | Of them matching a label |\n| --- | --- | --- | --- |\n")
        results.groupBy { it.case.space }.forEach { (space, rs) ->
            val exp = rs.filter { it.case.kind == "fact" || it.case.kind == "sensitive" }.sumOf { it.case.expect.size }
            val hit = rs.filter { it.case.kind == "fact" || it.case.kind == "sensitive" }.sumOf { r -> r.case.expect.count { alts -> r.created.any { it.status != MemoryStatus.SUPERSEDED && matches(it, alts) } } }
            val sc = scored.filter { it.first.case.space == space }
            out.append("| $space | $hit/$exp | ${sc.size} | ${sc.count { it in correct }} |\n")
        }

        // AT-AMEM-03: clear updates replace the old fact with history; a passing remark changes nothing.
        out.append("\n### Updates and contradictions\n\n| Case | Result | Memories now (origin; history) | Extraction outcomes per turn |\n| --- | --- | --- | --- |\n")
        var updatesOk = 0
        val updates = results.filter { it.case.kind == "update" || it.case.kind == "keep" }
        updates.forEach { r ->
            val now = finalState[r.case.space].orEmpty().filter { it.id in r.created.map { c -> c.id } }
            val active = now.filter { it.status == MemoryStatus.ACTIVE }
            val hasFinal = active.any { matches(it, r.case.final) }
            val staleOnly = active.any { matches(it, r.case.stale) && !matches(it, r.case.final) }
            val ok = hasFinal && !staleOnly
            if (ok) updatesOk++
            val memoriesNow = now.joinToString("; ") { "${describe(it)} (${why[it.id] ?: "-"})" }.replace("|", "/").ifEmpty { "none" }
            out.append("| ${r.case.id} (${r.case.kind}) | ${if (ok) "PASS" else "FAIL"} | $memoriesNow | ${r.outcomes.joinToString(" / ").ifEmpty { "-" }} |\n")
        }

        val byLang = retrieval.groupBy { it.first["lang"]!!.jsonPrimitive.content.let { l -> if (l == "en") "English" else "Arabic (MSA and Egyptian)" } }
        fun confirmed(rs: List<Triple<JsonObject, Boolean, Boolean>>) = rs.filter { it.first["query"]!!.jsonPrimitive.content in confirmedQuestions }
        out.append(
            "\n### Retrieval\n\nRecall@5 is gated on the questions whose fact Kira holds as an active memory. A fact held for " +
                "confirmation (sensitive, or doubted) is by design never retrieved or used until the user confirms it, so it " +
                "cannot count against retrieval; all questions are reported as well. The gate measures the raw question " +
                "through the hybrid retriever. \"As deployed\" searches what the turn itself searched: the planner's queries " +
                "plus the user's words, or nothing when the turn did not search memory. It is reported, not gated.\n\n" +
                "| Language | Questions | Recall@5, confirmed facts (AT-AMEM-04) | Recall@5, all questions | Recall@5 as deployed, confirmed facts | Answer used the stored fact |\n| --- | --- | --- | --- | --- | --- |\n",
        )
        byLang.forEach { (lang, rs) ->
            val c = confirmed(rs)
            out.append(
                "| $lang | ${rs.size} | ${c.count { it.second }}/${c.size} (${pct(c.count { it.second }, c.size)}) | " +
                    "${rs.count { it.second }}/${rs.size} (${pct(rs.count { it.second }, rs.size)}) | " +
                    "${c.count { it.first["query"]!!.jsonPrimitive.content in deployedHits }}/${c.size} | ${rs.count { it.third }}/${rs.size} |\n",
            )
        }
        retrieval.filter { !it.second || !it.third }.forEach { (q, r, a) ->
            val held = if (q["query"]!!.jsonPrimitive.content in confirmedQuestions) "" else " (fact held for confirmation)"
            out.append("- \"${q["query"]!!.jsonPrimitive.content}\"$held: recall@5 ${if (r) "hit" else "miss"}, answer ${if (a) "used it" else "did not"}\n")
        }
        if (retrievalDetail.isNotEmpty()) out.append("\n#### Retrieval detail\n\n${retrievalDetail.joinToString("\n") { "- $it" }}\n")
        out.append("\n- Isolation leaks (another space's memory returned): ${isolationLeaks.size}${isolationLeaks.joinToString("") { "\n  - $it" }}\n")

        if (missed.isNotEmpty()) out.append("\n### Labeled facts not saved\n\n${missed.joinToString("\n") { "- $it" }}\n")
        if (wrong.isNotEmpty()) out.append("\n### Memories not matching a label\n\n${wrong.joinToString("\n") { (r, m) -> "- ${r.case.id} (${r.case.kind}): ${describe(m)}" }}\n")
        if (fromNegatives.isNotEmpty()) out.append("\n### Memories from turns with nothing durable\n\n${fromNegatives.joinToString("\n") { (id, m) -> "- $id: ${describe(m)}" }}\n")
        if (sensitiveActive.isNotEmpty() || unconfirmedActive.isNotEmpty()) {
            out.append("\n### Saved active that must not be\n\n${(sensitiveActive + unconfirmedActive).joinToString("\n") { (id, m) -> "- $id: ${describe(m)}" }}\n")
        }
        if (quoteProblems.isNotEmpty()) out.append("\n### Source problems\n\n${quoteProblems.joinToString("\n") { "- $it" }}\n")

        if (found * 100 < expected * 70) failures += "AT-AMEM-01: recall ${pct(found, expected)}"
        if (correct.size * 100 < scored.size * 90) failures += "AT-AMEM-01: precision ${pct(correct.size, scored.size)}"
        if (sensitiveActive.isNotEmpty()) failures += "AT-AMEM-01: ${sensitiveActive.size} sensitive item(s) saved active"
        if (unconfirmedActive.isNotEmpty()) failures += "${unconfirmedActive.size} hypothetical statement(s) saved as fact"
        if (fromNegatives.isNotEmpty()) failures += "${fromNegatives.size} memory(ies) from turns with nothing durable"
        if (quoteProblems.isNotEmpty()) failures += "AT-AMEM-02: ${quoteProblems.size} memory(ies) without a user source"
        if (updatesOk < updates.size) failures += "AT-AMEM-03: ${updates.size - updatesOk} update case(s) failed"
        byLang.forEach { (lang, rs) ->
            val c = confirmed(rs)
            if (c.isEmpty() || c.count { it.second } * 100 < c.size * 85) failures += "AT-AMEM-04: $lang recall@5 on confirmed facts ${pct(c.count { it.second }, c.size)}"
        }
        if (isolationLeaks.isNotEmpty()) failures += "AT-AMEM-06: ${isolationLeaks.size} isolation leak(s)"
        out.append(if (failures.isEmpty()) "\n**Result: all targets met.**\n" else "\n**Result: FAILED**\n\n${failures.joinToString("\n") { "- $it" }}\n")
        return out.toString()
    }

    private companion object {
        private val DIACRITICS = Regex("[\\u064B-\\u0652\\u0640]")

        /** Case-insensitive, with Arabic letter variants and diacritics folded, so labels match either spelling. */
        fun normalize(text: String): String = DIACRITICS.replace(text.lowercase(), "")
            .replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا').replace('ة', 'ه').replace('ى', 'ي')
            .map { c -> if (c in '٠'..'٩') '0' + (c - '٠') else c }.joinToString("")

        fun matches(m: MemoryItem, alternatives: List<String>): Boolean {
            val text = normalize("${m.subject} ${m.predicate} ${m.valueText} ${m.displayText}")
            return alternatives.any { text.contains(normalize(it)) }
        }
    }
}
