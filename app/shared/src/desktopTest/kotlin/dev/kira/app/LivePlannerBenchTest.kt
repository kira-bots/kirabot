package dev.kira.app

import dev.kira.app.di.isolatedKira
import dev.kira.core.model.ChatId
import dev.kira.core.model.MessageRole
import dev.kira.core.model.Outcome
import dev.kira.core.model.ProviderAccountId
import dev.kira.core.model.RouteId
import dev.kira.core.model.SpaceId
import dev.kira.core.net.AllowedDestination
import dev.kira.core.net.DestinationPolicy
import dev.kira.core.net.EgressBroker
import dev.kira.core.net.EgressPurpose
import dev.kira.core.net.InMemoryEgressLog
import dev.kira.core.net.Origin
import dev.kira.core.secrets.SecretRef
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.memory.HybridRetriever
import dev.kira.domain.memory.MemoryType
import dev.kira.domain.orchestrator.ContextPlanner
import dev.kira.domain.orchestrator.DeterministicRouter
import dev.kira.domain.orchestrator.RetrievalPlan
import dev.kira.domain.orchestrator.T0Decision
import dev.kira.domain.providers.AuthKind
import dev.kira.domain.providers.BundledCatalog
import dev.kira.domain.providers.CredentialResolver
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.InferenceEvent
import dev.kira.domain.providers.InferencePort
import dev.kira.domain.providers.InferenceRequest
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.ProviderAccount
import dev.kira.domain.providers.ProviderRoute
import dev.kira.domain.providers.TokenUsage
import dev.kira.providers.gemini.GeminiAdapter
import dev.kira.providers.openai.OpenAiResponsesAdapter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.fail

/**
 * Chooses the T1 planner's Fast-route model on evidence (AT-ORCH-01/06): each candidate gets every turn of a labeled
 * planner set through Kira's own adapters and egress broker, with no budget, and the report gives what the 600 ms
 * budget would have kept. Candidates take turns case by case, so a slow minute on the network hits all of them.
 *
 * Quality is measured on what the turn would get: T1's plan merged with T0's when T1 answered in time, else T0's
 * alone. Memory recall is checked by running the plan's queries through Kira's [HybridRetriever] (keywords only,
 * memory search's default) over the seeded memories, top 5, as the conversation engine does.
 *
 * Runs only when `KIRA_LIVE_PLANNER=1`, which only the dispatch-only `live-openai.yml` suite `planner-bench` sets. It
 * never prints a key. Spend: one short structured call per candidate per turn.
 */
class LivePlannerBenchTest {
    private data class Candidate(val provider: String, val model: String, val variant: String?) {
        val label get() = "$provider:$model" + (variant?.let { "#$it" } ?: "")
    }

    private data class Call(
        val millis: Long,
        val firstTextMillis: Long?,
        val plan: RetrievalPlan?,
        val usage: TokenUsage?,
        val error: String?,
    ) {
        val inBudget get() = plan != null && millis <= ContextPlanner.DEFAULT_BUDGET_MILLIS
    }

    private data class Scored(val row: PlannerEvalSet.Row, val t0Planner: Boolean, val call: Call?)

    private val json = Json { ignoreUnknownKeys = true }

