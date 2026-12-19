package dev.kira.domain.orchestrator

import dev.kira.core.model.ChatId
import dev.kira.core.model.KiraError
import dev.kira.core.model.MessageId
import dev.kira.core.model.Outcome
import dev.kira.core.model.ProviderAccountId
import dev.kira.core.model.RouteId
import dev.kira.core.model.SpaceId
import dev.kira.core.net.AllowedDestination
import dev.kira.core.net.DestinationPolicy
import dev.kira.core.net.EgressBroker
import dev.kira.core.net.EgressPurpose
import dev.kira.core.net.EngineFactory
import dev.kira.core.net.HostResolver
import dev.kira.core.net.InMemoryEgressLog
import dev.kira.core.net.IpAddress
import dev.kira.core.net.Origin
import dev.kira.core.net.SsrfGuard
import dev.kira.domain.providers.AuthKind
import dev.kira.domain.providers.BackgroundCall
import dev.kira.domain.providers.BackgroundUsageSink
import dev.kira.domain.providers.CapabilitySet
import dev.kira.domain.providers.DecisionAnswer
import dev.kira.domain.providers.DecisionRequest
import dev.kira.domain.providers.DecisionResult
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.DialectRegistry
import dev.kira.domain.providers.EmbedRequest
import dev.kira.domain.providers.EmbedResult
import dev.kira.domain.providers.InferenceEvent
import dev.kira.domain.providers.InferencePort
import dev.kira.domain.providers.InferenceRequest
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.ProviderAccount
import dev.kira.domain.providers.ProviderRoute
import dev.kira.domain.providers.RemoteModel
import dev.kira.domain.providers.ResolvedRoute
import dev.kira.domain.providers.TokenUsage
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DecisionAndWebSearchTest {
    private fun fakeTarget(): DedicatedDecisionTarget {
        val account = ProviderAccount(
            id = ProviderAccountId("acc-dec"),
            label = "OpenCode Go",
            dialect = Dialect.OPENAI_CHAT_COMPAT,
            authKind = AuthKind.API_KEY,
            baseUrl = "https://opencode.ai/inference/go/openai/v1",
            allowCleartext = false,
            secretRef = null,
            extraHeaders = emptyMap(),
            enabled = true,
            validatedAt = null,
            createdAt = 1L,
            updatedAt = 1L,
        )
        val route = ProviderRoute(
            id = RouteId("r-dec"),
            accountId = account.id,
            modelId = "gemini-decision-2",
            displayName = "Gemini Decision 2",
            role = ModelRole.FAST,
            priority = 0,
            enabled = true,
            createdAt = 1L,
            updatedAt = 1L,
        )
        return DedicatedDecisionTarget(
            route = ResolvedRoute(route, account, CapabilitySet(decision = true), null),
            apiBaseUrl = "https://opencode.ai/inference/go/systemone/v1",
        )
    }

    private fun fakePort(onDecide: suspend (DecisionRequest) -> Outcome<DecisionResult>): InferencePort = object : InferencePort {
        override val dialect = Dialect.OPENAI_CHAT_COMPAT
        override suspend fun listModels(account: ProviderAccount): Outcome<List<RemoteModel>> = Outcome.Success(emptyList())
        override fun stream(request: InferenceRequest): Flow<InferenceEvent> = emptyFlow()
        override suspend fun embed(request: EmbedRequest): Outcome<EmbedResult> = Outcome.Failure(KiraError.InvalidRequest("unused"))
        override suspend fun decide(request: DecisionRequest): Outcome<DecisionResult> = onDecide(request)
    }

    @Test fun decisionTurnClassifierRoutesSinglePassDeduplicatesPerTurnAndRecordsUsage() = runTest {
        var calls = 0
        val recordedCalls = mutableListOf<BackgroundCall>()
        val port = fakePort { req ->
            calls++
            assertEquals("gemini-decision-2", req.modelId)
            assertEquals("https://opencode.ai/inference/go/systemone/v1", req.apiBaseUrl)
            Outcome.Success(
                DecisionResult(
                    modelId = req.modelId,
                    answers = mapOf(
                        "needs_web_search" to DecisionAnswer.Noul(0.93),
                        "needs_memory" to DecisionAnswer.Noul(0.81),
                        "needs_notes_reminders" to DecisionAnswer.Noul(0.12),
                        "needs_space_docs" to DecisionAnswer.Noul(0.75),
                        "needs_history" to DecisionAnswer.Noul(0.10),
                        "needs_calendar" to DecisionAnswer.Noul(0.05),
                        "needs_t3_or_mcp" to DecisionAnswer.Noul(0.08),
                        "route_intent" to DecisionAnswer.Choice("web_lookup"),
                    ),
                    usage = TokenUsage(inputTokens = 160, outputTokens = 0),
                    costMicrosOverride = 80L,
                    latencyMs = 95L,
                ),
            )
        }
        val classifier = DecisionTurnClassifier(
            resolveTarget = { fakeTarget() },
            dialects = DialectRegistry(listOf(port)),
            usageSink = BackgroundUsageSink { recordedCalls += it },
        )

        val first = classifier.classify(
            spaceId = SpaceId("s1"),
            chatId = ChatId("c1"),
            userMessage = "Check the latest Kotlin 2.2 notes and compare with our spec PDF",
            triggerMessageId = MessageId("msg-1"),
            heuristicPlan = RetrievalPlan(retrieveMemory = false, retrieveHistory = false),
            memoryFromEntities = false,
            hasSpaceDocs = true,
            hasMemories = true,
        )
        assertNotNull(first)
        assertTrue(first.plan.enableWeb)
        assertTrue(first.plan.retrieveMemory)
        assertTrue(first.plan.retrieveSpaceDocs)
        assertFalse(first.plan.retrieveLifeHub)
        assertEquals("web_lookup", first.routeIntent)
        assertNotNull(first.plan.routingHint)
        assertEquals(1, calls)
        assertEquals(1, recordedCalls.size)
        assertEquals("decision", recordedCalls.first().purpose)
        assertEquals(MessageId("msg-1"), recordedCalls.first().triggerMessageId)
        assertEquals(80L, recordedCalls.first().costMicrosOverride)
        assertEquals(95L, recordedCalls.first().latencyMs)

        // Calling again for the exact same triggerMessageId hits the per-turn dedupe cap (anti-loop invariant).
        val second = classifier.classify(
            spaceId = SpaceId("s1"),
            chatId = ChatId("c1"),
            userMessage = "Check the latest Kotlin 2.2 notes and compare with our spec PDF",
            triggerMessageId = MessageId("msg-1"),
            heuristicPlan = RetrievalPlan(retrieveMemory = false, retrieveHistory = false),
            memoryFromEntities = false,
            hasSpaceDocs = true,
            hasMemories = true,
        )
        assertEquals(first, second)
        assertEquals(1, calls, "DecisionTurnClassifier must never call the API more than once per turn")
    }

    @Test fun decisionTurnClassifierCircuitBreakerFallsBackAfterConsecutiveFailures() = runTest {
        var calls = 0
        val port = fakePort {
            calls++
            Outcome.Failure(KiraError.Network("decision endpoint timed out"))
        }
        val classifier = DecisionTurnClassifier(
            resolveTarget = { fakeTarget() },
            dialects = DialectRegistry(listOf(port)),
        )

        // 3 consecutive failures trip the circuit breaker.
        repeat(3) { i ->
            val out = classifier.classify(
                spaceId = SpaceId("s1"),
                chatId = ChatId("c1"),
                userMessage = "Question $i",
                triggerMessageId = MessageId("m-fail-$i"),
                heuristicPlan = RetrievalPlan(retrieveMemory = false, retrieveHistory = false),
                memoryFromEntities = false,
                hasSpaceDocs = false,
                hasMemories = false,
            )
            assertNull(out)
        }
        assertEquals(3, calls)

        // 4th turn skips calling the failing endpoint immediately (circuit open).
        val skipped = classifier.classify(
            spaceId = SpaceId("s1"),
            chatId = ChatId("c1"),
            userMessage = "Question 4",
            triggerMessageId = MessageId("m-fail-4"),
            heuristicPlan = RetrievalPlan(retrieveMemory = false, retrieveHistory = false),
            memoryFromEntities = false,
            hasSpaceDocs = false,
            hasMemories = false,
        )
        assertNull(skipped)
        assertEquals(3, calls, "open circuit breaker must skip further calls")

        // When disabled (resolveTarget returns null), returns null with 0 calls.
        val disabledClassifier = DecisionTurnClassifier(
            resolveTarget = { null },
            dialects = DialectRegistry(listOf(port)),
        )
        assertNull(
            disabledClassifier.classify(
                spaceId = SpaceId("s1"),
                chatId = ChatId("c1"),
                userMessage = "Disabled turn",
                triggerMessageId = MessageId("m-off"),
                heuristicPlan = RetrievalPlan(retrieveMemory = false, retrieveHistory = false),
                memoryFromEntities = false,
                hasSpaceDocs = false,
                hasMemories = false,
            ),
        )
    }

    @Test fun webSearchToolParsesOpenWebDuckDuckGoLiteHtmlUnwrapsRedirectsAndMergesGrounding() = runTest {
        val sampleHtml = """
            <table>
              <tr>
                <td>
                  <a rel="nofollow" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fsqlite.org%2Ffts5.html&amp;rut=abc" class='result-link'>SQLite FTS5 Extension</a>
                </td>
              </tr>
              <tr>
                <td class='result-snippet'>Full-text search with unicode61 and porter tokenizers in SQLite.</td>
              </tr>
              <tr>
                <td>
                  <a rel="nofollow" href="//duckduckgo.com/y.js?ad_domain=example.com" class='result-link'>Sponsored Ad Result</a>
                </td>
              </tr>
              <tr>
                <td class='result-snippet'>Buy now ad snippet.</td>
              </tr>
              <tr>
                <td>
                  <a rel="nofollow" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Far.restaurantguru.com%2FNew-Cairo&amp;rut=xyz" class='result-link'>أفضل المطاعم في القاهرة الجديدة</a>
                </td>
              </tr>
              <tr>
                <td class='result-snippet'>دليل شامل لأفضل المطاعم والتقييمات في التجمع الخامس.</td>
              </tr>
            </table>
        """.trimIndent()

        val mockEngine = MockEngine { request ->
            val url = request.url.toString()
            when {
                url.contains("lite.duckduckgo.com") -> respond(
                    content = sampleHtml,
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "text/html; charset=utf-8"),
                )
                else -> respond("", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
            }
        }
        val broker = EgressBroker(
            DestinationPolicy(
                listOf(
                    AllowedDestination(Origin("https", "lite.duckduckgo.com", 443), setOf(EgressPurpose.URL_READ), label = "DDG Lite"),
                    AllowedDestination(Origin("https", "www.bing.com", 443), setOf(EgressPurpose.URL_READ), label = "Bing"),
                    AllowedDestination(Origin("https", "api.duckduckgo.com", 443), setOf(EgressPurpose.URL_READ), label = "DDG API"),
                    AllowedDestination(Origin("https", "news.google.com", 443), setOf(EgressPurpose.URL_READ), label = "Google News"),
                    AllowedDestination(Origin("https", "en.wikipedia.org", 443), setOf(EgressPurpose.URL_READ), label = "Wikipedia"),
                ),
            ),
            InMemoryEgressLog(),
            guard = SsrfGuard(resolver = HostResolver { listOf(IpAddress.parse("93.184.216.34")!!) }),
            engines = EngineFactory { mockEngine },
        )
        try {
            val tool = WebSearchTool(
                broker = broker,
                googleGroundingProvider = { _, _, _, _ ->
                    listOf(
                        WebSearchResultItem(
                            title = "GitHub - JetBrains/kotlin",
                            url = "https://github.com/JetBrains/kotlin",
                            snippet = "The Kotlin Programming Language official repository.",
                            source = "google_grounding",
                            domain = "github.com",
                        ),
                        // Duplicate of sqlite.org should dedupe cleanly
                        WebSearchResultItem(
                            title = "SQLite FTS5 Extension (duplicate)",
                            url = "https://sqlite.org/fts5.html",
                            snippet = "Duplicate entry",
                            source = "google_grounding",
                            domain = "sqlite.org",
                        ),
                    )
                },
            )

            assertEquals(
                "https://sqlite.org/fts5.html",
                tool.unwrapDdgRedirect("//duckduckgo.com/l/?uddg=https%3A%2F%2Fsqlite.org%2Ffts5.html&amp;rut=abc"),
            )
            assertEquals("", tool.unwrapDdgRedirect("//duckduckgo.com/y.js?ad_domain=example.com"))

            val parsed = tool.parseDuckDuckGoLiteHtml(sampleHtml, maxItems = 8)
            assertEquals(2, parsed.size, "ad result must be excluded, keeping EN and AR organic results")
            assertEquals("https://sqlite.org/fts5.html", parsed[0].url)
            assertEquals("sqlite.org", parsed[0].domain)
            assertTrue(parsed[0].snippet.contains("unicode61"))
            assertEquals("https://ar.restaurantguru.com/New-Cairo", parsed[1].url)
            assertTrue(parsed[1].title.contains("القاهرة الجديدة"))

            val combined = tool.search("SQLite FTS5 porter tokenizer", limit = 8)
            val urls = combined.map { it.url }
            assertTrue("https://sqlite.org/fts5.html" in urls, "must include open-web DDG Lite result")
            assertTrue("https://github.com/JetBrains/kotlin" in urls, "must include Google Grounding result")
            assertEquals(urls.distinct().size, urls.size, "merged web search results must deduplicate URLs")
        } finally {
            broker.close()
        }
    }
}
