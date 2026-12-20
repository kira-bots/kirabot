package dev.kira.app

import dev.kira.app.di.isolatedKira
import dev.kira.core.database.StoreSession
import dev.kira.core.model.ChatId
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.memory.MemoryItem
import dev.kira.domain.memory.MemoryStatus
import dev.kira.domain.memory.MemoryType
import dev.kira.ui.settings.ModelProvider
import dev.kira.ui.settings.ModelSetupInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Multilingual memory retrieval (Arabic memory option 2, AT-AMEM-04): one fact per concept and persona language
 * (English, MSA, Egyptian), each asked in eight variants (English, MSA, Egyptian, Gulf, Levantine, Maghrebi,
 * Franco-Arabic, code-switched), plus off-topic controls that should retrieve nothing.
 *
 * Sets (testing/evals/memory_retrieval_*.py): `dev` may be tuned against; `heldout` is frozen and is run once on the
 * final code of a change, never tuned on; `final` (memory_retrieval_final.py) replaced the held-out set as the
 * independent check once that set had been run twice, and runs once, live only. A hit is scored by provenance: a retrieved memory counts when it was made
 * from the fact's own message, whatever language its display text is in.
 *
 * Modes:
 * - Offline (default; deterministic, no network): each fact is saved as the user's own sentence, with no
 *   model-made search terms, and each question goes through [dev.kira.domain.memory.HybridRetriever] keyword search
 *   as conversation retrieval runs it. This measures the deterministic layer alone. The dev set runs in every
 *   `desktopTest`; the held-out set only with `KIRA_MEMORY_SET=heldout`.
 * - Live (`KIRA_MEMORY_LIVE=1` with `KIRA_LIVE_GEMINI_KEY`): every fact is said in a chat of its persona's isolated
 *   Space, the app's own extraction saves it (with its multilingual search terms), "Search memories by meaning" is
 *   on, and each question is searched with its embedding (keyword plus vector, RRF). A sample is also asked in the
 *   chat, end to end. Suite `memory-retrieval` of `live-openai.yml`.
 */
class MemoryRetrievalEvalTest {
    private class Fact(val id: String, val concept: String, val space: String, val lang: String, val turn: String)
    private class Question(val id: String, val concept: String, val space: String, val factLang: String, val variant: String, val query: String, val expect: List<String>)
    private class Control(val id: String, val space: String, val query: String)
    private class Scored(val q: Question, val rank: Int?, val stored: Boolean, val millis: Double, val top: String)

    /** The app's own retrieval for a question: T0/T1 routing, the planner's queries and the user's words, merged. */
    private class ProductScored(val q: Question, val rank: Int?, val planned: Boolean, val searched: Boolean, val fusedRank: Int? = null, val rescued: Boolean = false, val route: String = "")

