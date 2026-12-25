package dev.kira.providers.anthropic

import dev.kira.core.model.KiraError
import dev.kira.core.model.MessageRole
import dev.kira.core.model.Outcome
import dev.kira.core.model.ProviderAccountId
import dev.kira.core.model.RouteId
import dev.kira.core.net.AllowedDestination
import dev.kira.core.net.DestinationPolicy
import dev.kira.core.net.EgressBroker
import dev.kira.core.net.EgressPurpose
import dev.kira.core.net.EngineFactory
import dev.kira.core.net.InMemoryEgressLog
import dev.kira.core.net.Origin
import dev.kira.core.secrets.SecretRef
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.providers.AuthKind
import dev.kira.domain.providers.CacheBreakpoint
import dev.kira.domain.providers.CredentialResolver
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.InferenceEvent
import dev.kira.domain.providers.InferenceMessage
import dev.kira.domain.providers.InferencePart
import dev.kira.domain.providers.InferenceRequest
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.ProviderAccount
import dev.kira.domain.providers.ProviderRoute
import dev.kira.domain.providers.ResponseSchema
import dev.kira.domain.providers.StopReason
import dev.kira.domain.providers.ToolChoice
import dev.kira.domain.providers.ToolDefinition
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Contract replay tests for Anthropic Messages adapter (T-R1-PROV-03, AT-PROV-01/05, AT-TOK-02). */
class AnthropicMessagesAdapterTest {
    private val account = ProviderAccount(
        id = ProviderAccountId("acc-ant"),
        label = "Anthropic",
        dialect = Dialect.ANTHROPIC_MESSAGES,
        authKind = AuthKind.API_KEY,
        baseUrl = "https://api.anthropic.com/v1",
        allowCleartext = false,
        secretRef = SecretRef.provider("acc-ant"),
        extraHeaders = emptyMap(),
        enabled = true,
        validatedAt = null,
        createdAt = 1L,
        updatedAt = 1L,
    )

    private val route = ProviderRoute(
        id = RouteId("route-ant"),
        accountId = account.id,
        modelId = "claude-sonnet-4-5",
        displayName = "Claude Sonnet 4.5",
        role = ModelRole.MAIN,
        priority = 0,
        enabled = true,
        createdAt = 1L,
        updatedAt = 1L,
    )

    private suspend fun fixtureBroker(engine: MockEngine): Pair<EgressBroker, CredentialResolver> {
        val secrets = InMemorySecretStore().apply { put(SecretRef.provider("acc-ant"), "sk-ant-key".encodeToByteArray()) }
        val policy = DestinationPolicy(
            listOf(AllowedDestination(Origin("https", "api.anthropic.com", 443), setOf(EgressPurpose.PROVIDER), label = "Anthropic")),
        )
        return EgressBroker(policy, InMemoryEgressLog(), engines = EngineFactory { engine }) to CredentialResolver(secrets)
    }

