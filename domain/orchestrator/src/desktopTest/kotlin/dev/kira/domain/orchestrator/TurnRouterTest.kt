package dev.kira.domain.orchestrator

import dev.kira.core.common.KiraClock
import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.model.ChatId
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.providers.AccountRepository
import dev.kira.domain.providers.AuthKind
import dev.kira.domain.providers.CatalogService
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.DialectRegistry
import dev.kira.domain.providers.EmbedRequest
import dev.kira.domain.providers.InferenceEvent
import dev.kira.domain.providers.InferencePort
import dev.kira.domain.providers.InferenceRequest
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.ProviderAccount
import dev.kira.domain.providers.RemoteModel
import dev.kira.domain.providers.RouteRepository
import dev.kira.domain.providers.RouteSelector
import dev.kira.domain.providers.StopReason
import dev.kira.domain.providers.StrictJsonSchema
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Each turn's retrieval and tools come from one T0/T1 decision (T-R1-ORCH-02, AT-ORCH-01, memory plan §5–6).
 * Before this the app offered every turn only the base and memory tools, whatever was paired or enabled.
 */
class TurnRouterTest {
    private val space = SpaceId("s1")
    private val chat = ChatId("c1")

    private class PlannerPort(private val reply: List<InferenceEvent>, var delayMillis: Long = 0) : InferencePort {
        override val dialect = Dialect.OPENAI_RESPONSES
        var calls = 0
        override suspend fun listModels(account: ProviderAccount) = Outcome.Success(emptyList<RemoteModel>())
        override fun stream(request: InferenceRequest): Flow<InferenceEvent> = flow {
            calls++
            if (delayMillis > 0) delay(delayMillis)
            reply.forEach { emit(it) }
        }
        override suspend fun embed(request: EmbedRequest) = Outcome.Failure(KiraError.Policy("unused"))
    }