    @Test fun multilingualMemoryRetrieval() {
        val live = System.getenv("KIRA_MEMORY_LIVE") == "1"
        val key = System.getenv("KIRA_LIVE_GEMINI_KEY")?.trim().orEmpty()
        if (live && key.isEmpty()) return
        val set = System.getenv("KIRA_MEMORY_SET")?.trim().takeUnless { it.isNullOrEmpty() } ?: "dev"
        // The frozen held-out set runs only when asked for by name, so no routine run shows its results.
        if (set !in setOf("dev", "heldout", "final", "final2", "final3", "final4", "final5", "final6")) fail("unknown KIRA_MEMORY_SET $set")
        if (set == "heldout" && System.getenv("KIRA_MEMORY_SET") != "heldout") return
        // The fresh final set (written after the held-out set was consumed) is run once, live, as AT-AMEM-04's evidence.
        if (set.startsWith("final") && !live) fail("the final sets run only live, once")
        val data = Json.parseToJsonElement(assertNotNull(javaClass.getResource("/evals/memory-retrieval-$set.json")).readText()).jsonObject
        fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content
        val facts = data["facts"]!!.jsonArray.map { it.jsonObject }.map { Fact(it.s("id"), it.s("concept"), it.s("space"), it.s("lang"), it.s("turn")) }
        val questions = data["questions"]!!.jsonArray.map { it.jsonObject }.map { q ->
            Question(q.s("id"), q.s("concept"), q.s("space"), q.s("factLang"), q.s("variant"), q.s("query"), q["expect"]!!.jsonArray.map { it.jsonPrimitive.content })
        }
        val controls = data["controls"]!!.jsonArray.map { it.jsonObject }.map { Control(it.s("id"), it.s("space"), it.s("query")) }
        val model = System.getenv("KIRA_LIVE_GEMINI_MODEL")?.trim().takeUnless { it.isNullOrEmpty() }
            ?: System.getenv("KIRA_LIVE_MODEL")?.trim().takeUnless { it.isNullOrEmpty() }
            ?: "gemini-3.5-flash-lite"

        val scored = mutableListOf<Scored>()
        val controlHits = mutableListOf<String>()
        val endToEnd = mutableListOf<Pair<Question, Boolean>>()
        val notes = mutableListOf<String>()
        val product = mutableListOf<ProductScored>()
        val unstored = mutableListOf<String>()
        // The search terms the extractor saved with each fact's memory, shown for missed facts: a dialect word the
        // question used and no term covers is a save-time gap, not a ranking one.
        val termsByFact = mutableMapOf<String, List<String>>()
        var spentMicros = 0L

        runBlocking {
            val directory = Files.createTempDirectory("kira-memory-retrieval").toFile().apply { deleteOnExit() }
            val koin = isolatedKira(testPlatform(directory, InMemorySecretStore())).koin
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val controller = KiraAppController(koin, scope, memoryDebounceMillis = 800L)
            val runStart = System.currentTimeMillis()
            try {
                withTimeout(if (live) 100 * 60_000L else 10 * 60_000L) {
                    val rt = assertNotNull(controller.start())
                    if (live) {
                        if (!controller.configureModel(ModelSetupInput(ModelProvider.GEMINI, "", key, model, ""))) fail("the Gemini account could not be added")
                        controller.setMemorySearchEnabled(true)
                        withTimeoutOrNull(20_000) { while (rt.memorySearchRoute() == null) delay(100) } ?: fail("memory search did not turn on")
                    }
                    val spaces = facts.map { it.space }.distinct()
                    spaces.forEach { controller.createSpace(it, isolated = true).join() }
                    fun spaceId(name: String) = SpaceId(rt.store.spaces.list().first { it.name == name }.id)
                    // The message each fact was said in: a memory made from it is that fact's memory.
                    val factMessage = mutableMapOf<String, String>()
                    // What extraction did with the window that read each fact's turn ("applied 1, unverified_quote 1").
                    val outcomeByFact = mutableMapOf<String, String>()

                    if (live) {
                        fun extracted(chat: ChatId): Boolean {
                            val lastUser = rt.store.messages.list(chat.value).lastOrNull { it.role == "user" }?.id ?: return false
                            return rt.store.settings.get(PostTurnMemoryExtraction.positionKey(chat)) == lastUser
                        }
                        for (space in spaces) {
                            controller.selectSpace(space)
                            controller.createNewChat()
                            for (fact in facts.filter { it.space == space }) {
                                // A few facts per chat, as people tell them, so extraction sees a short conversation.
                                if (factMessage.size % 4 == 0) controller.createNewChat()
                                withTimeoutOrNull(120_000) { controller.sendMessage(fact.turn) } ?: notes.add("${fact.id}: the turn was not answered")
                                val chat = controller.ui.value.chat.activeChatId?.let(::ChatId) ?: continue
                                val messageId = rt.store.messages.list(chat.value).lastOrNull { it.role == "user" }?.id ?: continue
                                factMessage[fact.id] = messageId
                                withTimeoutOrNull(180_000) { while (!extracted(chat)) delay(250) } ?: notes.add("${fact.id}: extraction never read the turn")
                                outcomeByFact[fact.id] = (controller.memoryExtractionOutcomes ?: "none") +
                                    controller.memoryExtractionRejections.joinToString("") { "; $it" }
                            }
                        }
                        rt.syncMemoryEmbeddings()
                    } else {
                        for (fact in facts) {
                            val chat = rt.store.chats.create(spaceId(fact.space).value, fact.space)
                            val message = (rt.store.messages.insertUserMessage(chat.id, "c-${fact.id}", fact.turn) as dev.kira.core.database.UserMessageInsert.Inserted).message
                            val saved = rt.memoryService.saveExplicit(
                                spaceId(fact.space), MemoryType.FACT, "user", "fact", fact.turn, fact.turn,
                                sourceMessageId = message.id, quoteText = fact.turn,
                            )
                            if (saved !is Outcome.Success) fail("${fact.id} could not be saved: $saved")
                            factMessage[fact.id] = message.id
                        }
                    }

                    fun memoryOf(item: MemoryItem): Set<String> = rt.store.memories.sources(item.id).map { it.message_id }.toSet()
                    val activeByFact = facts.associate { f ->
                        val space = spaceId(f.space)
                        f.id to rt.store.memories.listVisible(space.value, true, MemoryStatus.ACTIVE.wire)
                            .filter { m -> factMessage[f.id] in rt.store.memories.sources(m.id).map { it.message_id } }.map { it.id }.toSet()
                    }

                    // Why a fact has no active memory: a memory from its turn that waits for confirmation (sensitive or
                    // hedged, by design) or was replaced by a later fact, or no memory from that turn at all.
                    if (live) {
                        for (f in facts) {
                            termsByFact[f.id] = activeByFact[f.id].orEmpty().flatMap { rt.store.memories.searchTerms(it) }.distinct()
                        }
                        for (f in facts.filter { activeByFact[it.id].isNullOrEmpty() }) {
                            val space = spaceId(f.space).value
                            val fromTurn = listOf(MemoryStatus.PENDING_CONFIRMATION, MemoryStatus.SUPERSEDED, MemoryStatus.RETRACTED).flatMap { status ->
                                rt.store.memories.listVisible(space, true, status.wire)
                                    .filter { m -> factMessage[f.id] in rt.store.memories.sources(m.id).map { it.message_id } }
                                    .map { m ->
                                        val first = rt.store.memories.history(m.id).firstOrNull()
                                        val why = first?.reason ?: "-"
                                        // Which memory it was held against or replaced by, with both keys, so a false
                                        // conflict shows which subject and predicate matched.
                                        fun keyOf(id: String?) = id?.let { rt.store.memories.get(it) }
                                            ?.let { o -> " [${o.subject} | ${o.predicate}: ${o.display_text.take(40)}]" } ?: ""
                                        val replaces = first?.after_json?.let { Regex("\"replaces\":\"([^\"]+)\"").find(it)?.groupValues?.get(1) }
                                        val other = when {
                                            replaces != null -> " vs" + keyOf(replaces)
                                            m.superseded_by != null -> " by" + keyOf(m.superseded_by)
                                            else -> ""
                                        }
                                        "${status.wire} (${m.origin}, reason $why, confidence ${m.confidence}) " +
                                            "[${m.subject} | ${m.predicate}]$other: ${m.display_text.take(60)}"
                                    }
                            }
                            unstored += "${f.id} \"${f.turn}\" [extraction: ${outcomeByFact[f.id] ?: "-"}] → " + fromTurn.ifEmpty { listOf("no memory from this turn") }.joinToString("; ")
                        }
                        // Active memories that cite none of the facts' turns: a fact stored against the wrong message
                        // would show here, and would be wrongly counted as not stored above.
                        val factTurns = factMessage.values.toSet()
                        for (space in spaces) {
                            rt.store.memories.listVisible(spaceId(space).value, true, MemoryStatus.ACTIVE.wire)
                                .filter { m -> rt.store.memories.sources(m.id).none { it.message_id in factTurns } }
                                .forEach { unstored += "($space) active, cites no fact turn: ${it.display_text.take(60)}" }
                        }
                    }

                    for (q in questions) {
                        val fact = facts.first { it.space == q.space && it.concept == q.concept }
                        val space = spaceId(q.space)
                        val embedding = if (live) rt.memoryEmbeddings.query(q.query, space) else null
                        val t0 = System.nanoTime()
                        val hits = rt.hybridRetriever.retrieve(space, q.query, embedding, matchAnyTerm = true)
                        val ms = (System.nanoTime() - t0) / 1e6
                        val rank = hits.indexOfFirst { factMessage[fact.id] in memoryOf(it.item) }.takeIf { it >= 0 }?.plus(1)
                        scored += Scored(q, rank, activeByFact[fact.id].orEmpty().isNotEmpty(), ms, hits.take(3).joinToString(" / ") { it.item.displayText.take(40) })
                    }

                    // The product path, as ConversationEngine.retrieveFor runs it: the router decides whether the turn
                    // searches memory and, when the planner runs, adds its queries to the user's own words.
                    if (live) {
                        // One chat per question, so each decision's route (tier, planner fallback) can be read back.
                        val planChats = questions.associate { q -> q.id to ChatId(rt.store.chats.create(spaceId(q.space).value, "plan").id) }
                        for (batch in questions.chunked(8)) {
                            product += kotlinx.coroutines.coroutineScope {
                                batch.map { q ->
                                    async {
                                        val fact = facts.first { it.space == q.space && it.concept == q.concept }
                                        val space = spaceId(q.space)
                                        val decision = rt.turnRouter.decide(space, planChats.getValue(q.id), q.query)
                                        val queries = if (decision.memory) (decision.queries + q.query).map { it.trim() }.filter { it.isNotEmpty() }.distinct() else emptyList()
                                        val perQuery = queries.map { query ->
                                            rt.hybridRetriever.retrieve(space, query, rt.memoryEmbeddings.query(query, space), matchAnyTerm = true)
                                        }
                                        // As the engine merges today (each memory's best score from any one query), and
                                        // fused (scores added across queries), to compare the two on the dev set.
                                        val first = perQuery.flatten().sortedByDescending { it.rrfScore }.distinctBy { it.item.id }
                                            .take(dev.kira.domain.memory.HybridRetriever.DEFAULT_MAX_RESULTS)
                                        // As ConversationEngine.rescue: when a turn that needs memory found none, the
                                        // planner model rewrites the question once and those queries are searched.
                                        var rescued = false
                                        val best = if (first.isNotEmpty() || !decision.memory || !decision.rewriteAllowed) first else {
                                            val extra = kotlinx.coroutines.withTimeoutOrNull(dev.kira.domain.conversations.ConversationEngine.RESCUE_BUDGET_MILLIS) {
                                                rt.contextPlanner.rewrite(planChats.getValue(q.id), q.query)
                                            }.orEmpty().map { it.trim() }.filter { it.isNotEmpty() && it !in queries }.distinct()
                                                .take(dev.kira.domain.conversations.ConversationEngine.MAX_RESCUE_QUERIES)
                                            rescued = extra.isNotEmpty()
                                            extra.flatMap { query ->
                                                rt.hybridRetriever.retrieve(space, query, rt.memoryEmbeddings.query(query, space), matchAnyTerm = true)
                                            }.sortedByDescending { it.rrfScore }.distinctBy { it.item.id }
                                                .take(dev.kira.domain.memory.HybridRetriever.DEFAULT_MAX_RESULTS)
                                        }
                                        val fused = dev.kira.domain.memory.HybridRetriever.fuse(perQuery)
                                        fun rankIn(hits: List<dev.kira.domain.memory.RetrievedMemory>) =
                                            hits.indexOfFirst { factMessage[fact.id] in memoryOf(it.item) }.takeIf { it >= 0 }?.plus(1)
                                        val route = rt.turnRouter.recentRoutes().lastOrNull { it.chatId == planChats.getValue(q.id) }
                                            ?.let { r -> "${r.tier}${r.fallbackReason?.let { "/$it" }.orEmpty()}${if (r.plannerRequired) " (T1 required)" else ""}" }.orEmpty()
                                        ProductScored(q, rankIn(best), decision.queries.any { it.trim() != q.query.trim() }, decision.memory, rankIn(fused), rescued, route)
                                    }
                                }.map { it.await() }
                            }
                        }
                    }
                    for (c in controls) {
                        val space = spaceId(c.space)
                        val embedding = if (live) rt.memoryEmbeddings.query(c.query, space) else null
                        val hits = rt.hybridRetriever.retrieve(space, c.query, embedding, matchAnyTerm = true)
                        if (hits.isNotEmpty()) controlHits += "${c.id} \"${c.query}\" → ${hits.first().item.displayText.take(50)}"
                    }

                    // End to end on a sample: the app's answer to the question names the fact.
                    if (live) {
                        val sample = questions.filter { it.variant in setOf("eg", "gulf", "lev", "magh", "franco", "mixed") }
                            .shuffled(kotlin.random.Random(7)).take((System.getenv("KIRA_MEMORY_E2E")?.toIntOrNull() ?: 48))
                        for (q in sample) {
                            controller.selectSpace(q.space)
                            controller.createNewChat()
                            withTimeoutOrNull(120_000) { controller.sendMessage(q.query) }
                            val answer = controller.ui.value.chat.messages.lastOrNull { !it.isUser }?.text.orEmpty()
                            endToEnd += q to q.expect.any { e -> norm(answer).contains(norm(e)) }
                        }
                        rt.outboxWorker.drain()
                        spentMicros = rt.store.usage.listSince(runStart).sumOf { it.cost_micros }
                    }
                }
            } finally {
                scope.coroutineContext.job.cancelAndJoin()
                koin.get<StoreSession>().close()
            }
        }

        // A run whose provider calls failed measures nothing: run 47573726242 kept going after the key was revoked and
        // reported 34% recall from a planner that failed on 311 of 480 questions and an extractor that saved half the facts.
        val streamFailed = product.count { "STREAM_FAILED" in it.route }
        val invalid = live && streamFailed > questions.size * MAX_STREAM_FAILED_SHARE
        val report = buildString {
            append("## Memory retrieval eval — set `$set`, ${if (live) "live ($model, keyword + embeddings, extractor terms)" else "offline (deterministic layer only)"}\n\n")
            if (invalid) append("**INVALID RUN: the planner's provider stream failed on $streamFailed of ${questions.size} questions. These numbers measure the failure, not retrieval.**\n\n")
            append("- ${facts.size} facts, ${questions.size} questions, ${controls.size} off-topic controls.\n")
            if (live) {
                append("- Facts saved as an active memory: ${scored.map { it.q }.let { facts.count { f -> scored.any { s -> s.q.space == f.space && s.q.concept == f.concept && s.stored } } }} of ${facts.size}.\n")
                append("- Ledger cost: ${"$%.4f".format(spentMicros / 1e6)}.\n")
            }
            fun line(label: String, rows: List<Scored>) {
                if (rows.isEmpty()) return
                val n = rows.size
                val r1 = rows.count { it.rank == 1 }
                val r5 = rows.count { (it.rank ?: 99) <= 5 }
                val mrr = rows.sumOf { s -> s.rank?.let { 1.0 / it } ?: 0.0 } / n
                append("| $label | $n | ${pct(r1, n)} | ${pct(r5, n)} | ${"%.3f".format(mrr)} | ${ci(r5, n)} |\n")
            }
            append("\n| Slice | n | Recall@1 | Recall@5 | MRR | Recall@5 95% CI |\n| --- | --- | --- | --- | --- | --- |\n")
            line("**all**", scored)
            line("arabic questions (msa, eg, gulf, lev, magh)", scored.filter { it.q.variant in ARABIC })
            for (v in listOf("en", "msa", "eg", "gulf", "lev", "magh", "franco", "mixed")) line("question: $v", scored.filter { it.q.variant == v })
            for (l in listOf("en", "msa", "eg")) line("fact: $l", scored.filter { it.q.factLang == l })
            line("cross-language (fact en, Arabic question)", scored.filter { it.q.factLang == "en" && it.q.variant in ARABIC })
            line("cross-language (fact Arabic, English question)", scored.filter { it.q.factLang != "en" && it.q.variant == "en" })
            if (live) line("given the fact was stored", scored.filter { it.stored })
            if (product.isNotEmpty()) {
                fun pline(label: String, rows: List<ProductScored>) {
                    if (rows.isEmpty()) return
                    val n = rows.size
                    val r1 = rows.count { it.rank == 1 }
                    val r5 = rows.count { (it.rank ?: 99) <= 5 }
                    val mrr = rows.sumOf { r -> r.rank?.let { 1.0 / it } ?: 0.0 } / n
                    append("| $label | $n | ${pct(r1, n)} | ${pct(r5, n)} | ${"%.3f".format(mrr)} | ${ci(r5, n)} |\n")
                }
                append("\n### Product path: routing, planner queries and the user's words (what a chat turn retrieves)\n\n")
                append("- Queries beyond the user's own words (from T1): ${product.count { it.planned }} of ${product.size} (${pct(product.count { it.planned }, product.size)}); memory not searched at all: ${product.count { !it.searched }}; rewritten after finding nothing: ${product.count { it.rescued }} (found the fact then: ${product.count { it.rescued && it.rank != null }}).\n\n")
                append("| Slice | n | Recall@1 | Recall@5 | MRR | Recall@5 95% CI |\n| --- | --- | --- | --- | --- | --- |\n")
                pline("**all**", product)
                pline("arabic questions (msa, eg, gulf, lev, magh)", product.filter { it.q.variant in ARABIC })
                for (v in listOf("en", "msa", "eg", "gulf", "lev", "magh", "franco", "mixed")) pline("question: $v", product.filter { it.q.variant == v })
                val storedConcepts = scored.filter { it.stored }.map { it.q.id }.toSet()
                pline("given the fact was stored", product.filter { it.q.id in storedConcepts })
                val fused = product.map { ProductScored(it.q, it.fusedRank, it.planned, it.searched) }
                append("\n#### Same turns, queries fused (RRF scores added across queries)\n\n")
                append("| Slice | n | Recall@1 | Recall@5 | MRR | Recall@5 95% CI |\n| --- | --- | --- | --- | --- | --- |\n")
                pline("**all**", fused)
                pline("arabic questions (msa, eg, gulf, lev, magh)", fused.filter { it.q.variant in ARABIC })
                for (v in listOf("en", "msa", "eg", "gulf", "lev", "magh", "franco", "mixed")) pline("question: $v", fused.filter { it.q.variant == v })
                pline("given the fact was stored", fused.filter { it.q.id in storedConcepts })
                // Which chat-path misses never searched memory, and how the router decided each (tier/planner fallback).
                val unsearched = product.filter { !it.searched }
                if (unsearched.isNotEmpty()) {
                    append("\n<details><summary>Memory not searched (${unsearched.size}), by route</summary>\n\n")
                    unsearched.groupBy { it.route }.toSortedMap().forEach { (route, rows) -> append("- $route: ${rows.size}\n") }
                    append("\n")
                    unsearched.forEach { append("- ${it.q.id} \"${it.q.query}\": ${it.route}\n") }
                    append("\n</details>\n")
                }
                val productMisses = product.filter { it.searched && (it.rank ?: 99) > 5 }
                if (productMisses.isNotEmpty()) {
                    append("\n<details><summary>Searched but missed on the chat path (${productMisses.size}), by route</summary>\n\n")
                    productMisses.groupBy { it.route }.toSortedMap().forEach { (route, rows) -> append("- $route: ${rows.size}\n") }
                    append("\n</details>\n")
                }
            }
            append("\n- Off-topic controls that retrieved a memory: ${controlHits.size} of ${controls.size} (${pct(controlHits.size, controls.size)}).\n")
            append("- Retrieval time per question: mean ${"%.2f".format(scored.map { it.millis }.average())} ms, p95 ${"%.2f".format(p95(scored.map { it.millis }))} ms (runner, indicative).\n")
            if (endToEnd.isNotEmpty()) {
                append("- End to end (answer names the fact, dialect and Franco questions): ${endToEnd.count { it.second }} of ${endToEnd.size} (${pct(endToEnd.count { it.second }, endToEnd.size)}).\n")
            }
            val misses = scored.filter { (it.rank ?: 99) > 5 }
            append("\n### Failure categories (${misses.size} misses)\n\n")
            append("- not stored as an active memory: ${misses.count { !it.stored }}\n")
            append("- stored, not retrieved at all: ${misses.count { it.stored && it.rank == null }}\n")
            append("- retrieved below rank 5: ${misses.count { it.rank != null }}\n")
            append("\n### Misses by concept\n\n")
            misses.groupBy { it.q.concept }.toSortedMap().forEach { (c, rows) -> append("- $c: ${rows.size} (${rows.joinToString { it.q.variant + "/" + it.q.factLang }})\n") }
            append("\n<details><summary>Every miss</summary>\n\n")
            misses.forEach { append("- ${it.q.id} \"${it.q.query}\": rank ${it.rank ?: "-"}, top: ${it.top.ifEmpty { "none" }}\n") }
            append("\n</details>\n")
            val missedFacts = misses.filter { it.stored }.map { q -> facts.first { it.space == q.q.space && it.concept == q.q.concept }.id }.distinct()
            if (live && missedFacts.isNotEmpty()) {
                append("\n<details><summary>Saved search terms of stored facts with a miss (${missedFacts.size})</summary>\n\n")
                missedFacts.forEach { id -> append("- $id: ${termsByFact[id].orEmpty().joinToString(" · ").ifEmpty { "(none)" }}\n") }
                append("\n</details>\n")
            }
            if (controlHits.isNotEmpty()) append("\n<details><summary>Controls that retrieved</summary>\n\n${controlHits.joinToString("\n") { "- $it" }}\n\n</details>\n")
            if (unstored.isNotEmpty()) append("\n<details><summary>Facts with no active memory (${unstored.size})</summary>\n\n${unstored.joinToString("\n") { "- $it" }}\n\n</details>\n")
            if (notes.isNotEmpty()) append("\nNotes: ${notes.joinToString("; ")}\n")
        }
        System.getenv("KIRA_LIVE_REPORT")?.takeIf { it.isNotBlank() }?.let { File(it).apply { parentFile?.mkdirs() }.writeText(report) }
        File("build/reports/memory-retrieval/$set-${if (live) "live" else "offline"}.md").apply { parentFile.mkdirs() }.writeText(report)
        println(report)
        assertTrue(scored.size == questions.size, "every question was scored")
        if (invalid) fail("invalid run: the planner's provider stream failed on $streamFailed of ${questions.size} questions")
    }

    private fun pct(k: Int, n: Int) = if (n == 0) "-" else "%.1f%%".format(100.0 * k / n)

    /** Wilson 95% interval for k of n. */
    private fun ci(k: Int, n: Int): String {
        if (n == 0) return "-"
        val z = 1.96
        val p = k.toDouble() / n
        val d = 1 + z * z / n
        val c = (p + z * z / (2 * n)) / d
        val h = z * kotlin.math.sqrt(p * (1 - p) / n + z * z / (4.0 * n * n)) / d
        return "%.1f–%.1f%%".format(100 * (c - h), 100 * (c + h))
    }

    private fun p95(values: List<Double>): Double = values.sorted().let { if (it.isEmpty()) 0.0 else it[((it.size - 1) * 0.95).toInt()] }

    private fun norm(s: String) = dev.kira.core.common.ArabicNormalizer.normalizeText(s).lowercase()

    private companion object {
        val ARABIC = setOf("msa", "eg", "gulf", "lev", "magh")

        /** Above this share of questions with a failed planner stream, a live run is reported invalid and fails. */
        const val MAX_STREAM_FAILED_SHARE = 0.02
    }
}
