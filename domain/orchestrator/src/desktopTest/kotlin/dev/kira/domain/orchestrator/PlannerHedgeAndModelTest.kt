package dev.kira.domain.orchestrator

import dev.kira.core.common.KiraClock
import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.model.ChatId
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.providers.AccountRepository
import dev.kira.domain.providers.AuthKind
import dev.kira.domain.providers.BackgroundCall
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
import dev.kira.domain.providers.TokenUsage
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * T1's hedged calls and its choice of model (planner-bench run 46794046103): two identical calls with the first valid
 * plan winning, and, on an account whose Fast role has no route of its own, the provider's planner model in place of
 * a large chat model that cannot plan within the budget.
 */
class PlannerHedgeAndModelTest {
    private val fallback = RetrievalPlan(retrieveMemory = false)

    /** Answers call [index] (in arrival order) of [request] after a delay, with the given events. */
    private class ScriptPort(
        override val dialect: Dialect,
        private val behave: (index: Int, request: InferenceRequest) -> Pair<Long, List<InferenceEvent>>,
    ) : InferencePort {
        val requests = mutableListOf<InferenceRequest>()
        override suspend fun listModels(account: ProviderAccount) = Outcome.Success(emptyList<RemoteModel>())
        override fun stream(request: InferenceRequest): Flow<InferenceEvent> = flow {
            val index = synchronized(requests) { requests += request; requests.size - 1 }
            val (delayMillis, events) = behave(index, request)
            if (delayMillis > 0) delay(delayMillis)
            events.forEach { emit(it) }
        }
        override suspend fun embed(request: EmbedRequest) = Outcome.Failure(KiraError.Policy("unused"))
    }

    private class Setup(val planner: ContextPlanner, val port: ScriptPort, val billed: List<BackgroundCall>, val fallbacks: List<PlannerFallbackEvent>)

