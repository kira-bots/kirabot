package dev.kira.app

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.kira.app.di.isolatedKira
import dev.kira.core.model.MemoryScope
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.conversations.ConversationEngine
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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The T1 planner's latency budget in the running app (AT-ORCH-06, T-R1-ORCH-02). The fixture planner answers only
 * after [PLANNER_DELAY_MS], far past the 600 ms budget: the turn must go on with T0's plan, search memory within its
 * own space only, tell the model the search was limited, and offer no tools beyond T0's. A turn that needs no
 * planning must not call it at all.
 */
class BoundedPlannerFlowTest {
    private class Request(val atNanos: Long, val body: String)

    private class Fixture {
        val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val plannerRequests: MutableList<Request> = Collections.synchronizedList(mutableListOf())
        val replyRequests: MutableList<Request> = Collections.synchronizedList(mutableListOf())

        /** How long the fixture planner takes to answer. */
        @Volatile var plannerDelayMs: Long = PLANNER_DELAY_MS

        /** The plan the fixture planner answers with. */
        @Volatile var plan: String = LATE_PLAN

        init {
            server.createContext("/v1/models") { it.json("""{"object":"list","data":[{"id":"fixture-chat","object":"model"}]}""") }
            server.createContext("/v1/chat/completions") { exchange ->
                val body = exchange.requestBody.readBytes().decodeToString()
                val now = System.nanoTime()
                val planner = "response_format" in body && "memory_extraction" !in body
                if (planner) {
                    plannerRequests += Request(now, body)
                    // By default far past the budget; a plan that arrived would retrieve the isolated space's memory word.
                    if (plannerDelayMs > 0) Thread.sleep(plannerDelayMs)
                } else if ("memory_extraction" !in body) {
                    replyRequests += Request(now, body)
                }
                runCatching {
                    exchange.responseHeaders.add("Content-Type", "text/event-stream")
                    exchange.sendResponseHeaders(200, 0)
                    exchange.responseBody.use { out ->
                        fun event(json: String) = out.write("data: $json\n\n".encodeToByteArray())
                        val text = when {
                            planner -> plan
                            "memory_extraction" in body -> """{\"candidates\":[]}"""
                            else -> "Noted."
                        }
                        event("""{"choices":[{"index":0,"delta":{"content":"$text"}}]}""")
                        event("""{"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}""")
                        event("[DONE]")
                    }
                }
            }
            server.executor = Executors.newCachedThreadPool()
            server.start()
        }

        val baseUrl get() = "http://127.0.0.1:${server.address.port}/v1"

        private fun HttpExchange.json(json: String) {
            val bytes = json.encodeToByteArray()
            responseHeaders.add("Content-Type", "application/json")
            sendResponseHeaders(200, bytes.size.toLong())
            responseBody.use { it.write(bytes) }
        }
    }

    private val fixture = Fixture()

    @AfterTest fun stop() = fixture.server.stop(0)

    @Test fun aSlowPlannerIsCutAtItsBudgetAndTheTurnKeepsItsSpaceAndToolBoundaries() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            withTimeout(90_000) {
                val dir = Files.createTempDirectory("kira-bounded-planner").toFile().apply { deleteOnExit() }
                val controller = KiraAppController(isolatedKira(testPlatform(dir, InMemorySecretStore())).koin, scope)
                val rt = assertNotNull(controller.start())
                assertTrue(controller.configureModel(ModelSetupInput(ModelProvider.COMPATIBLE, fixture.baseUrl, "", "fixture-chat", "")))

                // A personal memory the shared space can read, and an isolated space's memory it must never see.
                val shared = SpaceId(rt.store.spaces.list().first().id)
                val clinic = SpaceId(rt.store.spaces.create("Clinic", MemoryScope.ISOLATED.wire).id)
                assertIs<Outcome.Success<*>>(
                    rt.memoryService.saveExplicit(shared, MemoryType.CONTEXT, "user", "booking", "Alfama apartment", "Booked an apartment in Alfama for March"),
                )
                assertIs<Outcome.Success<*>>(
                    rt.memoryService.saveExplicit(clinic, MemoryType.CONTEXT, "user", "visit", "Alfama clinic", "Alfama clinic visit with Dr Haddad"),
                )

                // 1. A recall question needs T1; T1 does not answer in time.
                controller.sendMessage("Remind me, what did I book in Alfama?")
                val planner = fixture.plannerRequests.single()
                val reply = fixture.replyRequests.single()
                val waitedMs = (reply.atNanos - planner.atNanos) / 1_000_000
                assertTrue(waitedMs < PLANNER_DELAY_MS, "the reply went out after $waitedMs ms, before the planner answered")
                val route = rt.turnRouter.recentRoutes().last()
                assertEquals(RouteTier.PLANNER_FALLBACK, route.tier)
                assertEquals(PlannerFallbackReason.TIMEOUT, route.fallbackReason)
                val plannerMs = assertNotNull(route.plannerMillis)
                assertTrue(plannerMs >= ContextPlanner.DEFAULT_BUDGET_MILLIS - 50, "T1 had its whole budget ($plannerMs ms)")
                assertTrue(plannerMs < PLANNER_DELAY_MS, "T1 was cut at its budget, not at the planner's answer ($plannerMs ms)")

                // T0's plan searched memory with the user's words, within the space only, and said the search was limited.
                assertTrue("Booked an apartment in Alfama for March" in reply.body, "the space's own memory was retrieved")
                assertFalse("Dr Haddad" in reply.body, "an isolated space's memory never crosses over")
                assertTrue(ConversationEngine.LIMITED_MEMORY_SEARCH_NOTE.lines().last().take(40) in reply.body)
                // No machines are paired, so no T3 tool is offered whatever the planner might have said.
                assertFalse("t3_" in reply.body, "the fallback offers no tools beyond T0's plan and what is paired")

                // 2. A recall question nothing in memory answers: the model is told not to guess.
                controller.sendMessage("Did I ever mention my sister's name?")
                assertEquals(2, fixture.plannerRequests.size)
                assertTrue(ConversationEngine.NO_MEMORY_MATCHED_NOTE.lines().last().take(40) in fixture.replyRequests[1].body)
                assertFalse("Dr Haddad" in fixture.replyRequests[1].body)

                // 3. A plain request needs no planning: no planner call, no memory note, T0's route.
                controller.sendMessage("Write a short haiku about autumn leaves falling in the park")
                assertEquals(2, fixture.plannerRequests.size, "no planner call for a plain request")
                assertEquals(RouteTier.DETERMINISTIC, rt.turnRouter.recentRoutes().last().tier)
                assertFalse("## Memory Note" in fixture.replyRequests[2].body)
            }
        } finally {
            scope.cancel()
        }
    }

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

                // Warm-up: first connections, class loading and the first database pages are not what is measured.
                repeat(10) { overhead("Write a short line about the sea, number $it") }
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

    private companion object {
        const val PLANNER_DELAY_MS = 3_000L
        const val LATE_PLAN =
            """{\"retrieveMemory\":true,\"memoryQueries\":[\"Haddad clinic\"],\"t3Machines\":[\"*\"],\"enableCalendar\":true}"""
        const val FAST_PLAN =
            """{\"retrieveMemory\":true,\"memoryQueries\":[\"Lisbon Alfama\"],\"t3Machines\":[],\"enableCalendar\":false}"""
    }
}
