package dev.kira.app

import dev.kira.app.PlannerFixture.Companion.FAST_PLAN
import dev.kira.app.PlannerFixture.Companion.PLANNER_DELAY_MS
import dev.kira.app.di.isolatedKira
import dev.kira.core.model.MessageRole
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.core.net.EgressPurpose
import dev.kira.core.net.Origin
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.memory.MemoryType
import dev.kira.domain.orchestrator.ContextPlanner
import dev.kira.domain.providers.InferenceMessage
import dev.kira.domain.providers.InferencePart
import dev.kira.domain.providers.InferencePort
import dev.kira.domain.providers.InferenceRequest
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.ResolvedRoute
import dev.kira.domain.orchestrator.PlannerFallbackReason
import dev.kira.domain.orchestrator.RouteTier
import dev.kira.ui.settings.ModelProvider
import dev.kira.ui.settings.ModelSetupInput
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * AT-ORCH-06's offline latency gate. It times Kira's own work in milliseconds, so `desktopTest` leaves it out and
 * pr.yml runs it as its own step on an otherwise idle runner (`-Pkira.latencyGate`); beside `build`'s parallel test
 * workers it would time the machine's load, not Kira. The same holds for the chat's token latency below.
 */
class OrchestrationOverheadTest {
    private val fixture = PlannerFixture()

    @AfterTest fun stop() = fixture.server.stop(0)