    private fun withPlanner(
        dialect: Dialect = Dialect.OPENAI_RESPONSES,
        modelId: String = "gpt-4.1-mini",
        role: ModelRole = ModelRole.FAST,
        hedge: Int? = null,
        behave: (Int, InferenceRequest) -> Pair<Long, List<InferenceEvent>>,
        block: suspend TestScope.(Setup) -> Unit,
    ) = runTest {
        val dir = Files.createTempDirectory("kira-planner-hedge").toFile()
        val secrets = InMemorySecretStore()
        val store = (KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "0.1.0-test").open() as StoreOpenResult.Opened).store
        try {
            val accounts = AccountRepository(store, secrets)
            val routes = RouteRepository(store)
            val base = if (dialect == Dialect.GEMINI) "https://generativelanguage.googleapis.com" else "https://api.openai.com/v1"
            val account = (accounts.addAccount("Provider", dialect, AuthKind.API_KEY, base, "k-1") as Outcome.Success).value
            routes.addRoute(account.id, modelId, modelId, role)
            val port = ScriptPort(dialect, behave)
            val billed = mutableListOf<BackgroundCall>()
            val fallbacks = mutableListOf<PlannerFallbackEvent>()
            val planner = ContextPlanner(
                routeSelector = RouteSelector(accounts, routes, CatalogService(pinnedPublicKey = null, clock = KiraClock.System)),
                dialects = DialectRegistry(listOf(port)),
                onFallback = { fallbacks += it },
                usageSink = { synchronized(billed) { billed += it } },
                hedge = hedge,
            )
            block(Setup(planner, port, billed, fallbacks))
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    private fun plan(query: String) = listOf(
        InferenceEvent.TextDelta("""{"retrieveMemory":true,"memoryQueries":["$query"],"t3Machines":[],"enableCalendar":false}"""),
        InferenceEvent.Usage(TokenUsage(inputTokens = 260, outputTokens = 35)),
        InferenceEvent.Completed(StopReason.END_TURN),
    )

    @Test fun theFirstValidOfTwoHedgedCallsWinsAndBothAreBilled() = withPlanner(
        behave = { i, _ -> if (i == 0) 5_000L to plan("slow") else 100L to plan("fast") },
    ) { s ->
        val started = testScheduler.currentTime
        val planned = s.planner.plan(ChatId("c1"), "What do I usually eat for lunch?", fallback)
        assertEquals(100, testScheduler.currentTime - started, "the turn waits for the faster call only")
        assertEquals(listOf("fast"), planned.memoryQueries)
        assertNull(s.planner.lastFallback)
        assertEquals(2, s.port.requests.size)
        testScheduler.advanceUntilIdle()
        assertEquals(2, s.billed.size, "the cancelled call was sent too, so it is billed (estimated)")
        assertEquals(1, s.billed.count { it.usage == null })
    }

    @Test fun anInvalidAnswerWaitsForTheOtherHedgedCall() = withPlanner(
        behave = { i, _ ->
            if (i == 0) 50L to listOf(InferenceEvent.TextDelta("not a plan"), InferenceEvent.Completed(StopReason.END_TURN)) else 300L to plan("lunch")
        },
    ) { s ->
        val started = testScheduler.currentTime
        val planned = s.planner.plan(ChatId("c1"), "What do I usually eat for lunch?", fallback)
        assertEquals(300, testScheduler.currentTime - started)
        assertEquals(listOf("lunch"), planned.memoryQueries)
    }

    @Test fun whenEveryHedgedCallFailsTheFirstFailureIsReported() = withPlanner(
        behave = { i, _ -> (10L * (i + 1)) to listOf(InferenceEvent.Failed(KiraError.Network("offline $i"))) },
    ) { s ->
        val planned = s.planner.plan(ChatId("c1"), "What do I usually eat for lunch?", fallback)
        assertEquals(fallback, planned)
        assertEquals(PlannerFallbackReason.STREAM_FAILED, s.fallbacks.single().reason)
        assertEquals("offline 0", s.fallbacks.single().detail)
    }

    @Test fun hedgedCallsPastTheBudgetFallBackAtTheBudget() = withPlanner(
        behave = { _, _ -> 5_000L to plan("late") },
    ) { s ->
        val started = testScheduler.currentTime
        assertEquals(fallback, s.planner.plan(ChatId("c1"), "What do I usually eat for lunch?", fallback))
        assertEquals(ContextPlanner.DEFAULT_BUDGET_MILLIS, testScheduler.currentTime - started)
        assertEquals(PlannerFallbackReason.TIMEOUT, s.fallbacks.single().reason)
        testScheduler.advanceUntilIdle()
        assertEquals(2, s.billed.size)
    }

    @Test fun anOpenAiRouteWithoutTheFastRolePlansWithGpt54MiniAtNoEffort() = withPlanner(
        modelId = "gpt-5.5",
        role = ModelRole.MAIN,
        behave = { _, _ -> 10L to plan("lunch") },
    ) { s ->
        s.planner.plan(ChatId("c1"), "What do I usually eat for lunch?", fallback)
        assertTrue(s.port.requests.all { it.route.modelId == "gpt-5.4-mini" }, "the planner model, not the large chat model")
        assertEquals("none", s.port.requests.first().options["reasoning_effort"]?.jsonPrimitive?.content)
        assertEquals(ContextPlanner.REASONING_PLANNER_MAX_TOKENS, s.port.requests.first().maxOutputTokens)
        testScheduler.advanceUntilIdle()
        val billedRoute = s.billed.first().route
        assertEquals("gpt-5.4-mini", billedRoute.route.modelId)
        assertEquals(750_000, assertNotNull(billedRoute.pricing, "priced from the catalog").inputMicrosPerMillion)
    }

    // planner-bench 46801388844 (development set): gpt-5.4-mini within budget on 92% of turns with three calls, 77% with
    // two; flash-lite 98% with three, 96% with two, so it keeps two.
    @Test fun gpt54MiniPlansWithThreeHedgedCalls() = withPlanner(
        modelId = "gpt-5.5",
        role = ModelRole.MAIN,
        behave = { i, _ -> if (i < 2) 5_000L to plan("slow") else 200L to plan("third") },
    ) { s ->
        val planned = s.planner.plan(ChatId("c1"), "What do I usually eat for lunch?", fallback)
        assertEquals(3, s.port.requests.size)
        assertEquals(listOf("third"), planned.memoryQueries, "the third call's plan arrives within the budget")
        testScheduler.advanceUntilIdle()
        assertEquals(3, s.billed.size, "every call sent is billed")
    }

    @Test fun flashLitePlansWithTwoHedgedCalls() = withPlanner(
        dialect = Dialect.GEMINI,
        modelId = "gemini-3.8-flash",
        role = ModelRole.MAIN,
        behave = { _, _ -> 10L to plan("lunch") },
    ) { s ->
        s.planner.plan(ChatId("c1"), "What do I usually eat for lunch?", fallback)
        assertEquals(2, s.port.requests.size)
        assertEquals(3, ContextPlanner.hedgeFor("gpt-5.4-mini"))
        assertEquals(ContextPlanner.DEFAULT_HEDGE, ContextPlanner.hedgeFor("gemini-3.5-flash-lite"))
    }

    @Test fun aGeminiRouteWithoutTheFastRolePlansWithFlashLiteAtMinimalThinking() = withPlanner(
        dialect = Dialect.GEMINI,
        modelId = "gemini-3.8-flash",
        role = ModelRole.MAIN,
        behave = { _, _ -> 10L to plan("lunch") },
    ) { s ->
        s.planner.plan(ChatId("c1"), "What do I usually eat for lunch?", fallback)
        assertTrue(s.port.requests.all { it.route.modelId == "gemini-3.5-flash-lite" })
        assertEquals("minimal", s.port.requests.first().options[ContextPlanner.GEMINI_THINKING_LEVEL_OPTION]?.jsonPrimitive?.content)
    }

    @Test fun aFastRouteTheUserChoseIsUsedAsItIs() = withPlanner(
        modelId = "gpt-4o-mini",
        role = ModelRole.FAST,
        behave = { _, _ -> 10L to plan("lunch") },
    ) { s ->
        s.planner.plan(ChatId("c1"), "What do I usually eat for lunch?", fallback)
        assertTrue(s.port.requests.all { it.route.modelId == "gpt-4o-mini" })
    }

    @Test fun aPlannerModelTheProviderRefusesIsNotTriedAgain() = withPlanner(
        modelId = "gpt-5.5",
        role = ModelRole.MAIN,
        behave = { _, req ->
            if (req.route.modelId == "gpt-5.4-mini") 10L to listOf(InferenceEvent.Failed(KiraError.ProviderUnavailable("model_not_found"))) else 10L to plan("lunch")
        },
    ) { s ->
        assertEquals(fallback, s.planner.plan(ChatId("c1"), "What do I usually eat for lunch?", fallback))
        assertEquals("gpt-5.4-mini", s.fallbacks.single().modelId)
        val second = s.planner.plan(ChatId("c2"), "Where does my sister live?", fallback)
        assertEquals(listOf("lunch"), second.memoryQueries)
        assertEquals("gpt-5.5", s.port.requests.last().route.modelId, "later turns plan with the route's own model")
    }

    @Test fun eachPlannerModelGetsItsLowestReasoningEffort() {
        assertEquals("none", ContextPlanner.plannerReasoningEffort("gpt-5.4-mini"))
        assertEquals("none", ContextPlanner.plannerReasoningEffort("gpt-5.1"))
        assertEquals("minimal", ContextPlanner.plannerReasoningEffort("gpt-5-nano"))
        assertEquals("minimal", ContextPlanner.plannerReasoningEffort("gpt-5"))
        assertEquals("low", ContextPlanner.plannerReasoningEffort("o4-mini"))
    }
}