    @Test fun plannerModelsOnALabeledSet() {
        if (System.getenv("KIRA_LIVE_PLANNER") != "1") return
        val openAiKey = System.getenv("KIRA_LIVE_OPENAI_KEY")?.trim().orEmpty()
        val geminiKey = System.getenv("KIRA_LIVE_GEMINI_KEY")?.trim().orEmpty()
        val candidates = (System.getenv("KIRA_LIVE_PLANNER_MODELS")?.takeIf { it.isNotBlank() } ?: DEFAULT_CANDIDATES)
            .split(',').map { it.trim() }.filter { it.isNotEmpty() }.map { spec ->
                val provider = spec.substringBefore(':')
                val rest = spec.substringAfter(':')
                Candidate(provider, rest.substringBefore('#'), rest.substringAfter('#', "").ifEmpty { null })
            }
        val (setName, rows) = PlannerEvalSet.selected()
        val failures = mutableListOf<String>()
        val results = candidates.associateWith { mutableListOf<Scored>() }
        val cold = mutableMapOf<Candidate, Call>()
        val listed = mutableMapOf<String, List<String>>()
        val hits = mutableMapOf<Pair<String, String>, Boolean>()

        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val broker = EgressBroker(
                DestinationPolicy(
                    listOf(
                        AllowedDestination(Origin.parse(OPENAI_BASE)!!, setOf(EgressPurpose.PROVIDER), label = "OpenAI"),
                        AllowedDestination(Origin.parse(GEMINI_BASE)!!, setOf(EgressPurpose.PROVIDER), label = "Gemini"),
                    ),
                ),
                InMemoryEgressLog(),
            )
            try {
                withTimeout(60 * 60_000) {
                    val secrets = InMemorySecretStore().apply {
                        if (openAiKey.isNotEmpty()) put(SecretRef.provider("openai"), openAiKey.encodeToByteArray())
                        if (geminiKey.isNotEmpty()) put(SecretRef.provider("gemini"), geminiKey.encodeToByteArray())
                    }
                    val credentials = CredentialResolver(secrets)
                    val ports = mapOf("openai" to OpenAiResponsesAdapter(broker, credentials), "gemini" to GeminiAdapter(broker, credentials))
                    val accounts = mapOf("openai" to account("openai", Dialect.OPENAI_RESPONSES, OPENAI_BASE), "gemini" to account("gemini", Dialect.GEMINI, GEMINI_BASE))
                    for (c in candidates) {
                        if (c.provider !in ports) fail("unknown provider in ${c.label} (expected openai or gemini)")
                        val key = if (c.provider == "openai") openAiKey else geminiKey
                        if (key.isEmpty()) fail("${c.label} needs the ${c.provider} key, which this job does not have")
                    }
                    for (provider in candidates.map { it.provider }.distinct()) {
                        when (val r = ports.getValue(provider).listModels(accounts.getValue(provider))) {
                            is Outcome.Success -> listed[provider] = r.value.map { it.id }
                            is Outcome.Failure -> failures += "listing $provider models failed: ${r.error.detail}"
                        }
                    }

                    // The memories the turns ask about, in a real store, searched by Kira's own retriever.
                    val dir = Files.createTempDirectory("kira-live-planner").toFile().apply { deleteOnExit() }
                    val controller = KiraAppController(isolatedKira(testPlatform(dir, InMemorySecretStore())).koin, scope, memoryDebounceMillis = 24 * 3_600_000L)
                    val rt = assertNotNull(controller.start())
                    val space = SpaceId(rt.store.spaces.list().first().id)
                    val idByKey = PlannerEvalSet.MEMORIES.associate { (subject, predicate, value) ->
                        val type = if (subject == "user") MemoryType.FACT else MemoryType.PERSON
                        val saved = rt.memoryService.saveExplicit(space, type, subject, predicate, value, displayText = value)
                        val id = (saved as? Outcome.Success)?.value?.id ?: fail("seeding memory '$subject $predicate' failed: $saved")
                        PlannerEvalSet.key(subject, predicate) to id
                    }
                    fun recalls(plan: RetrievalPlan, row: PlannerEvalSet.Row): Boolean {
                        val target = row.target ?: return false
                        if (!plan.retrieveMemory) return false
                        val queries = plan.memoryQueries.filter { it.isNotBlank() }.ifEmpty { listOf(row.text) }
                        return queries.flatMap { rt.hybridRetriever.retrieve(space, it, null, matchAnyTerm = true) }
                            .sortedByDescending { it.rrfScore }.distinctBy { it.item.id }.take(HybridRetriever.DEFAULT_MAX_RESULTS)
                            .any { it.item.id == idByKey[target] }
                    }

                    suspend fun single(c: Candidate, text: String): Call {
                        val account = accounts.getValue(c.provider)
                        val route = ProviderRoute(id = RouteId("bench-${c.label}"), accountId = account.id, modelId = c.model, displayName = c.model, role = ModelRole.FAST, priority = 0, enabled = true, createdAt = 1L, updatedAt = 1L)
                        val reasoning = BundledCatalog.default.models.firstOrNull { it.id == c.model }?.capabilities?.reasoning ?: false
                        val request = withVariant(ContextPlanner.buildRequest(route, account, text, reasoning), c.variant)
                        val out = StringBuilder()
                        var usage: TokenUsage? = null
                        var error: String? = null
                        var first: Long? = null
                        val started = System.nanoTime()
                        val finished = withTimeoutOrNull(CALL_CAP_MILLIS) {
                            ports.getValue(c.provider).stream(request).collect { ev ->
                                when (ev) {
                                    is InferenceEvent.TextDelta -> {
                                        if (first == null) first = (System.nanoTime() - started) / 1_000_000
                                        out.append(ev.text)
                                    }
                                    is InferenceEvent.Usage -> usage = ev.usage
                                    is InferenceEvent.Failed -> error = "${ev.error::class.simpleName}: ${ev.error.detail}"
                                    else -> Unit
                                }
                            }
                        } != null
                        val millis = (System.nanoTime() - started) / 1_000_000
                        if (!finished) error = "no answer within $CALL_CAP_MILLIS ms"
                        val plan = if (error == null) runCatching { json.decodeFromString<RetrievalPlan>(out.toString().trim()) }.getOrNull() else null
                        if (plan == null && error == null) error = "not a plan: ${out.take(80)}"
                        return Call(millis, first, plan, usage, error)
                    }

                    // hedge=N sends N identical calls at once and takes the first valid plan; the others are cancelled
                    // (their tokens still count: every call's usage is summed).
                    suspend fun call(c: Candidate, text: String): Call {
                        val hedge = c.variant?.split('+')?.firstOrNull { it.startsWith("hedge=") }?.substringAfter('=')?.toInt() ?: 1
                        if (hedge <= 1) return single(c, text)
                        val started = System.nanoTime()
                        return coroutineScope {
                            val calls = List(hedge) { async { single(c, text) } }
                            val done = mutableListOf<Call>()
                            var winner: Call? = null
                            val pending = calls.toMutableList()
                            while (winner == null && pending.isNotEmpty()) {
                                val (d, r) = select<Pair<Deferred<Call>, Call>> { pending.forEach { d -> d.onAwait { d to it } } }
                                pending.remove(d)
                                done += r
                                if (r.plan != null) winner = r
                            }
                            pending.forEach { it.cancel() }
                            val best = winner ?: done.first()
                            val tokens = done.mapNotNull { it.usage }
                            best.copy(
                                millis = (System.nanoTime() - started) / 1_000_000,
                                usage = TokenUsage(inputTokens = tokens.sumOf { it.inputTokens } * hedge / done.size, outputTokens = tokens.sumOf { it.outputTokens } * hedge / done.size),
                            )
                        }
                    }

                    // One warm-up call each, outside the results: a new connection's TLS setup is not the steady state.
                    for (c in candidates) cold[c] = call(c, "What is my coffee order?")
                    for (row in rows) {
                        val t0 = DeterministicRouter.route(row.text, PlannerEvalSet.KNOWN_ENTITIES) as? T0Decision.ProceedToModel
                        val heuristic = t0?.heuristicPlan ?: RetrievalPlan()
                        hits["T0" to row.id] = recalls(heuristic, row)
                        for (c in candidates) {
                            val r = call(c, row.text)
                            results.getValue(c) += Scored(row, sendsToT1(t0), r)
                            r.plan?.let { p ->
                                hits["raw:${c.label}" to row.id] = recalls(p, row)
                                hits["all:${c.label}" to row.id] = recalls(if (r.inBudget) ContextPlanner.mergeWithHeuristic(p, heuristic) else heuristic, row)
                            }
                            // As deployed: T1 on the turns TurnRouter sends it in a space with memories.
                            val deployed = r.plan?.takeIf { r.inBudget && sendsToT1(t0) }?.let { ContextPlanner.mergeWithHeuristic(it, heuristic) } ?: heuristic
                            hits["gated:${c.label}" to row.id] = recalls(deployed, row)
                        }
                    }
                }
            } finally {
                broker.close()
                scope.cancel()
            }
        }

