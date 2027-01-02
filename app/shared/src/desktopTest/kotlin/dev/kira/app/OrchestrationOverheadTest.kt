package dev.kira.app

import dev.kira.app.PlannerFixture.Companion.FAST_PLAN
import dev.kira.app.PlannerFixture.Companion.PLANNER_DELAY_MS
import dev.kira.app.di.isolatedKira
import dev.kira.core.model.SpaceId
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.memory.MemoryType
import dev.kira.domain.orchestrator.ContextPlanner
import dev.kira.domain.orchestrator.PlannerFallbackReason
import dev.kira.domain.orchestrator.RouteTier
import dev.kira.ui.settings.ModelProvider
import dev.kira.ui.settings.ModelSetupInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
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

                suspend fun overhead(text: String): Long {
                    val before = fixture.replyRequests.size
                    val sent = System.nanoTime()
                    controller.sendMessage(text)
                    return (fixture.replyRequests[before].atNanos - sent) / 1_000_000
                }

                // Warm-up: first connections, class loading, the first database pages and the JIT are not what is
                // measured. Both paths are warmed: memory search measured first and cold took 162 ms at p50 on CI while
                // the same search after it took 91 ms.
                // Plain requests in a space with no memories need no planner. In a space with memories T1 sees every turn
                // but short small talk, so these are measured before any memory is saved.
                repeat(10) { overhead("Write a short line about the sea, number $it") }
                val plain = (1..20).map { overhead("Write a short line about autumn leaves, number $it") }
                assertTrue(rt.turnRouter.recentRoutes().takeLast(20).all { it.tier == RouteTier.DETERMINISTIC })

                repeat(40) { i ->
                    rt.memoryService.saveExplicit(shared, MemoryType.CONTEXT, "user", "note $i", "Lisbon note $i", "Lisbon trip note number $i about Alfama")
                }
                fixture.plannerDelayMs = 0
                fixture.plan = FAST_PLAN
                repeat(10) { overhead("My Lisbon trip notes about Alfama, warm-up $it, are useful to me.") }
                val planned = (1..10).map { overhead("Remind me, what did I note about Alfama, item $it?") }
                assertTrue(rt.turnRouter.recentRoutes().takeLast(10).all { it.tier == RouteTier.PLANNED })

                fixture.plannerDelayMs = PLANNER_DELAY_MS
                val misses = ContextPlanner.SLOW_ROUTE_TIMEOUTS
                val missed = (1..misses).map { overhead("Remind me, what else did I note about Lisbon, item $it?") }
                // A paused route searches memory with T0's query and calls no planner: Kira's memory search alone.
                val searched = (1..5).map { overhead("Remind me, did I note anything about trams, item $it?") }
                val reasons = rt.turnRouter.recentRoutes().takeLast(misses + 5).map { it.fallbackReason }
                assertEquals(List(misses) { PlannerFallbackReason.TIMEOUT } + List(5) { PlannerFallbackReason.SLOW_ROUTE }, reasons)

                fun p(values: List<Long>, q: Int) = values.sorted()[((q / 100.0) * values.size).toInt().coerceAtMost(values.size - 1)]
                val summary =
                    "AT-ORCH-06 Kira-added latency before the provider request (ms): " +
                        "no planner p50 ${p(plain, 50)} p95 ${p(plain, 95)} max ${plain.max()}; " +
                        "memory search without planner p50 ${p(searched, 50)} p95 ${p(searched, 95)} max ${searched.max()}; " +
                        "planner answering at once p50 ${p(planned, 50)} p95 ${p(planned, 95)} max ${planned.max()}; " +
                        "planner past its budget $missed; route paused after $misses misses (the memory-search turns above)"
                println(summary)
                assertTrue(p(plain, 50) <= 150, "no-planner p50 > 150 ms. $summary")
                assertTrue(p(planned, 50) <= 600, "planner p50 > 600 ms. $summary")
                // A planner past its budget adds the budget and no more to a turn that searches memory anyway;
                // a paused route adds nothing beyond its memory search.
                missed.forEach { assertTrue(it < ContextPlanner.DEFAULT_BUDGET_MILLIS + p(searched, 95) + 100, "missed-budget turn took $it ms. $summary") }
                assertTrue(p(searched, 50) <= 150, "memory-search p50 > 150 ms. $summary")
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

                // Warm-up for each tool: class loading, first statements and the JIT are not what is measured.
                tools.forEach { tool -> repeat(5) { overhead(tool, "Warm-up for ${tool.first}, number $it, write about the river") } }
                // Which calls were slow, in order, and how much of the measurement the JVM spent collecting garbage:
                // two runs went over (p95 48 and 64 ms) with slow calls of several tools at once (#182).
                fun gc() = ManagementFactory.getGarbageCollectorMXBeans().sumOf { it.collectionCount.coerceAtLeast(0) } to
                    ManagementFactory.getGarbageCollectorMXBeans().sumOf { it.collectionTime.coerceAtLeast(0) }
                val gcBefore = gc()
                var order = 0
                val slow = mutableListOf<String>()
                val checkpoints = mutableListOf<Int>()
                val measured = tools.associate { tool ->
                    tool.first to (1..12).map {
                        // The write-ahead log's checkpoint sequence (header bytes 12–15, big-endian) changes when the
                        // log restarts after a checkpoint; its size does not shrink, since SQLite reuses the file (#182).
                        fun walSeq(): Long = dir.walk().firstOrNull { f -> f.isFile && f.name.endsWith("-wal") && f.length() >= 32 }
                            ?.let { f -> f.inputStream().use { input -> val h = input.readNBytes(16); ((h[12].toLong() and 0xff) shl 24) or ((h[13].toLong() and 0xff) shl 16) or ((h[14].toLong() and 0xff) shl 8) or (h[15].toLong() and 0xff) } } ?: -1
                        fun walKib() = dir.walk().filter { f -> f.isFile && f.name.endsWith("-wal") }.sumOf { f -> f.length() } / 1024
                        val seqBefore = walSeq()
                        val ms = overhead(tool, "Use ${tool.first} for this, number $it, please")
                        val seqAfter = walSeq()
                        order++
                        if (seqAfter != seqBefore) checkpoints += order
                        if (ms > 20) slow += "#$order ${tool.first} $ms (WAL seq $seqBefore→$seqAfter, ${walKib()} KiB)"
                        ms
                    }
                }
                val gcAfter = gc()
                val jvm = "slow calls (>20 ms) ${slow.ifEmpty { listOf("none") }}; GC during measurement " +
                    "${gcAfter.first - gcBefore.first} collections, ${gcAfter.second - gcBefore.second} ms; WAL restarted during calls ${checkpoints.ifEmpty { listOf("none") }}"
                fixture.toolCall = null

                val calls = measured.values.flatten().sorted()
                val callRows = rt.store.runs.forChat(assertNotNull(controller.ui.value.chat.activeChatId)).flatMap { rt.store.runs.toolCalls(it.id) }
                assertTrue(callRows.count { it.status == "succeeded" } >= calls.size, "every measured call succeeded in the journal")
                fun p(values: List<Long>, q: Int) = values.sorted()[((q / 100.0) * values.size).toInt().coerceAtMost(values.size - 1)]
                val summary = "AT-ORCH-06 local tool invocation overhead (ms, ${calls.size} calls): p50 ${p(calls, 50)} p95 ${p(calls, 95)} max ${calls.last()}; " +
                    measured.entries.joinToString("; ") { (name, v) -> "$name p50 ${p(v, 50)} p95 ${p(v, 95)} max ${v.max()}" } + "; " + jvm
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
                val overlayWatcher = scope.launch {
                    controller.liveStreamingOverlay.collect { overlay ->
                        if (overlay.active) {
                            overlay.text?.let { seen.putIfAbsent(it, System.nanoTime()) }
                        }
                    }
                }
                val uiWatcher = scope.launch {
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
                overlayWatcher.cancel()
                uiWatcher.cancel()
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
