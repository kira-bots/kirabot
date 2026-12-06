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
import dev.kira.domain.providers.CatalogService
import dev.kira.domain.providers.DecisionProfile
import dev.kira.domain.providers.DecisionProfiles
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.DialectRegistry
import dev.kira.domain.providers.EmbedRequest
import dev.kira.domain.providers.InferenceEvent
import dev.kira.domain.providers.InferencePort
import dev.kira.domain.providers.InferenceRequest
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.PlannerReasoningControl
import dev.kira.domain.providers.ProviderAccount
import dev.kira.domain.providers.RemoteModel
import dev.kira.domain.providers.RouteRepository
import dev.kira.domain.providers.RouteSelector
import dev.kira.domain.providers.SlowRoutePolicy
import dev.kira.domain.providers.StopReason
import dev.kira.domain.providers.TokenUsage
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Offline proof that [DecisionProfile] preserves OpenAI and Gemini planner behavior exactly and lets any other
 * dialect plug in its own planner model, hedging, budget, reasoning options, structured-output flag and
 * slow-route pause without changing [ContextPlanner].
 */
class DecisionProfilePlannerTest {
    private val fallback = RetrievalPlan(retrieveMemory = false)

    private class ProfiledPort(
        override val dialect: Dialect,
        override val decisionProfile: DecisionProfile,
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

    private class Setup(
        val planner: ContextPlanner,
        val port: ProfiledPort,
        val fallbacks: List<PlannerFallbackEvent>,
    )

    private fun withProfile(
        dialect: Dialect,
        profile: DecisionProfile,
        modelId: String,
        role: ModelRole = ModelRole.MAIN,
        behave: (Int, InferenceRequest) -> Pair<Long, List<InferenceEvent>>,
        block: suspend TestScope.(Setup) -> Unit,
    ) = runTest {
        val dir = Files.createTempDirectory("kira-decision-profile").toFile()
        val secrets = InMemorySecretStore()
        val store = (KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "0.1.0-test").open() as StoreOpenResult.Opened).store
        try {
            val accounts = AccountRepository(store, secrets)
            val routes = RouteRepository(store)
            val base = when (dialect) {
                Dialect.GEMINI -> "https://generativelanguage.googleapis.com"
                Dialect.ANTHROPIC_MESSAGES -> "https://api.anthropic.com/v1"
                Dialect.OPENAI_CHAT_COMPAT -> "https://openrouter.ai/api/v1"
                Dialect.OPENAI_RESPONSES -> "https://api.openai.com/v1"
            }
            val account = (accounts.addAccount("Provider", dialect, AuthKind.API_KEY, base, "k-1") as Outcome.Success).value
            routes.addRoute(account.id, modelId, modelId, role)
            val port = ProfiledPort(dialect, profile, behave)
            val fallbacks = mutableListOf<PlannerFallbackEvent>()
            val planner = ContextPlanner(
                routeSelector = RouteSelector(accounts, routes, CatalogService(pinnedPublicKey = null, clock = KiraClock.System)),
                dialects = DialectRegistry(listOf(port)),
                onFallback = { fallbacks += it },
            )
            block(Setup(planner, port, fallbacks))
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    private fun validPlan(query: String) = listOf(
        InferenceEvent.TextDelta("""{"retrieveMemory":true,"memoryQueries":["$query"],"t3Machines":[],"enableCalendar":false}"""),
        InferenceEvent.Usage(TokenUsage(inputTokens = 200, outputTokens = 30)),
        InferenceEvent.Completed(StopReason.END_TURN),
    )

    @Test fun openAiProfileProducesIdenticalPlannerRequests() = withProfile(
        dialect = Dialect.OPENAI_RESPONSES,
        profile = DecisionProfiles.OPENAI_RESPONSES,
        modelId = "gpt-4.1",
        role = ModelRole.MAIN,
        behave = { _, _ -> 10L to validPlan("diet") },
    ) { s ->
        val planned = s.planner.plan(ChatId("c1"), "What is my diet?", fallback)
        assertEquals(listOf("diet"), planned.memoryQueries)
        assertEquals(3, s.port.requests.size, "gpt-5.4-mini sends three hedged calls")
        val req = s.port.requests.first()
        assertEquals("gpt-5.4-mini", req.route.modelId)
        assertEquals("none", req.options["reasoning_effort"]?.jsonPrimitive?.content)
        assertEquals(true, req.options["skip_reasoning_summary"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(ContextPlanner.REASONING_PLANNER_MAX_TOKENS, req.maxOutputTokens)
        assertNull(req.temperature)
        assertNotNull(req.responseSchema)
        assertTrue(req.tools.isEmpty())
    }

    @Test fun geminiProfileProducesIdenticalPlannerRequests() = withProfile(
        dialect = Dialect.GEMINI,
        profile = DecisionProfiles.GEMINI,
        modelId = "gemini-4-hydrogen",
        role = ModelRole.MAIN,
        behave = { _, _ -> 10L to validPlan("diet") },
    ) { s ->
        val planned = s.planner.plan(ChatId("c1"), "What is my diet?", fallback)
        assertEquals(listOf("diet"), planned.memoryQueries)
        assertEquals(2, s.port.requests.size, "flash-lite sends two hedged calls")
        val req = s.port.requests.first()
        assertEquals("gemini-3.5-flash-lite", req.route.modelId)
        assertEquals("minimal", req.options[DecisionProfile.GEMINI_THINKING_LEVEL_OPTION]?.jsonPrimitive?.content)
        assertNull(req.options["reasoning_effort"])
        assertEquals(ContextPlanner.REASONING_PLANNER_MAX_TOKENS, req.maxOutputTokens)
        assertNotNull(req.responseSchema)
        assertTrue(req.tools.isEmpty())
    }

    @Test fun unmeasuredDialectUsesRoutesOwnModelWithSafeDefaults() = withProfile(
        dialect = Dialect.ANTHROPIC_MESSAGES,
        profile = DecisionProfiles.ANTHROPIC_MESSAGES,
        modelId = "claude-sonnet-4-5",
        role = ModelRole.MAIN,
        behave = { _, _ -> 10L to validPlan("diet") },
    ) { s ->
        val planned = s.planner.plan(ChatId("c1"), "What is my diet?", fallback)
        assertEquals(listOf("diet"), planned.memoryQueries)
        assertEquals(DecisionProfile.DEFAULT_HEDGE, s.port.requests.size)
        assertTrue(s.port.requests.all { it.route.modelId == "claude-sonnet-4-5" })
        assertNotNull(s.port.requests.first().responseSchema)
    }

    @Test fun aNewDialectProfilePlugsInWithoutOrchestratorChanges() = withProfile(
        dialect = Dialect.ANTHROPIC_MESSAGES,
        profile = DecisionProfile(
            plannerModel = "claude-haiku-4-5",
            defaultHedge = 1,
            modelHedges = mapOf("claude-haiku-4-5" to 4),
            budgetMillis = 450L,
            reasoningControl = PlannerReasoningControl.FixedOptions(
                buildJsonObject { put("thinking_budget_tokens", 0) },
            ),
            supportsStructuredOutput = false,
            slowRoutePolicy = SlowRoutePolicy(timeouts = 2, window = 2, skips = 3),
        ),
        modelId = "claude-sonnet-4-5",
        role = ModelRole.MAIN,
        behave = { i, _ -> if (i < 3) 2_000L to validPlan("slow") else 120L to validPlan("haiku") },
    ) { s ->
        val planned = s.planner.plan(ChatId("c1"), "What is my diet?", fallback)
        assertEquals(listOf("haiku"), planned.memoryQueries)
        assertEquals(4, s.port.requests.size, "profile modelHedges drives hedge count")
        val req = s.port.requests.first()
        assertEquals("claude-haiku-4-5", req.route.modelId, "profile plannerModel substitutes on non-Fast route")
        assertNull(req.responseSchema, "supportsStructuredOutput=false omits strict schema")
        assertTrue(req.tools.isEmpty())
    }

    @Test fun customProfileDrivesBudgetReasoningOptionsAndSlowRoutePause() = withProfile(
        dialect = Dialect.OPENAI_CHAT_COMPAT,
        profile = DecisionProfile(
            plannerModel = "local-thinking-fast",
            defaultHedge = 1,
            budgetMillis = 350L,
            reasoningControl = PlannerReasoningControl.FixedOptions(
                buildJsonObject { put("disable_thinking", true) },
            ),
            supportsStructuredOutput = false,
            slowRoutePolicy = SlowRoutePolicy(timeouts = 2, window = 2, skips = 2),
        ),
        modelId = "local-big-chat",
        role = ModelRole.MAIN,
        behave = { _, _ -> 1_000L to validPlan("late") },
    ) { s ->
        val started = testScheduler.currentTime
        assertEquals(fallback, s.planner.plan(ChatId("c1"), "First question?", fallback))
        assertEquals(350L, testScheduler.currentTime - started, "profile budgetMillis bounds T1")
        assertEquals(PlannerFallbackReason.TIMEOUT, s.fallbacks.last().reason)
        assertEquals("350 ms", s.fallbacks.last().detail)
        val sent = s.port.requests.single()
        assertEquals("local-thinking-fast", sent.route.modelId)
        assertEquals(true, sent.options["disable_thinking"]?.jsonPrimitive?.booleanOrNull)
        assertNull(sent.responseSchema)

        // Second timeout hits custom SlowRoutePolicy(timeouts = 2, window = 2, skips = 2).
        assertEquals(fallback, s.planner.plan(ChatId("c2"), "Second question?", fallback))
        assertEquals(PlannerFallbackReason.TIMEOUT, s.fallbacks.last().reason)
        assertEquals(2, s.port.requests.size)

        // Next two turns skip T1 without issuing requests.
        assertEquals(fallback, s.planner.plan(ChatId("c3"), "Third question?", fallback))
        assertEquals(PlannerFallbackReason.SLOW_ROUTE, s.fallbacks.last().reason)
        assertEquals(fallback, s.planner.plan(ChatId("c4"), "Fourth question?", fallback))
        assertEquals(PlannerFallbackReason.SLOW_ROUTE, s.fallbacks.last().reason)
        assertEquals(2, s.port.requests.size, "slow-route skips issued no extra calls")

        // Fifth turn tries T1 again after the two skips expire.
        assertEquals(fallback, s.planner.plan(ChatId("c5"), "Fifth question?", fallback))
        assertEquals(PlannerFallbackReason.TIMEOUT, s.fallbacks.last().reason)
        assertEquals(3, s.port.requests.size)
    }

    @Test fun rewriteUsesAdapterDecisionProfile() = withProfile(
        dialect = Dialect.ANTHROPIC_MESSAGES,
        profile = DecisionProfile(
            plannerModel = "claude-haiku-4-5",
            supportsStructuredOutput = false,
            reasoningControl = PlannerReasoningControl.None,
        ),
        modelId = "claude-sonnet-4-5",
        role = ModelRole.MAIN,
        behave = { _, _ ->
            10L to listOf(
                InferenceEvent.TextDelta("""{"queries":["coffee preference","قهوة"]}"""),
                InferenceEvent.Completed(StopReason.END_TURN),
            )
        },
    ) { s ->
        val queries = s.planner.rewrite(ChatId("c1"), "بحب اشرب ايه؟")
        assertEquals(listOf("coffee preference", "قهوة"), queries)
        val req = s.port.requests.single()
        assertEquals("claude-haiku-4-5", req.route.modelId)
        assertNull(req.responseSchema)
        assertTrue(req.options.isEmpty())
    }

    @Test fun latePlanWithinGracePopulatesTopicCacheWithoutDelayingFirstTurn() = withProfile(
        dialect = Dialect.OPENAI_RESPONSES,
        profile = DecisionProfiles.OPENAI_RESPONSES.copy(defaultHedge = 2, modelHedges = mapOf("gpt-5.4-mini" to 2), lateCacheGraceMillis = 400L),
        modelId = "gpt-4.1",
        role = ModelRole.MAIN,
        behave = { _, _ -> 700L to validPlan("vegetarian diet") },
    ) { s ->
        val started = testScheduler.currentTime
        val first = s.planner.plan(ChatId("c1"), "What is my preferred lunch diet?", fallback)
        assertEquals(600L, testScheduler.currentTime - started, "first turn still cuts off at exactly the 600 ms budget")
        assertEquals(fallback, first)
        assertEquals(PlannerFallbackReason.TIMEOUT, s.fallbacks.single().reason)
        assertEquals(2, s.port.requests.size)

        // After 150 ms more virtual time (750 ms total), the single surviving call finishes at 700 ms and caches its plan.
        testScheduler.advanceTimeBy(150L)
        testScheduler.runCurrent()

        val followStarted = testScheduler.currentTime
        val followUp = s.planner.plan(ChatId("c1"), "What is my preferred lunch diet?", fallback)
        assertEquals(0L, testScheduler.currentTime - followStarted, "follow-up hits cached late plan immediately")
        assertEquals(listOf("vegetarian diet"), followUp.memoryQueries)
        assertNull(s.planner.lastFallback)
        assertEquals(2, s.port.requests.size, "no extra provider calls on topic-cache hit")
    }

    @Test fun latePlanPastGraceDoesNotPopulateTopicCache() = withProfile(
        dialect = Dialect.OPENAI_RESPONSES,
        profile = DecisionProfiles.OPENAI_RESPONSES.copy(defaultHedge = 1, modelHedges = emptyMap(), lateCacheGraceMillis = 200L),
        modelId = "gpt-4.1",
        role = ModelRole.MAIN,
        behave = { _, _ -> 1_200L to validPlan("too-late") },
    ) { s ->
        assertEquals(fallback, s.planner.plan(ChatId("c1"), "What is my preferred lunch diet?", fallback))
        assertEquals(1, s.port.requests.size)
        testScheduler.advanceTimeBy(1_000L)
        testScheduler.runCurrent()

        // The late call was cancelled after 200 ms grace (at 800 ms), so the next turn must call T1 again.
        assertEquals(fallback, s.planner.plan(ChatId("c1"), "What is my preferred lunch diet?", fallback))
        assertEquals(2, s.port.requests.size)
    }

    @Test fun measuredFastProfilesPauseLaterAndRecoverSoonerThanDefault() = withProfile(
        dialect = Dialect.OPENAI_RESPONSES,
        profile = DecisionProfiles.OPENAI_RESPONSES.copy(defaultHedge = 1, modelHedges = emptyMap(), lateCacheGraceMillis = 0L),
        modelId = "gpt-4.1",
        role = ModelRole.MAIN,
        behave = { _, _ -> 1_000L to validPlan("late") },
    ) { s ->
        val policy = DecisionProfiles.OPENAI_RESPONSES.slowRoutePolicy
        assertEquals(SlowRoutePolicy.MEASURED_FAST, policy)
        val topics = listOf("museum", "library", "pasta", "seafood", "bread", "camera", "luggage", "mattress", "cycling")
        // Five consecutive misses pause a measured-fast profile (four alone do not).
        repeat(policy.timeouts) { i ->
            assertEquals(fallback, s.planner.plan(ChatId("c$i"), "What is my favourite ${topics[i]}?", fallback))
            assertEquals(PlannerFallbackReason.TIMEOUT, s.fallbacks.last().reason)
        }
        assertEquals(policy.timeouts, s.port.requests.size)
        // Only [policy.skips] (3) turns are skipped before T1 is probed again.
        repeat(policy.skips) { i ->
            val idx = policy.timeouts + i
            assertEquals(fallback, s.planner.plan(ChatId("c$idx"), "What is my favourite ${topics[idx]}?", fallback))
            assertEquals(PlannerFallbackReason.SLOW_ROUTE, s.fallbacks.last().reason)
        }
        assertEquals(policy.timeouts, s.port.requests.size)
        val probeIdx = policy.timeouts + policy.skips
        assertEquals(fallback, s.planner.plan(ChatId("c$probeIdx"), "What is my favourite ${topics[probeIdx]}?", fallback))
        assertEquals(PlannerFallbackReason.TIMEOUT, s.fallbacks.last().reason)
        assertEquals(policy.timeouts + 1, s.port.requests.size)
    }
}
