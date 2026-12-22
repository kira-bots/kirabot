package dev.kira.app

import dev.kira.app.PlannerFixture.Companion.PLANNER_DELAY_MS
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
import java.nio.file.Files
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
 * planning (short small talk) must not call it at all.
 */
class BoundedPlannerFlowTest {
    private val fixture = PlannerFixture()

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
                // T1 sends hedged identical calls (ContextPlanner.hedgeFor); the turn waits for none past the budget.
                val hedge = ContextPlanner.hedgeFor("fixture-chat")
                assertEquals(hedge, fixture.plannerRequests.size)
                val planner = fixture.plannerRequests.minBy { it.atNanos }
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
                assertFalse("\"name\":\"t3_" in reply.body, "the fallback offers no tools beyond T0's plan and what is paired")

                // 2. A recall question nothing in memory answers: the model is told not to guess. The planner only missed
                // its budget, so its route is asked once to rewrite the question (Arabic memory option 2, hard cases);
                // that call is bounded too, and the reply does not wait for the slow planner's answer.
                controller.sendMessage("Did I ever mention my sister's name?")
                assertEquals(2 * hedge + 1, fixture.plannerRequests.size, "the T1 calls and one rewrite")
                val rewrite = fixture.plannerRequests.maxBy { it.atNanos }
                assertTrue("keyword queries" in rewrite.body, "the last planner-route call is the rewrite")
                val rewriteWaitMs = (fixture.replyRequests[1].atNanos - rewrite.atNanos) / 1_000_000
                assertTrue(rewriteWaitMs < PLANNER_DELAY_MS, "the reply went out after $rewriteWaitMs ms, at the rewrite's bound, not the planner's answer")
                assertTrue(ConversationEngine.NO_MEMORY_MATCHED_NOTE.lines().last().take(40) in fixture.replyRequests[1].body)
                assertFalse("Dr Haddad" in fixture.replyRequests[1].body)

                // 3. In a space with memories T1 also sees plain requests (planner-bench 46794046103: T0 alone missed
                // every Arabic and Egyptian Arabic memory need). Past its budget, the turn keeps T0's plan, which
                // searches nothing here, so no memory note is added either.
                controller.sendMessage("Write a short haiku about autumn leaves falling in the park")
                assertEquals(3 * hedge + 1, fixture.plannerRequests.size)
                assertEquals(PlannerFallbackReason.TIMEOUT, rt.turnRouter.recentRoutes().last().fallbackReason)
                assertFalse("## Memory Note" in fixture.replyRequests[2].body)

                // 4. Short small talk needs no planning: no planner call, no memory note, T0's route.
                controller.sendMessage("thanks!")
                assertEquals(3 * hedge + 1, fixture.plannerRequests.size, "no planner call for small talk")
                assertEquals(RouteTier.DETERMINISTIC, rt.turnRouter.recentRoutes().last().tier)
                assertFalse("## Memory Note" in fixture.replyRequests[3].body)
            }
        } finally {
            scope.cancel()
        }
    }
}