    /** A planner on a Fast route whose every call answers [reply]. */
    private fun withPlanner(
        reply: List<InferenceEvent>,
        delayMillis: Long = 0,
        block: suspend TestScope.(ContextPlanner, PlannerPort) -> Unit,
    ) = runTest {
        val dir = Files.createTempDirectory("kira-turn-router").toFile()
        val secrets = InMemorySecretStore()
        val store = (KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "0.1.0-test").open() as StoreOpenResult.Opened).store
        try {
            val accounts = AccountRepository(store, secrets)
            val routes = RouteRepository(store)
            val account = (accounts.addAccount("OpenAI", Dialect.OPENAI_RESPONSES, AuthKind.API_KEY, "https://api.openai.com/v1", "sk-1") as Outcome.Success).value
            routes.addRoute(account.id, "gpt-4.1-mini", "Fast", ModelRole.FAST)
            val port = PlannerPort(reply, delayMillis)
            val selector = RouteSelector(accounts, routes, CatalogService(pinnedPublicKey = null, clock = KiraClock.System))
            // One call per planning, so call counts read as planner decisions; hedging has its own tests
            // (PlannerHedgeAndModelTest).
            block(ContextPlanner(selector, DialectRegistry(listOf(port)), hedge = 1), port)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    private fun plannerAnswer(json: String) = listOf(InferenceEvent.TextDelta(json), InferenceEvent.Completed(StopReason.END_TURN))

    @Test fun thePlannerSchemaIsSentStrict() {
        assertTrue(StrictJsonSchema.accepts(ContextPlanner.PLANNER_SCHEMA))
    }

    @Test fun smallTalkRetrievesNothingCallsNoPlannerAndOffersTheBaseTools() = withPlanner(plannerAnswer("{}")) { planner, port ->
        val router = TurnRouter(planner = planner)

        assertFalse(router.decide(space, chat, "hi there!").memory)
        assertEquals(setOf(ToolScope.BASE, ToolScope.MEMORY, ToolScope.CALENDAR, ToolScope.WEB), router.scopesFor(space, chat, "hi there!"))
        assertEquals(0, port.calls, "small talk skips the planner (AT-ORCH-01)")
    }

    @Test fun thePlannersPlanDecidesRetrievalAndToolsWithOneCall() = withPlanner(
        plannerAnswer(
            """{"retrieveMemory":true,"retrieveHistory":false,"memoryQueries":["coffee order"],"historyQueries":[],""" +
                """"t3Machines":[],"mcpServers":[],"enableWeb":false,"enableCalendar":true}""",
        ),
    ) { planner, port ->
        val router = TurnRouter(planner = planner)
        val text = "Could you book a coffee with Sara sometime around my usual order and slot?"

        val decision = router.decide(space, chat, text)
        assertTrue(decision.memory)
        // T1's keyword query first, then T0's raw-text query: T1 widens retrieval and never drops T0's signal.
        assertEquals(listOf("coffee order", text), decision.queries)
        assertFalse(decision.contextLimited)
        assertTrue(ToolScope.CALENDAR in router.scopesFor(space, chat, text))
        assertEquals(1, port.calls, "the orchestrator reuses the plan the engine asked for")
    }

    @Test fun aFailedPlannerFallsBackToTheHeuristicPlan() = withPlanner(
        listOf(InferenceEvent.Failed(KiraError.Network("offline"))),
    ) { planner, port ->
        val router = TurnRouter(planner = planner)
        val text = "What did I tell you about my favourite coffee drink last time we spoke?"

        val decision = router.decide(space, chat, text)
        assertEquals(1, port.calls)
        assertTrue(decision.memory, "a personal question still retrieves memories")
        assertEquals(listOf(text), decision.queries)
        assertTrue(decision.contextLimited, "the model is told memory was searched with the user's words only")
    }

    // Memory eval (dev 47554089773, final2 47555624041): every chat-path question that searched no memory was one T1 was
    // asked about in a space with memories and did not answer; T0 alone leaves "how do I …" questions to T1.
    @Test fun aQuestionWhosePlannerDidNotAnswerStillSearchesAFullSpaceWithItsOwnWords() = withPlanner(
        listOf(InferenceEvent.Failed(KiraError.Network("offline"))),
    ) { planner, _ ->
        var memories = true
        val router = TurnRouter(planner = planner, hasMemories = { memories })

        val asked = router.decide(space, chat, "How do I get to work?")
        assertTrue(asked.memory, "a question is searched with its own words")
        assertTrue(asked.contextLimited, "the model is told the search was limited")
        assertFalse(asked.rewriteAllowed, "a search T0 did not ask for never triggers the rewrite")

        assertFalse(router.decide(space, chat, "Write a short poem about the sea and the harbour lights").memory, "not a question")

        memories = false
        assertFalse(router.decide(space, chat, "How do I get to work?").memory, "a space with no memory has nothing to search")
    }

    @Test fun fallbackMemoryPrefetchRunsOnlyWhenT0ExpectsMemoryAndT1WillRun() = withPlanner(
        plannerAnswer("""{"retrieveMemory":true,"memoryQueries":["diet"],"t3Machines":[],"enableCalendar":false}"""),
    ) { planner, _ ->
        var enabled = true
        var memories = true
        val router = TurnRouter(planner = planner, plannerEnabled = { enabled }, hasMemories = { memories })

        assertTrue(router.shouldPrefetchFallbackMemory(space, "What is my diet?"))
        assertFalse(router.shouldPrefetchFallbackMemory(space, "thanks!"), "small talk never prefetches")
        assertFalse(router.shouldPrefetchFallbackMemory(space, "What is the capital of France?"), "general question never prefetches")

        enabled = false
        assertFalse(router.shouldPrefetchFallbackMemory(space, "What is my diet?"), "disabled planner needs no prefetch")
        enabled = true
        memories = false
        assertFalse(router.shouldPrefetchFallbackMemory(space, "What is my diet?"), "empty space needs no prefetch")
    }

    @Test fun aSlowPlannerIsCutAtItsBudgetAndTheTurnKeepsT0sPlan() = withPlanner(
        plannerAnswer("""{"retrieveMemory":false,"memoryQueries":[],"t3Machines":[],"enableCalendar":false}"""),
        delayMillis = 5_000,
    ) { planner, port ->
        val router = TurnRouter(planner = planner, hasT3Machines = { true })
        val text = "Do I follow any particular diet?"
        val started = testScheduler.currentTime

        val decision = router.decide(space, chat, text)
        assertEquals(ContextPlanner.DEFAULT_BUDGET_MILLIS, testScheduler.currentTime - started, "T1 got exactly its budget")
        assertEquals(1, port.calls)
        assertTrue(decision.memory)
        assertEquals(listOf(text), decision.queries)
        assertTrue(decision.contextLimited)
        val route = router.recentRoutes().last()
        assertEquals(RouteTier.PLANNER_FALLBACK, route.tier)
        assertEquals(PlannerFallbackReason.TIMEOUT, route.fallbackReason)
        // Tier-1 Core stays cache-stable without loading heavy Tier-2 T3 schemas on an unrelated diet question.
        assertEquals(setOf(ToolScope.BASE, ToolScope.MEMORY, ToolScope.CALENDAR, ToolScope.WEB), router.scopesFor(space, chat, text))
        assertEquals(1, port.calls, "the orchestrator reuses the timed-out turn's plan")
    }

    @Test fun aRouteThatKeepsMissingTheBudgetIsPausedThenTriedAgain() = withPlanner(
        plannerAnswer("""{"retrieveMemory":true,"memoryQueries":["diet"],"t3Machines":[],"enableCalendar":false}"""),
        delayMillis = 5_000,
    ) { planner, port ->
        val router = TurnRouter(planner = planner)
        val policy = port.decisionProfile.slowRoutePolicy
        val misses = policy.timeouts
        val questions = (1..misses + policy.skips + 1).map { "Do I remember question number $it?" }
        // Enough misses among the route's recent calls pause T1 on it.
        questions.take(misses).forEach { router.decide(space, chat, it) }
        assertEquals(misses, port.calls)
        // The next [policy.skips] eligible turns keep T0's plan at once: no call, no wait, a limited-search note.
        repeat(policy.skips) { i ->
            val started = testScheduler.currentTime
            val decision = router.decide(space, chat, questions[misses + i])
            assertEquals(0, testScheduler.currentTime - started, "a paused route adds no wait")
            assertTrue(decision.memory)
            assertTrue(decision.contextLimited)
            assertEquals(PlannerFallbackReason.SLOW_ROUTE, router.recentRoutes().last().fallbackReason)
        }
        assertEquals(misses, port.calls)
        // Then T1 is tried again; once it answers in time it plans normally.
        port.delayMillis = 100
        val recovered = router.decide(space, chat, questions.last())
        assertEquals(misses + 1, port.calls)
        assertEquals(RouteTier.PLANNED, router.recentRoutes().last().tier)
        assertEquals(listOf("diet", questions.last()), recovered.queries)
        assertFalse(recovered.contextLimited)
        // A different topic (the topic cache would answer the same words again without T1).
        router.decide(space, chat, "Did I tell you which tram line I take to work?")
        assertEquals(misses + 2, port.calls, "a success clears the misses")
    }

    // A planner model that misses the budget now and then (two-call gpt-5.4-mini: 75% within 600 ms on the held-out
    // set) keeps being asked: occasional misses, even two in a row, do not pause it.
    @Test fun occasionalBudgetMissesDoNotPauseTheRoute() = withPlanner(
        plannerAnswer("""{"retrieveMemory":true,"memoryQueries":["diet"],"t3Machines":[],"enableCalendar":false}"""),
        delayMillis = 5_000,
    ) { planner, port ->
        val router = TurnRouter(planner = planner)
        val slow = listOf(true, true, false, true, false, false, true, true, false, true)
        // A topic word per turn: the topic cache keys on words over three letters, so "number $i" alone would let a
        // later turn reuse an earlier plan without asking T1.
        val topics = listOf("diet", "coffee", "sister", "garden", "dentist", "books", "music", "travel", "running", "cooking")
        slow.forEachIndexed { i, miss ->
            port.delayMillis = if (miss) 5_000 else 100
            router.decide(space, chat, "What did I say about ${topics[i]}?")
        }
        assertEquals(slow.size, port.calls, "every turn asked T1")
        assertTrue(router.recentRoutes().none { it.fallbackReason == PlannerFallbackReason.SLOW_ROUTE })
    }

    @Test fun plainRequestsAndStatementsSkipThePlanner() = withPlanner(plannerAnswer("{}")) { planner, port ->
        val router = TurnRouter(planner = planner)

        // Plain requests, however long, carry no personal or tool signal.
        router.decide(space, chat, "We like food, history and walking. We don't like crowded tourist traps. What areas should we stay in?")
        router.decide(space, chat, "Write a short haiku about autumn leaves falling in the park")
        // A statement that mentions "my" retrieves with T0's query and needs no planning.
        val statement = router.decide(space, chat, "My partner has a mild nut allergy, so keep that in mind.")
        assertTrue(statement.memory)
        assertEquals(0, port.calls, "none of these is worth T1's latency")
        assertTrue(router.recentRoutes().all { it.tier == RouteTier.DETERMINISTIC })

        // A recall question is: its words are a poor keyword query for the stored memory.
        router.decide(space, chat, "Do I follow any particular diet?")
        assertEquals(1, port.calls)
    }

    @Test fun aSpaceWithMemoriesSendsEveryTurnButSmallTalkToThePlanner() = withPlanner(
        plannerAnswer("""{"retrieveMemory":true,"memoryQueries":["diet food"],"t3Machines":[],"enableCalendar":false}"""),
    ) { planner, port ->
        val withMemories = TurnRouter(planner = planner, hasMemories = { true })

        // A request T0 has no keyword for: T1 still sees it, and its query finds the memory T0's words would miss.
        val text = "اقترح عليا غدا يناسبني النهارده"
        val decision = withMemories.decide(space, chat, text)
        assertEquals(1, port.calls)
        assertTrue(decision.memory)
        assertEquals("diet food", decision.queries.first(), "T1's keyword query comes first")
        assertEquals(RouteTier.PLANNED, withMemories.recentRoutes().last().tier)
        assertFalse(withMemories.recentRoutes().last().plannerRequired)

        withMemories.decide(space, chat, "hi there!")
        assertEquals(1, port.calls, "short small talk still skips T1")

        // Without memories to find, the same request keeps T0's plan with no call.
        TurnRouter(planner = planner, hasMemories = { false }).decide(space, chat, "Write a short haiku about autumn leaves falling in the park")
        assertEquals(1, port.calls)
    }

    @Test fun aMissedBudgetOnATurnT0DidNotSendToT1IsNotALimitedSearch() = withPlanner(
        plannerAnswer("""{"retrieveMemory":true,"memoryQueries":["diet"],"t3Machines":[],"enableCalendar":false}"""),
        delayMillis = 5_000,
    ) { planner, port ->
        val router = TurnRouter(planner = planner, hasMemories = { true })
        val decision = router.decide(space, chat, "Write a short haiku about autumn leaves falling in the park")
        assertEquals(1, port.calls)
        assertEquals(PlannerFallbackReason.TIMEOUT, router.recentRoutes().last().fallbackReason)
        assertFalse(decision.memory, "T0's plan: no memory search for a plain request")
        assertFalse(decision.contextLimited, "T0 did not need T1 here, so nothing is missing from its plan")
    }

    @Test fun aPlanThatDropsT0sSignalsIsWidenedBackToThem() = withPlanner(
        plannerAnswer("""{"retrieveMemory":false,"memoryQueries":[],"t3Machines":[],"enableCalendar":false}"""),
    ) { planner, _ ->
        val router = TurnRouter(planner = planner, hasT3Machines = { true })
        val text = "Which agent threads did I start on my machines this week?"

        router.decide(space, chat, text)
        val scopes = router.scopesFor(space, chat, text)
        assertTrue(ToolScope.T3 in scopes && ToolScope.CALENDAR in scopes, "T0 asked for T3 and the calendar")
    }

    // routing-dev2 run 46876105863: "my" alone made 27% of tool requests search memory for nothing.
    @Test fun t1DecidesMemoryWhenT0sOnlySignalIsAWordSuchAsMy() = withPlanner(
        plannerAnswer("""{"retrieveMemory":false,"memoryQueries":[],"t3Machines":[],"enableCalendar":false}"""),
    ) { planner, _ ->
        val router = TurnRouter(planner = planner, hasMemories = { true })
        val decision = router.decide(space, chat, "Remind me to renew my passport next Monday morning")
        assertFalse(decision.memory, "T1 judged that the reminder needs no stored fact")
        assertTrue(decision.queries.isEmpty())
    }

    @Test fun aNamedEntityStillRetrievesWhenT1SaysNo() = withPlanner(
        plannerAnswer("""{"retrieveMemory":false,"memoryQueries":[],"t3Machines":[],"enableCalendar":false}"""),
    ) { planner, _ ->
        val router = TurnRouter(planner = planner, hasMemories = { true }, knownEntities = { setOf("lisbon trip") })
        val text = "Remind me to pack my adapter for the Lisbon trip"
        val decision = router.decide(space, chat, text)
        assertTrue(decision.memory, "an entity the space has memories about is a signal T1 never overrides")
        assertEquals(listOf(text), decision.queries)
    }

    @Test fun withoutAnAnswerFromT1TheWordMyStillRetrieves() = withPlanner(
        listOf(InferenceEvent.Failed(KiraError.Network("offline"))),
    ) { planner, _ ->
        val router = TurnRouter(planner = planner, hasMemories = { true })
        val text = "Remind me to renew my passport next Monday morning"
        val decision = router.decide(space, chat, text)
        assertTrue(decision.memory, "a failed planner falls back to T0's whole plan")
        assertEquals(listOf(text), decision.queries)
    }

    @Test fun aTimedOutPlannerKeepsT0sMemorySignal() = withPlanner(
        plannerAnswer("""{"retrieveMemory":false,"memoryQueries":[],"t3Machines":[],"enableCalendar":false}"""),
        delayMillis = 5_000,
    ) { planner, _ ->
        val router = TurnRouter(planner = planner, hasMemories = { true })
        val decision = router.decide(space, chat, "Remind me to renew my passport next Monday morning")
        assertEquals(PlannerFallbackReason.TIMEOUT, router.recentRoutes().last().fallbackReason)
        assertTrue(decision.memory, "a late answer never removes T0's signal")
    }

    @Test fun eachTurnRecordsHowItWasRoutedAndHowLongThePlannerTook() = withPlanner(
        listOf(InferenceEvent.Failed(KiraError.Network("offline"))),
    ) { planner, _ ->
        val router = TurnRouter(planner = planner)

        router.planFor(space, chat, "/help")
        router.planFor(space, chat, "hi there!")
        router.planFor(space, chat, "What did I tell you about my favourite coffee drink last time we spoke?")

        val routes = router.recentRoutes()
        assertEquals(listOf(RouteTier.SHORTCUT, RouteTier.DETERMINISTIC, RouteTier.PLANNER_FALLBACK), routes.map { it.tier })
        assertEquals(listOf(null, null), routes.take(2).map { it.plannerMillis }, "no planner time without a planner call")
        assertTrue((routes[2].plannerMillis ?: -1) >= 0)
        assertEquals(PlannerFallbackReason.STREAM_FAILED, routes[2].fallbackReason)
        // Each route carries the plan the turn used, so its retrieval can be checked afterwards.
        assertTrue(routes[2].plan.retrieveMemory, "the personal question's plan searches memory")
        assertFalse(routes[1].plan.retrieveMemory)
    }

    @Test fun aSpaceWithThePlannerOffUsesTheHeuristicsOnly() = withPlanner(plannerAnswer("{}")) { planner, port ->
        val router = TurnRouter(planner = planner, plannerEnabled = { false })

        assertTrue(router.decide(space, chat, "What do I usually order when we go out for coffee together?").memory)
        assertEquals(0, port.calls)
    }

    @Test fun t3ToolsStayAvailableStablyWhenAMachineIsPairedForFollowUpTurns() = runTest {
        val paired = TurnRouter(hasT3Machines = { true }, knownT3Names = { setOf("studio-mac") })
        val unpaired = TurnRouter(hasT3Machines = { false })

        assertTrue(ToolScope.T3 in paired.scopesFor(space, chat, "Which agent threads are still running?"))
        assertTrue(ToolScope.T3 in paired.scopesFor(space, chat, "how is studio-mac doing"))
        assertTrue(ToolScope.T3 in paired.scopesFor(space, chat, "check the diff"))
        assertTrue(ToolScope.T3 in paired.scopesFor(space, chat, "try again"))
        assertFalse(ToolScope.T3 in unpaired.scopesFor(space, chat, "Which agent threads are still running?"))
    }

    @Test fun mcpScopeActivatesOnDemandAndStaysMonotonicallyStickyInThread() = runTest {
        val router = TurnRouter(hasMcpServers = { true })
        // Normal small-talk stays in Tier-1 Core (no ~51 MCP schemas sent).
        assertFalse(ToolScope.MCP in router.scopesFor(space, chat, "hello"))
        // Once MCP/repo work is requested, MCP activates and stays sticky for follow-up turns in the same thread.
        assertTrue(ToolScope.MCP in router.scopesFor(space, chat, "check my GitHub pull request"))
        assertTrue(ToolScope.MCP in router.scopesFor(space, chat, "try again"))
        // Unrelated chat remains in Tier-1 Core.
        assertFalse(ToolScope.MCP in router.scopesFor(space, ChatId("other-chat"), "hello"))
        assertFalse(ToolScope.MCP in TurnRouter(hasMcpServers = { false }).scopesFor(space, chat, "check my GitHub pull request"))
        assertFalse(ToolScope.WEB in TurnRouter(webEnabled = { false }).scopesFor(space, chat, "hello"))
    }

    @Test fun namingAKnownSubjectRetrievesItsMemories() = runTest {
        val router = TurnRouter(knownEntities = { setOf("lisbon trip") })

        assertTrue(router.decide(space, chat, "Any tips for the Lisbon trip?").memory)
        assertFalse(router.decide(space, chat, "Any tips for Rome?").memory)
    }

    @Test fun commandsAndMathRetrieveNothing() = runTest {
        val router = TurnRouter(knownEntities = { setOf("lisbon trip") })

        assertFalse(router.decide(space, chat, "/search lisbon trip").memory)
        assertFalse(router.decide(space, chat, "12 * 7").memory)
        assertEquals(setOf(ToolScope.BASE, ToolScope.MEMORY, ToolScope.CALENDAR, ToolScope.WEB), router.scopesFor(space, chat, "12 * 7"))
    }
}