    /**
     * AT-ORCH-06 offline: Kira-added latency before the first provider byte, timed from just before the message is
     * sent to the moment the local fixture receives the reply request (no network in between). Turns that need no
     * planner, turns whose planner answers at once, and turns whose planner misses its budget are measured apart.
     */
    @Test fun kiraAddsLittleLatencyBeforeTheProviderSeesTheRequest() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            withTimeout(240_000) {
                val dir = Files.createTempDirectory("kira-orch-overhead").toFile().apply { deleteOnExit() }
                val controller = KiraAppController(isolatedKira(testPlatform(dir, InMemorySecretStore())).koin, scope)
                val rt = assertNotNull(controller.start())
                assertTrue(controller.configureModel(ModelSetupInput(ModelProvider.COMPATIBLE, fixture.baseUrl, "", "fixture-chat", "")))
                val shared = SpaceId(rt.store.spaces.list().first().id)
                repeat(40) { i ->
                    rt.memoryService.saveExplicit(shared, MemoryType.CONTEXT, "user", "note $i", "Lisbon note $i", "Lisbon trip note number $i about Alfama")
                }

                suspend fun overhead(text: String): Long {
                    val before = fixture.replyRequests.size
                    val sent = System.nanoTime()
                    controller.sendMessage(text)
                    return (fixture.replyRequests[before].atNanos - sent) / 1_000_000
                }

                // Warm-up: first connections, class loading, the first database pages and the JIT are not what is
                // measured. Both paths are warmed: memory search measured first and cold took 162 ms at p50 on CI while
                // the same search after it took 91 ms.
                repeat(10) { overhead("Write a short line about the sea, number $it") }
                repeat(10) { overhead("My Lisbon trip notes about Alfama, warm-up $it, are useful to me.") }
                val plain = (1..20).map { overhead("Write a short line about autumn leaves, number $it") }
                assertTrue(rt.turnRouter.recentRoutes().takeLast(20).all { it.tier == RouteTier.DETERMINISTIC })
                // Statements about the user search memory with T0's query and need no planner.
                val searched = (1..10).map { overhead("My Lisbon trip notes about Alfama, entry $it, are useful to me.") }
                assertTrue(rt.turnRouter.recentRoutes().takeLast(10).all { it.tier == RouteTier.DETERMINISTIC })

                fixture.plannerDelayMs = 0
                fixture.plan = FAST_PLAN
                val planned = (1..10).map { overhead("Remind me, what did I note about Alfama, item $it?") }
                assertTrue(rt.turnRouter.recentRoutes().takeLast(10).all { it.tier == RouteTier.PLANNED })

                fixture.plannerDelayMs = PLANNER_DELAY_MS
                val missed = (1..2).map { overhead("Remind me, what else did I note about Lisbon, item $it?") }
                val paused = (1..5).map { overhead("Remind me, did I note anything about trams, item $it?") }
                val reasons = rt.turnRouter.recentRoutes().takeLast(7).map { it.fallbackReason }
                assertEquals(List(2) { PlannerFallbackReason.TIMEOUT } + List(5) { PlannerFallbackReason.SLOW_ROUTE }, reasons)

                fun p(values: List<Long>, q: Int) = values.sorted()[((q / 100.0) * values.size).toInt().coerceAtMost(values.size - 1)]
                val summary =
                    "AT-ORCH-06 Kira-added latency before the provider request (ms): " +
                        "no planner p50 ${p(plain, 50)} p95 ${p(plain, 95)} max ${plain.max()}; " +
                        "memory search without planner p50 ${p(searched, 50)} p95 ${p(searched, 95)} max ${searched.max()}; " +
                        "planner answering at once p50 ${p(planned, 50)} p95 ${p(planned, 95)} max ${planned.max()}; " +
                        "planner past its budget $missed; route paused after two misses $paused"
                println(summary)
                assertTrue(p(plain, 50) <= 150, "no-planner p50 > 150 ms. $summary")
                assertTrue(p(planned, 50) <= 600, "planner p50 > 600 ms. $summary")
                // A planner past its budget adds the budget and no more to a turn that searches memory anyway;
                // a paused route adds nothing.
                missed.forEach { assertTrue(it < ContextPlanner.DEFAULT_BUDGET_MILLIS + p(searched, 95) + 100, "missed-budget turn took $it ms. $summary") }
                assertTrue(p(searched, 50) <= 150, "memory-search p50 > 150 ms. $summary")
                assertTrue(p(paused, 50) <= 150, "paused-route p50 > 150 ms. $summary")
            }
        } finally {
            scope.cancel()
        }
    }

    /**
     * AT-ORCH-06: local tool invocation overhead ≤ 50 ms at p95. Timed from the fixture closing a response that asks
     * for a local tool to the fixture receiving the request that carries the tool's result. That covers all of Kira's
     * work for the call: finishing the stream, the run journal's tool-call rows, the tool itself, wrapping its result
     * and building the next request. Each tool is a real local tool on the real encrypted store.
     */
    @Test fun localToolCallsAddLittleLatency() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            withTimeout(240_000) {
                val dir = Files.createTempDirectory("kira-tool-overhead").toFile().apply { deleteOnExit() }
                val controller = KiraAppController(isolatedKira(testPlatform(dir, InMemorySecretStore())).koin, scope)
                val rt = assertNotNull(controller.start())
                assertTrue(controller.configureModel(ModelSetupInput(ModelProvider.COMPATIBLE, fixture.baseUrl, "", "fixture-chat", "")))
                val shared = SpaceId(rt.store.spaces.list().first().id)
                repeat(40) { i ->
                    rt.memoryService.saveExplicit(shared, MemoryType.CONTEXT, "user", "note $i", "Lisbon note $i", "Lisbon trip note number $i about Alfama")
                }
                val tools = listOf(
                    "calculator" to """{"expression":"(17*23)+4^2"}""",
                    "datetime" to """{}""",
                    "memory_search" to """{"query":"Alfama"}""",
                    "history_search" to """{"query":"river"}""",
                    "note_create" to """{"title":"Packing list","body":"Passport, charger, walking shoes"}""",
                )

                suspend fun overhead(tool: Pair<String, String>, text: String): Long {
                    fixture.toolCall = tool
                    val before = fixture.toolResultRequests.size
                    controller.sendMessage(text)
                    val result = fixture.toolResultRequests.getOrNull(before)
                    val sent = fixture.toolCallSentAt.getOrNull(before)
                    assertNotNull(result, "${tool.first}: no request carried the tool's result")
                    assertTrue("call_$before" in result.body, "${tool.first}: the follow-up request does not answer call_$before")
                    return (result.atNanos - assertNotNull(sent)) / 1_000_000
                }

                // The same loopback request without the tool loop, so the report shows what the HTTP hop itself
                // costs: from a plain JDK client, and from Kira's own egress client (no Kira logic around it).
                suspend fun arrival(send: suspend () -> Unit): Long {
                    val before = fixture.replyRequests.size
                    val sent = System.nanoTime()
                    send()
                    return (fixture.replyRequests[before].atNanos - sent) / 1_000_000
                }
                val body = """{"model":"fixture-chat","stream":true,"messages":[{"role":"user","content":"ping"}]}"""
                val plain = java.net.http.HttpClient.newBuilder().build()
                val plainRequest = java.net.http.HttpRequest.newBuilder(java.net.URI("${fixture.baseUrl}/chat/completions"))
                    .header("Content-Type", "application/json").POST(java.net.http.HttpRequest.BodyPublishers.ofString(body)).build()
                val egress = rt.broker.client(EgressPurpose.PROVIDER, assertNotNull(Origin.parse(fixture.baseUrl)))
                suspend fun viaPlain() = arrival { plain.send(plainRequest, java.net.http.HttpResponse.BodyHandlers.discarding()) }
                suspend fun viaEgress() = arrival {
                    egress.post("${fixture.baseUrl}/chat/completions") {
                        contentType(ContentType.Application.Json)
                        setBody(body)
                    }.bodyAsText()
                }
                // The tool step's own shape with no Kira logic: read a tool-call response to its end, then send
                // the follow-up at once. Timed like the tool overhead, from the fixture closing the response.
                val followUp = """{"model":"fixture-chat","stream":true,"messages":[{"role":"user","content":"ping"},""" +
                    """{"role":"tool","tool_call_id":"call_x","content":"{}"}]}"""
                suspend fun turnaround(send: suspend (String) -> Unit): Long {
                    fixture.toolCall = "calculator" to """{"expression":"1+1"}"""
                    val before = fixture.toolResultRequests.size
                    send(body)
                    send(followUp)
                    fixture.toolCall = null
                    return (fixture.toolResultRequests[before].atNanos - fixture.toolCallSentAt[before]) / 1_000_000
                }
                suspend fun plainSend(json: String) {
                    plain.send(
                        java.net.http.HttpRequest.newBuilder(java.net.URI("${fixture.baseUrl}/chat/completions"))
                            .header("Content-Type", "application/json").POST(java.net.http.HttpRequest.BodyPublishers.ofString(json)).build(),
                        java.net.http.HttpResponse.BodyHandlers.ofString(),
                    )
                }
                suspend fun egressSend(json: String) {
                    egress.post("${fixture.baseUrl}/chat/completions") {
                        contentType(ContentType.Application.Json)
                        setBody(json)
                    }.bodyAsText()
                }
                repeat(10) { viaPlain(); viaEgress(); turnaround(::plainSend); turnaround(::egressSend) }
                val plainHop = (1..20).map { viaPlain() }
                val egressHop = (1..20).map { viaEgress() }
                val plainTurn = (1..20).map { turnaround(::plainSend) }
                val egressTurn = (1..20).map { turnaround(::egressSend) }

                // Warm-up for each tool: class loading, first statements and the JIT are not what is measured.
                tools.forEach { tool -> repeat(5) { overhead(tool, "Warm-up for ${tool.first}, number $it, write about the river") } }
                // Diagnostic: sample every thread's stack while a tool step is in flight (tool-call response sent,
                // follow-up not yet arrived) to see where that time goes.
                val samples = java.util.concurrent.ConcurrentHashMap<String, Int>()
                val windows = java.util.concurrent.atomic.AtomicInteger()
                val sampling = java.util.concurrent.atomic.AtomicBoolean(true)
                val sampler = Thread {
                    while (sampling.get()) {
                        if (fixture.toolCallSentAt.size > fixture.toolResultRequests.size) {
                            windows.incrementAndGet()
                            Thread.getAllStackTraces().forEach { (t, st) ->
                                if (t == Thread.currentThread() || st.isEmpty()) return@forEach
                                val kira = st.any { it.className.startsWith("dev.kira") }
                                val idle = t.state != Thread.State.RUNNABLE && !kira
                                if (idle) return@forEach
                                fun f(e: StackTraceElement) = "${e.className.substringAfterLast('.')}.${e.methodName}:${e.lineNumber}"
                                val key = "${t.name.replace(Regex("\\d+"), "#")} ${t.state} " + st.take(2).joinToString(" < ", transform = ::f) +
                                    " | " + st.filter { it.className.startsWith("dev.kira") }.take(6).joinToString(" < ", transform = ::f)
                                samples.merge(key, 1, Int::plus)
                            }
                        }
                        Thread.sleep(1)
                    }
                }.apply { isDaemon = true; start() }
                val measured = tools.associate { tool ->
                    tool.first to (1..12).map { overhead(tool, "Use ${tool.first} for this, number $it, please") }
                }
                sampling.set(false)
                sampler.join()
                println("AT-ORCH-06 tool-step stack samples (${windows.get()} sample points):")
                samples.entries.sortedByDescending { it.value }.take(25).forEach { (k, v) -> println("  $v  $k") }
                fixture.toolCall = null

                // Where the step's time goes: the provider adapter alone (from the response closing to its stream
                // finishing) and the journal's two tool-call writes.
                val resolved = assertIs<Outcome.Success<ResolvedRoute>>(rt.routeSelector.select(ModelRole.MAIN)).value
                val port = assertIs<Outcome.Success<InferencePort>>(rt.dialects.requirePort(resolved.account.dialect)).value
                val ping = InferenceRequest(resolved.route, resolved.account, messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("ping")))))
                suspend fun adapterEnd(): Long {
                    fixture.toolCall = "calculator" to """{"expression":"1+1"}"""
                    val before = fixture.toolCallSentAt.size
                    port.stream(ping).collect {}
                    val done = System.nanoTime()
                    fixture.toolCall = null
                    return (done - fixture.toolCallSentAt[before]) / 1_000_000
                }
                // The adapter's own turnaround: stream a tool-call response to its end, then stream the follow-up.
                val pingFollowUp = ping.copy(
                    messages = ping.messages + listOf(
                        InferenceMessage(MessageRole.ASSISTANT, listOf(InferencePart.ToolCall("call_x", "calculator", """{"expression":"1+1"}"""))),
                        InferenceMessage(MessageRole.TOOL, listOf(InferencePart.ToolResult("call_x", "calculator", """{"result":2}"""))),
                    ),
                )
                suspend fun adapterTurnaround(): Long {
                    fixture.toolCall = "calculator" to """{"expression":"1+1"}"""
                    val before = fixture.toolResultRequests.size
                    port.stream(ping).collect {}
                    port.stream(pingFollowUp).collect {}
                    fixture.toolCall = null
                    return (fixture.toolResultRequests[before].atNanos - fixture.toolCallSentAt[before]) / 1_000_000
                }
                repeat(5) { adapterTurnaround() }
                val adapterTurn = (1..20).map { adapterTurnaround() }
                val chat = assertNotNull(controller.ui.value.chat.activeChatId)
                val run = rt.store.runs.forChat(chat).last()
                fun ms(block: () -> Unit): Long = System.nanoTime().let { t -> block(); (System.nanoTime() - t) / 1_000_000 }
                repeat(5) { adapterEnd() }
                val adapter = (1..20).map { adapterEnd() }
                val starts = mutableListOf<Long>()
                val finishes = (1..20).map {
                    lateinit var row: dev.kira.core.database.db.Tool_call
                    starts += ms { row = rt.store.runs.startToolCall(run.id, "calculator", "{}", tainted = false) }
                    ms { rt.store.runs.finishToolCall(row.id, run.space_id, "succeeded", null, 1) }
                }

                // Diagnostic: what a new store connection costs with the key as the driver passes it now (the text
                // x'<hex>' through `pragma key`) and with the driver's hex-key mode, on fresh files.
                val keyHex = (1..32).joinToString("") { "%02x".format(it * 7) }
                fun props(hexMode: Boolean) = java.util.Properties().apply {
                    setProperty("cipher", "sqlcipher"); setProperty("legacy", "4"); setProperty("synchronous", "FULL")
                    if (hexMode) { setProperty("hexkey_mode", "SQLCIPHER"); setProperty("key", keyHex) } else setProperty("key", "x'$keyHex'")
                }
                fun connect(file: java.io.File, hexMode: Boolean) = java.sql.DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}", props(hexMode))
                fun openCost(hexMode: Boolean): List<Long> {
                    val file = java.io.File(dir, "probe-$hexMode.db")
                    connect(file, hexMode).use { c -> c.createStatement().use { it.execute("PRAGMA journal_mode=WAL"); it.execute("CREATE TABLE t(x)"); it.execute("INSERT INTO t VALUES (1)") } }
                    return (1..20).map { ms { connect(file, hexMode).use { c -> c.createStatement().use { it.executeQuery("SELECT x FROM t").use { r -> r.next() } } } } }
                }
                val textKeyOpen = openCost(false)
                val hexKeyOpen = openCost(true)
                val sameKey = runCatching { connect(java.io.File(dir, "probe-false.db"), true).use { c -> c.createStatement().use { it.executeQuery("SELECT x FROM t").use { r -> r.next() } } } }
                println("AT-ORCH-06 store connection open+read (ms): key as text p50 ${textKeyOpen.sorted()[10]} max ${textKeyOpen.max()}; hex-key mode p50 ${hexKeyOpen.sorted()[10]} max ${hexKeyOpen.max()}; text-keyed file opens in hex-key mode: ${sameKey.getOrNull() ?: sameKey.exceptionOrNull()}")

                val calls = measured.values.flatten().sorted()
                val callRows = rt.store.runs.forChat(assertNotNull(controller.ui.value.chat.activeChatId)).flatMap { rt.store.runs.toolCalls(it.id) }
                assertTrue(callRows.count { it.status == "succeeded" } >= calls.size, "every measured call succeeded in the journal")
                fun p(values: List<Long>, q: Int) = values.sorted()[((q / 100.0) * values.size).toInt().coerceAtMost(values.size - 1)]
                val summary = "AT-ORCH-06 local tool invocation overhead (ms, ${calls.size} calls): p50 ${p(calls, 50)} p95 ${p(calls, 95)} max ${calls.last()}; " +
                    measured.entries.joinToString("; ") { (name, v) -> "$name p50 ${p(v, 50)} p95 ${p(v, 95)} max ${v.max()}" } +
                    ". Loopback request alone: plain JDK client p50 ${p(plainHop, 50)} p95 ${p(plainHop, 95)}; Kira's egress client p50 ${p(egressHop, 50)} p95 ${p(egressHop, 95)}. Tool-call response then follow-up, no Kira logic: plain client p50 ${p(plainTurn, 50)} p95 ${p(plainTurn, 95)}; Kira's egress client p50 ${p(egressTurn, 50)} p95 ${p(egressTurn, 95)}. Adapter stream end after the response closes p50 ${p(adapter, 50)} p95 ${p(adapter, 95)}; adapter turnaround (two streamed requests, no orchestrator) p50 ${p(adapterTurn, 50)} p95 ${p(adapterTurn, 95)}; journal startToolCall p50 ${p(starts, 50)} p95 ${p(starts, 95)}, finishToolCall p50 ${p(finishes, 50)} p95 ${p(finishes, 95)}"
                println(summary)
                assertTrue(p(calls, 95) <= 50, "local tool overhead p95 > 50 ms. $summary")
            }
        } finally {
            scope.cancel()
        }
    }

    /**
     * T-R1-CORE-03: UI-observed token latency ≤ 50 ms at p95 after the provider's bytes arrive, timed from the fixture
     * flushing each chunk to the chat state first showing it. The store checkpoints every 1.5 s, so this holds only
     * because the chat shows live text.
     */
    @Test fun streamedTextReachesTheChatAsItArrives() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            withTimeout(120_000) {
                val dir = Files.createTempDirectory("kira-ui-token-latency").toFile().apply { deleteOnExit() }
                val controller = KiraAppController(isolatedKira(testPlatform(dir, InMemorySecretStore())).koin, scope)
                assertNotNull(controller.start())
                assertTrue(controller.configureModel(ModelSetupInput(ModelProvider.COMPATIBLE, fixture.baseUrl, "", "fixture-chat", "")))
                val seen = ConcurrentHashMap<String, Long>()
                val watcher = scope.launch {
                    controller.ui.collect { ui ->
                        ui.chat.messages.lastOrNull { !it.isUser }?.text?.let { seen.putIfAbsent(it, System.nanoTime()) }
                    }
                }
                val latencies = mutableListOf<Long>()
                repeat(TURNS + 1) { turn ->
                    val chunks = (0 until CHUNKS).map { "t${turn}w$it " }
                    fixture.replyChunks = chunks
                    fixture.chunkSentAt.clear()
                    controller.sendMessageAsync("Write a short line about the river, number $turn")
                    val full = chunks.joinToString("").trimEnd()
                    controller.ui.first { ui -> !ui.chat.streaming && ui.chat.messages.lastOrNull { !it.isUser }?.text?.trimEnd() == full }
                    val sent = fixture.chunkSentAt.toList()
                    assertEquals(CHUNKS, sent.size)
                    // The first turn loads classes and opens connections; it is not what is measured.
                    if (turn == 0) return@repeat
                    chunks.indices.forEach { i ->
                        val prefix = chunks.take(i + 1).joinToString("").trimEnd()
                        val shownAt = seen.filterKeys { it.startsWith(prefix) }.values.minOrNull()
                        latencies += (assertNotNull(shownAt, "chunk $i of turn $turn never showed") - sent[i]) / 1_000_000
                    }
                }
                watcher.cancel()
                fixture.replyChunks = null
                val sorted = latencies.sorted()
                val p95 = sorted[((sorted.size * 95) / 100).coerceAtMost(sorted.size - 1)]
                val summary = "T-R1-CORE-03 UI-observed token latency (ms, ${sorted.size} chunks): " +
                    "p50 ${sorted[sorted.size / 2]} p95 $p95 max ${sorted.last()}"
                println(summary)
                assertTrue(p95 <= 50, "UI token latency p95 > 50 ms. $summary")
            }
        } finally {
            scope.cancel()
        }
    }

    private companion object {
        const val TURNS = 4
        const val CHUNKS = 8
    }
}