    @Test fun mapsCacheBreakpointsStreamsThinkingToolsAndCacheUsage() = runTest {
        var apiKeyHeader: String? = null
        val sse = buildString {
            append("event: message_start\n")
            append("""data: {"type":"message_start","message":{"usage":{"input_tokens":100,"cache_read_input_tokens":800,"cache_creation_input_tokens":200}}}""" + "\n\n")
            append("event: content_block_start\n")
            append("""data: {"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":""}}""" + "\n\n")
            append("event: content_block_delta\n")
            append("""data: {"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"Checking..."}}""" + "\n\n")
            append("event: content_block_delta\n")
            append("""data: {"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"sig_abc123"}}""" + "\n\n")
            append("event: content_block_stop\n")
            append("""data: {"type":"content_block_stop","index":0}""" + "\n\n")
            append("event: content_block_start\n")
            append("""data: {"type":"content_block_start","index":1,"content_block":{"type":"text","text":""}}""" + "\n\n")
            append("event: content_block_delta\n")
            append("""data: {"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"Done."}}""" + "\n\n")
            append("event: content_block_stop\n")
            append("""data: {"type":"content_block_stop","index":1}""" + "\n\n")
            append("event: content_block_start\n")
            append("""data: {"type":"content_block_start","index":2,"content_block":{"type":"tool_use","id":"toolu_1","name":"search"}}""" + "\n\n")
            append("event: content_block_delta\n")
            append("""data: {"type":"content_block_delta","index":2,"delta":{"type":"input_json_delta","partial_json":"{\"q\":\"kira\"}"}}""" + "\n\n")
            append("event: content_block_stop\n")
            append("""data: {"type":"content_block_stop","index":2}""" + "\n\n")
            append("event: message_delta\n")
            append("""data: {"type":"message_delta","delta":{"stop_reason":"tool_use"},"usage":{"output_tokens":55}}""" + "\n\n")
            append("event: message_stop\n")
            append("""data: {"type":"message_stop"}""" + "\n\n")
        }
        val engine = MockEngine { req ->
            apiKeyHeader = req.headers["x-api-key"]
            respond(sse, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/event-stream"))
        }
        val (broker, creds) = fixtureBroker(engine)
        val adapter = AnthropicMessagesAdapter(broker, creds)

        val request = InferenceRequest(
            route = route,
            account = account,
            systemPrompt = "System prompt",
            messages = listOf(
                InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("First")), cacheBreakpoint = true),
                InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("Second"))),
            ),
            tools = listOf(ToolDefinition("search", "Search", buildJsonObject { put("type", "object") })),
            cachePlan = setOf(CacheBreakpoint.SYSTEM, CacheBreakpoint.TOOLS, CacheBreakpoint.HISTORY_PREFIX),
        )

        val reqBody = adapter.buildMessagesRequestBody(request)
        assertNotNull(reqBody["system"]!!.jsonArray[0].jsonObject["cache_control"])
        assertNotNull(reqBody["tools"]!!.jsonArray[0].jsonObject["cache_control"])
        assertNotNull(reqBody["messages"]!!.jsonArray[0].jsonObject["content"]!!.jsonArray[0].jsonObject["cache_control"])

        val events = adapter.stream(request).toList()
        assertEquals("sk-ant-key", apiKeyHeader)
        assertEquals("Checking...", events.filterIsInstance<InferenceEvent.ReasoningSummaryDelta>().single().text)
        val thinkingBlock = events.filterIsInstance<InferenceEvent.ThinkingBlock>().single()
        assertEquals("Checking...", thinkingBlock.thinking)
        assertEquals("sig_abc123", thinkingBlock.signature)
        assertEquals("Done.", events.filterIsInstance<InferenceEvent.TextDelta>().single().text)
        assertEquals("search", events.filterIsInstance<InferenceEvent.ToolCallStart>().single().name)
        val usage = events.filterIsInstance<InferenceEvent.Usage>().single().usage
        // inputTokens = uncached (100) + cache_read (800) = 900; cacheWrite (200) stays separate so no double-billing
        assertEquals(900L, usage.inputTokens)
        assertEquals(800L, usage.cachedInputTokens)
        assertEquals(200L, usage.cacheWriteTokens)
        assertEquals(55L, usage.outputTokens)
        assertEquals(StopReason.TOOL_USE, events.filterIsInstance<InferenceEvent.Completed>().single().stopReason)

        // Verify ThinkingBlock replays unchanged in buildMessagesRequestBody
        val replayReq = request.copy(
            messages = listOf(
                InferenceMessage(
                    MessageRole.ASSISTANT,
                    listOf(InferencePart.ThinkingBlock("Checking...", "sig_abc123"), InferencePart.Text("Done.")),
                ),
            ),
        )
        val replayBlocks = adapter.buildMessagesRequestBody(replayReq)["messages"]!!.jsonArray[0].jsonObject["content"]!!.jsonArray
        assertEquals("thinking", replayBlocks[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("sig_abc123", replayBlocks[0].jsonObject["signature"]!!.jsonPrimitive.content)
        broker.close()
    }

    @Test fun truncatedStreamWithoutMessageStopFailsWithNetworkError() = runTest {
        val truncatedSse = buildString {
            append("event: content_block_delta\n")
            append("""data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Partial"}}""" + "\n\n")
        }
        val engine = MockEngine { respond(truncatedSse, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/event-stream")) }
        val (broker, creds) = fixtureBroker(engine)
        val adapter = AnthropicMessagesAdapter(broker, creds)
        val events = adapter.stream(
            InferenceRequest(route, account, messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("hi"))))),
        ).toList()
        assertTrue(events.filterIsInstance<InferenceEvent.Completed>().isEmpty())
        assertIs<KiraError.Network>(events.filterIsInstance<InferenceEvent.Failed>().single().error)
        broker.close()
    }

    @Test fun responseSchemaForcesStructuredToolAndReturnsJsonAsTextDelta() = runTest {
        val sse = buildString {
            append("event: content_block_start\n")
            append("""data: {"type":"content_block_start","index":0,"content_block":{"type":"tool_use","id":"toolu_s1","name":"retrieval_plan"}}""" + "\n\n")
            append("event: content_block_delta\n")
            append("""data: {"type":"content_block_delta","index":0,"delta":{"type":"input_json_delta","partial_json":"{\"retrieveMemory\":true}"}}""" + "\n\n")
            append("event: content_block_stop\n")
            append("""data: {"type":"content_block_stop","index":0}""" + "\n\n")
            append("event: message_delta\n")
            append("""data: {"type":"message_delta","delta":{"stop_reason":"tool_use"},"usage":{"output_tokens":12}}""" + "\n\n")
            append("event: message_stop\n")
            append("""data: {"type":"message_stop"}""" + "\n\n")
        }
        val engine = MockEngine { respond(sse, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/event-stream")) }
        val (broker, creds) = fixtureBroker(engine)
        val adapter = AnthropicMessagesAdapter(broker, creds)
        val schema = ResponseSchema(
            name = "retrieval_plan",
            schema = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject { put("retrieveMemory", buildJsonObject { put("type", "boolean") }) })
                put("required", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("retrieveMemory")) })
            },
        )
        val req = InferenceRequest(
            route = route,
            account = account,
            messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("plan")))),
            responseSchema = schema,
        )
        val body = adapter.buildMessagesRequestBody(req)
        assertEquals("retrieval_plan", body["tool_choice"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        val events = adapter.stream(req).toList()
        assertEquals("""{"retrieveMemory":true}""", events.filterIsInstance<InferenceEvent.TextDelta>().joinToString("") { it.text })
        assertEquals(StopReason.END_TURN, events.filterIsInstance<InferenceEvent.Completed>().single().stopReason)
        broker.close()
    }

    @Test fun mapsOverloaded529ToProviderUnavailable() = runTest {
        val engine = MockEngine { respond("""{"type":"error","error":{"type":"overloaded_error"}}""", HttpStatusCode(529, "Overloaded")) }
        val (broker, creds) = fixtureBroker(engine)
        val adapter = AnthropicMessagesAdapter(broker, creds)
        val events = adapter.stream(
            InferenceRequest(route, account, messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("hi"))))),
        ).toList()
        val failed = events.single() as InferenceEvent.Failed
        assertIs<KiraError.ProviderUnavailable>(failed.error)
        broker.close()
    }

    @Test fun splitsVolatileSystemSuffixKeepingCachedSystemToolsAndHistoryPrefixIntact() = runTest {
        val engine = MockEngine { respond("", HttpStatusCode.OK) }
        val (broker, creds) = fixtureBroker(engine)
        val adapter = AnthropicMessagesAdapter(broker, creds)
        val req = InferenceRequest(
            route = route,
            account = account,
            systemPrompt = "You are Kira.\n\n## User Profile\n- Speaks Arabic\n\n## Retrieved Memories\n- [m:1] Vegetarian\n\n## Vision Extraction Hint\nExtract receipts.\n\n## Current Time\nSaturday 2026-12-05, 12:30 (timezone UTC).",
            messages = listOf(
                InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("First"))),
                InferenceMessage(MessageRole.ASSISTANT, listOf(InferencePart.Text("Reply")), cacheBreakpoint = true),
                InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("Second"))),
            ),
            tools = listOf(ToolDefinition("search", "Search", buildJsonObject { put("type", "object") })),
            cachePlan = setOf(CacheBreakpoint.SYSTEM, CacheBreakpoint.TOOLS, CacheBreakpoint.HISTORY_PREFIX),
        )

        val body = adapter.buildMessagesRequestBody(req)
        val sysBlocks = body["system"]!!.jsonArray
        assertEquals(1, sysBlocks.size)
        val sysBlock = sysBlocks[0].jsonObject
        assertEquals("You are Kira.\n\n## User Profile\n- Speaks Arabic", sysBlock["text"]!!.jsonPrimitive.content)
        assertNotNull(sysBlock["cache_control"], "stable system block must remain cached")

        val messages = body["messages"]!!.jsonArray
        assertNotNull(
            messages[1].jsonObject["content"]!!.jsonArray.last().jsonObject["cache_control"],
            "HISTORY_PREFIX breakpoint must remain on the stable assistant message before the volatile turn",
        )
        val lastUserBlocks = messages[2].jsonObject["content"]!!.jsonArray
        assertTrue("## Retrieved Memories" in lastUserBlocks[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertTrue("## Vision Extraction Hint" in lastUserBlocks[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertTrue("## Current Time" in lastUserBlocks[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals(null, lastUserBlocks[0].jsonObject["cache_control"])
        assertEquals("Second", lastUserBlocks[1].jsonObject["text"]!!.jsonPrimitive.content)

        // When no user message is present, volatile suffix stays in a second uncached trailing system block.
        val noUserBody = adapter.buildMessagesRequestBody(
            req.copy(messages = listOf(InferenceMessage(MessageRole.ASSISTANT, listOf(InferencePart.Text("Hi"))))),
        )
        val noUserSys = noUserBody["system"]!!.jsonArray
        assertEquals(2, noUserSys.size)
        assertNotNull(noUserSys[0].jsonObject["cache_control"])
        assertEquals(null, noUserSys[1].jsonObject["cache_control"])
        assertTrue("## Current Time" in noUserSys[1].jsonObject["text"]!!.jsonPrimitive.content)
        broker.close()
    }

    @Test fun extendedThinkingEnsuresMaxTokensHeadroomAndOmitsOnForcedToolChoice() = runTest {
        val engine = MockEngine { respond("", HttpStatusCode.OK) }
        val (broker, creds) = fixtureBroker(engine)
        val adapter = AnthropicMessagesAdapter(broker, creds)

        val highThinking = adapter.buildMessagesRequestBody(
            InferenceRequest(
                route = route,
                account = account,
                messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("Solve this")))),
                options = buildJsonObject { put("thinking_budget_tokens", 10_000) },
            ),
        )
        val maxTokens = highThinking["max_tokens"]!!.jsonPrimitive.content.toInt()
        val budgetTokens = highThinking["thinking"]!!.jsonObject["budget_tokens"]!!.jsonPrimitive.content.toInt()
        assertTrue(maxTokens > budgetTokens, "Anthropic requires max_tokens ($maxTokens) > budget_tokens ($budgetTokens)")

        val forcedTool = adapter.buildMessagesRequestBody(
            InferenceRequest(
                route = route,
                account = account,
                messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("Call tool")))),
                tools = listOf(ToolDefinition("search", "Search", buildJsonObject { put("type", "object") })),
                toolChoice = ToolChoice.Required,
                options = buildJsonObject { put("thinking_budget_tokens", 4_096) },
            ),
        )
        assertEquals(null, forcedTool["thinking"], "Anthropic forbids thinking when tool_choice is forced")
        broker.close()
    }

    @Test fun applyCacheControlSkipsTrailingThinkingBlocksAndSplitsAllVolatileMarkers() = runTest {
        val engine = MockEngine { respond("", HttpStatusCode.OK) }
        val (broker, creds) = fixtureBroker(engine)
        val adapter = AnthropicMessagesAdapter(broker, creds)

        val body = adapter.buildMessagesRequestBody(
            InferenceRequest(
                route = route,
                account = account,
                systemPrompt = "Stable instructions\n\n## Step-Budget Continuation\nContinue step 5.",
                messages = listOf(
                    InferenceMessage(
                        MessageRole.ASSISTANT,
                        listOf(
                            InferencePart.Text("Answer text"),
                            InferencePart.ThinkingBlock("Internal thought", "sig_xyz"),
                        ),
                        cacheBreakpoint = true,
                    ),
                    InferenceMessage(
                        MessageRole.ASSISTANT,
                        listOf(InferencePart.ThinkingBlock("Only thought", "sig_only")),
                        cacheBreakpoint = true,
                    ),
                    InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("Next turn"))),
                ),
                cachePlan = setOf(CacheBreakpoint.SYSTEM, CacheBreakpoint.HISTORY_PREFIX),
            ),
        )

        // All 12 unified markers split properly: "## Step-Budget Continuation" moves off stable system prompt.
        val sysBlocks = body["system"]!!.jsonArray
        assertEquals(1, sysBlocks.size)
        assertEquals("Stable instructions", sysBlocks[0].jsonObject["text"]!!.jsonPrimitive.content)

        // Merged assistant blocks: index 0 is text (gets cache_control), index 1 & 2 are thinking (must NOT get cache_control).
        val assistantBlocks = body["messages"]!!.jsonArray[0].jsonObject["content"]!!.jsonArray
        assertNotNull(assistantBlocks[0].jsonObject["cache_control"], "text block before thinking must receive cache_control")
        assertEquals(null, assistantBlocks[1].jsonObject["cache_control"], "thinking block must NEVER receive cache_control")
        assertEquals(null, assistantBlocks[2].jsonObject["cache_control"], "thinking-only message must NEVER receive cache_control")
        broker.close()
    }
}