        val report = report(setName, rows, candidates, results, cold, listed, hits, failures)
        System.getenv("KIRA_LIVE_REPORT")?.takeIf { it.isNotBlank() }?.let { File(it).apply { parentFile?.mkdirs() }.writeText(report) }
        println(report)
        val broken = candidates.filter { c -> results.getValue(c).count { it.call?.plan == null } > rows.size / 2 }
        if (broken.size == candidates.size) failures += "no candidate returned a plan for most turns"
        if (failures.isNotEmpty()) fail(failures.joinToString("; "))
    }

    /** TurnRouter's rule in a space with memories: T0 asks for T1, or the turn is more than short small talk. */
    private fun sendsToT1(t0: T0Decision.ProceedToModel?): Boolean = t0 != null && (t0.needsPlanner || t0.plannerUseful)

    /** Variant parts joined by `+`: think=<level|default>, budget=<tokens>, effort=<level>, tier=<service tier>. */
    private fun withVariant(request: InferenceRequest, variant: String?): InferenceRequest {
        if (variant == null) return request
        val options = request.options.toMutableMap()
        for (part in variant.split('+')) {
            val (k, v) = part.substringBefore('=') to part.substringAfter('=', "")
            when (k) {
                "think" -> { if (v == "default") options.remove(GeminiAdapter.THINKING_LEVEL) else options[GeminiAdapter.THINKING_LEVEL] = JsonPrimitive(v) }
                "budget" -> {
                    options.remove(GeminiAdapter.THINKING_LEVEL)
                    options[GeminiAdapter.THINKING_BUDGET] = JsonPrimitive(v.toInt())
                }
                "effort" -> {
                    options["reasoning_effort"] = JsonPrimitive(v)
                    options["skip_reasoning_summary"] = JsonPrimitive(true)
                }
                "tier" -> options[OpenAiResponsesAdapter.SERVICE_TIER] = JsonPrimitive(v)
                "hedge" -> Unit
                else -> fail("unknown variant $part (think=, budget=, effort=, tier= or hedge=)")
            }
        }
        return request.copy(options = JsonObject(options))
    }

    private fun account(name: String, dialect: Dialect, base: String) = ProviderAccount(
        id = ProviderAccountId("bench-$name"), label = name, dialect = dialect, authKind = AuthKind.API_KEY, baseUrl = base,
        allowCleartext = false, secretRef = SecretRef.provider(name), extraHeaders = emptyMap(), enabled = true,
        validatedAt = null, createdAt = 1L, updatedAt = 1L,
    )

    private fun report(
        setName: String,
        rows: List<PlannerEvalSet.Row>,
        candidates: List<Candidate>,
        results: Map<Candidate, List<Scored>>,
        cold: Map<Candidate, Call>,
        listed: Map<String, List<String>>,
        hits: Map<Pair<String, String>, Boolean>,
        failures: List<String>,
    ): String {
        fun pct(n: Int, of: Int) = if (of == 0) "-" else "%.0f%%".format(100.0 * n / of)
        fun q(xs: List<Long>, p: Double) = if (xs.isEmpty()) "-" else xs.sorted()[((xs.size - 1) * p).toInt()].toString()
        val budget = ContextPlanner.DEFAULT_BUDGET_MILLIS
        val recallRows = rows.filter { it.target != null }
        val out = StringBuilder("## T1 planner models on the $setName planner set (${rows.size} turns, no budget, measured against $budget ms)\n\n")
        out.append("GitHub-hosted runner to each provider; indicative, not device numbers. Each candidate made one warm-up call first (not counted).\n\n")
        listed.forEach { (p, ids) ->
            val small = ids.filter { id -> listOf("nano", "mini", "lite", "flash").any { it in id } }.sorted()
            out.append("- $p lists ${ids.size} models; small ones: ${small.joinToString(", ") { "`$it`" }}\n")
        }
        out.append("\n### Speed, validity and cost\n\n")
        out.append("| Candidate | Warm-up (ms) | p50 (ms) | p95 (ms) | max (ms) | First text p50 | Valid plans | Within $budget ms | Mean in/out tokens | Cost per 1,000 plans |\n")
        out.append("| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |\n")
        for (c in candidates) {
            val calls = results.getValue(c).mapNotNull { it.call }
            val ms = calls.map { it.millis }
            val usages = calls.mapNotNull { it.usage }
            val inTok = usages.map { it.inputTokens }.average().takeIf { usages.isNotEmpty() } ?: 0.0
            val outTok = usages.map { it.outputTokens }.average().takeIf { usages.isNotEmpty() } ?: 0.0
            val price = BundledCatalog.default.models.firstOrNull { it.id == c.model }?.pricing
            val cost = price?.let { "$%.4f".format((inTok * it.inputMicrosPerMillion + outTok * it.outputMicrosPerMillion) / 1e9) } ?: "not in catalog"
            out.append("| `${c.label}` | ${cold[c]?.millis ?: "-"} | ${q(ms, 0.5)} | ${q(ms, 0.95)} | ${ms.maxOrNull() ?: "-"} | ${q(calls.mapNotNull { it.firstTextMillis }, 0.5)} | ${pct(calls.count { it.plan != null }, rows.size)} | ${pct(calls.count { it.inBudget }, rows.size)} | ${"%.0f".format(inTok)} / ${"%.0f".format(outTok)} | $cost |\n")
        }

        out.append("\n### Planning quality\n\n")
        out.append("Memory decision: does the plan search memories exactly when the label says a memory is needed. Recall@5: the labeled memory is among the top 5 the plan's queries find. \"As used\" means T1 merged with T0 when T1 answered within $budget ms, else T0 alone: on every turn, or as deployed (where T0 asks for T1, or, since the seeded space has memories, on every turn but short small talk). T0 alone is the floor.\n\n")
        out.append("| Plan | Memory decision accuracy | Searched when not needed | Missed a needed search | Recall@5 (${recallRows.size} turns) | Calendar right | T3 right |\n| --- | --- | --- | --- | --- | --- | --- |\n")
        val t0Plans = rows.associate { it.id to ((DeterministicRouter.route(it.text, PlannerEvalSet.KNOWN_ENTITIES) as? T0Decision.ProceedToModel)?.heuristicPlan ?: RetrievalPlan()) }
        fun qualityRow(label: String, planOf: (PlannerEvalSet.Row) -> RetrievalPlan?, hitKey: String) {
            val scored = rows.mapNotNull { r -> planOf(r)?.let { r to it } }
            val over = scored.count { (r, p) -> p.retrieveMemory && !r.needsMemory }
            val under = scored.count { (r, p) -> !p.retrieveMemory && r.needsMemory }
            out.append("| $label | ${pct(scored.size - over - under, scored.size)} | ${pct(over, scored.count { !it.first.needsMemory })} | ${pct(under, scored.count { it.first.needsMemory })} | ${pct(recallRows.count { hits[hitKey to it.id] == true }, recallRows.size)} | ${pct(scored.count { (r, p) -> p.enableCalendar == r.calendar }, scored.size)} | ${pct(scored.count { (r, p) -> p.t3Machines.isNotEmpty() == r.t3 }, scored.size)} |\n")
        }
        qualityRow("T0 alone (floor)", { t0Plans.getValue(it.id) }, "T0")
        for (c in candidates) {
            val byId = results.getValue(c).associateBy { it.row.id }
            qualityRow("`${c.label}`, raw T1", { byId[it.id]?.call?.plan }, "raw:${c.label}")
            qualityRow("`${c.label}`, as used on every turn", { r ->
                val call = byId[r.id]?.call
                val t0 = t0Plans.getValue(r.id)
                if (call?.inBudget == true) ContextPlanner.mergeWithHeuristic(call.plan!!, t0) else t0
            }, "all:${c.label}")
            qualityRow("`${c.label}`, as deployed", { r ->
                val s = byId[r.id]
                val t0 = t0Plans.getValue(r.id)
                val call = s?.call
                if (s != null && call != null && call.inBudget && s.t0Planner) ContextPlanner.mergeWithHeuristic(call.plan!!, t0) else t0
            }, "gated:${c.label}")
        }

        out.append("\n### Recall@5 by slice, as used\n\n| Plan | " + rows.map { it.slice }.distinct().joinToString(" | ") + " |\n| --- |" + rows.map { it.slice }.distinct().joinToString("") { " --- |" } + "\n")
        fun sliceRow(label: String, key: String) {
            out.append("| $label | " + rows.map { it.slice }.distinct().joinToString(" | ") { s ->
                val rs = recallRows.filter { it.slice == s }
                "${rs.count { hits[key to it.id] == true }}/${rs.size}"
            } + " |\n")
        }
        sliceRow("T0 alone", "T0")
        candidates.forEach { sliceRow("`${it.label}`, every turn", "all:${it.label}") }
        candidates.forEach { sliceRow("`${it.label}`, as deployed", "gated:${it.label}") }

        out.append("\n### Turns sent to T1\n\n")
        val t0s = rows.associateWith { r -> DeterministicRouter.route(r.text, PlannerEvalSet.KNOWN_ENTITIES) as? T0Decision.ProceedToModel }
        val asked = rows.filter { t0s[it]?.needsPlanner == true }
        val deployedRows = rows.filter { sendsToT1(t0s[it]) }
        out.append("- T0 asks for T1 on ${asked.size} of ${rows.size} turns: ${asked.joinToString(", ") { it.id }}\n")
        out.append("- As deployed in a space with memories: ${deployedRows.size} of ${rows.size} turns; skipped: ${(rows - deployedRows.toSet()).joinToString(", ") { it.id }.ifEmpty { "none" }}\n")

        out.append("\n### Errors and late answers\n\n")
        for (c in candidates) {
            val bad = results.getValue(c).filter { it.call?.inBudget != true }
            if (bad.isEmpty()) continue
            out.append("- `${c.label}`: " + bad.take(12).joinToString("; ") { s -> "${s.row.id} ${s.call?.error ?: "${s.call?.millis} ms"}" } + (if (bad.size > 12) "; …" else "") + "\n")
        }
        if (failures.isNotEmpty()) out.append("\n**Problems:**\n\n" + failures.joinToString("\n") { "- $it" } + "\n")
        return out.toString()
    }

    private companion object {
        const val OPENAI_BASE = "https://api.openai.com/v1"
        const val GEMINI_BASE = "https://generativelanguage.googleapis.com"
        const val CALL_CAP_MILLIS = 10_000L
        const val DEFAULT_CANDIDATES =
            "openai:gpt-4o-mini,openai:gpt-5.4-mini,openai:gpt-5.4-mini#hedge=2,gemini:gemini-3.5-flash-lite,gemini:gemini-3.5-flash-lite#hedge=2"
    }
}
