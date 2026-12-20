package dev.kira.providers.openai

import dev.kira.core.model.AttachmentId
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
import dev.kira.domain.providers.CredentialResolver
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.EmbedRequest
import dev.kira.domain.providers.EmbedResult
import dev.kira.domain.providers.InferenceEvent
import dev.kira.domain.providers.InferenceMessage
import dev.kira.domain.providers.InferencePart
import dev.kira.domain.providers.InferenceRequest
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.ProviderAccount
import dev.kira.domain.providers.ProviderRoute
import dev.kira.domain.providers.StopReason
import dev.kira.domain.providers.ToolDefinition
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Contract replay tests for the OpenAI Responses adapter (T-R1-PROV-02, AT-PROV-01/05, AT-CHAT-07). */
class OpenAiResponsesAdapterTest {
    private val account = ProviderAccount(
        id = ProviderAccountId("acc-1"),
        label = "OpenAI",
        dialect = Dialect.OPENAI_RESPONSES,
        authKind = AuthKind.API_KEY,
        baseUrl = "https://api.openai.com/v1",
        allowCleartext = false,
        secretRef = SecretRef.provider("acc-1"),
        extraHeaders = emptyMap(),
        enabled = true,
        validatedAt = null,
        createdAt = 1L,
        updatedAt = 1L,
    )

    private val route = ProviderRoute(
        id = RouteId("route-1"),
        accountId = account.id,
        modelId = "gpt-4.1",
        displayName = "GPT-4.1",
        role = ModelRole.MAIN,
        priority = 0,
        enabled = true,
        createdAt = 1L,
        updatedAt = 1L,
    )

    private suspend fun fixtureBroker(engine: MockEngine): Pair<EgressBroker, CredentialResolver> {
        val secrets = InMemorySecretStore().apply { put(SecretRef.provider("acc-1"), "sk-fixture-key".encodeToByteArray()) }
        val policy = DestinationPolicy(
            listOf(AllowedDestination(Origin("https", "api.openai.com", 443), setOf(EgressPurpose.PROVIDER, EgressPurpose.VOICE), label = "OpenAI")),
        )
        return EgressBroker(policy, InMemoryEgressLog(), engines = EngineFactory { engine }) to CredentialResolver(secrets)
    }

    @Test fun streamsTextToolCallsCitationsAndCachedUsageWithStoreFalse() = runTest {
        var capturedAuth: String? = null
        val sse = buildString {
            append("event: response.output_text.delta\n")
            append("""data: {"type":"response.output_text.delta","delta":"Hello "}""" + "\n\n")
            append("event: response.output_text.delta\n")
            append("""data: {"type":"response.output_text.delta","delta":"world"}""" + "\n\n")
            append("event: response.output_text.annotation.added\n")
            append("""data: {"type":"response.output_text.annotation.added","annotation":{"type":"url_citation","title":"Docs","url":"https://example.com"}}""" + "\n\n")
            append("event: response.output_item.added\n")
            append("""data: {"type":"response.output_item.added","item":{"id":"fc_1","type":"function_call","call_id":"call_1","name":"note_create"}}""" + "\n\n")
            append("event: response.function_call_arguments.delta\n")
            append("""data: {"type":"response.function_call_arguments.delta","item_id":"fc_1","delta":"{\"title\":\"Hi\"}"}""" + "\n\n")
            append("event: response.function_call_arguments.done\n")
            append("""data: {"type":"response.function_call_arguments.done","item_id":"fc_1"}""" + "\n\n")
            append("event: response.completed\n")
            append("""data: {"type":"response.completed","response":{"usage":{"input_tokens":1200,"input_tokens_details":{"cached_tokens":900},"output_tokens":45}}}""" + "\n\n")
        }
        val engine = MockEngine { req ->
            capturedAuth = req.headers[HttpHeaders.Authorization]
            respond(sse, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/event-stream"))
        }
        val (broker, creds) = fixtureBroker(engine)
        val adapter = OpenAiResponsesAdapter(broker, creds)

        val request = InferenceRequest(
            route = route,
            account = account,
            systemPrompt = "Be concise.",
            messages = listOf(
                InferenceMessage(
                    MessageRole.USER,
                    listOf(
                        InferencePart.Text("Summarize this PDF"),
                        InferencePart.Attachment(AttachmentId("abc"), "application/pdf", "doc.pdf", base64Data = "JVBERi0x"),
                    ),
                ),
            ),
            tools = listOf(ToolDefinition("note_create", "Create note", buildJsonObject { put("type", "object") })),
            promptCacheKey = "chat-42",
            enableWebSearch = true,
        )

        // Verify request payload invariants (store=false, prompt_cache_key)
        val body = adapter.buildResponsesRequestBody(request)
        assertFalse(body["store"]!!.jsonPrimitive.boolean)
        assertEquals("chat-42", body["prompt_cache_key"]!!.jsonPrimitive.content)

        val events = adapter.stream(request).toList()
        assertEquals("Bearer sk-fixture-key", capturedAuth)
        assertEquals("Hello world", events.filterIsInstance<InferenceEvent.TextDelta>().joinToString("") { it.text })
        assertEquals(1, events.filterIsInstance<InferenceEvent.Citation>().size)
        assertEquals("note_create", events.filterIsInstance<InferenceEvent.ToolCallStart>().single().name)
        assertEquals("{\"title\":\"Hi\"}", events.filterIsInstance<InferenceEvent.ToolCallArgsDelta>().single().argsDelta)
        assertEquals(1, events.filterIsInstance<InferenceEvent.ToolCallEnd>().size)
        val usage = events.filterIsInstance<InferenceEvent.Usage>().single().usage
        assertEquals(1200L, usage.inputTokens)
        assertEquals(900L, usage.cachedInputTokens)
        assertEquals(45L, usage.outputTokens)
        assertEquals(StopReason.TOOL_USE, events.filterIsInstance<InferenceEvent.Completed>().single().stopReason)
        broker.close()
    }

    @Test fun mapsQuotaRateLimitAndAuthErrors() = runTest {
        val engine = MockEngine { req ->
            when (req.url.encodedPath) {
                "/v1/models" -> respond("""{"error":{"code":"invalid_api_key"}}""", HttpStatusCode.Unauthorized)
                "/v1/responses" -> respond("""{"error":{"code":"insufficient_quota"}}""", HttpStatusCode.TooManyRequests)
                else -> respond("", HttpStatusCode.InternalServerError)
            }
        }
        val (broker, creds) = fixtureBroker(engine)
        val adapter = OpenAiResponsesAdapter(broker, creds)

        val models = adapter.listModels(account)
        assertIs<Outcome.Failure>(models)
        assertIs<KiraError.Auth>(models.error)

        val events = adapter.stream(
            InferenceRequest(route, account, messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("hi"))))),
        ).toList()
        val failed = events.single() as InferenceEvent.Failed
        assertIs<KiraError.Quota>(failed.error)
        broker.close()
    }

    @Test fun embeddingsTranscriptionAndRealtimeSecretMintingWork() = runTest {
        val engine = MockEngine { req ->
            when (req.url.encodedPath) {
                "/v1/embeddings" -> respond(
                    """{"data":[{"index":0,"embedding":[0.25,-0.5,0.75]}],"usage":{"prompt_tokens":6}}""",
                    HttpStatusCode.OK,
                )
                "/v1/audio/transcriptions" -> respond("""{"text":"مرحبا كيرا"}""", HttpStatusCode.OK)
                "/v1/realtime/client_secrets" -> respond("""{"value":"ek_ephemeral_123","expires_at":1800000000}""", HttpStatusCode.OK)
                else -> respond("", HttpStatusCode.NotFound)
            }
        }
        val (broker, creds) = fixtureBroker(engine)
        val adapter = OpenAiResponsesAdapter(broker, creds)
        val embed = adapter.embed(EmbedRequest(route.copy(modelId = "text-embedding-3-small"), account, listOf("hello"), dimensions = 512))
        assertIs<Outcome.Success<EmbedResult>>(embed)
        assertEquals(3, embed.value.vectors.single().size)
        assertEquals(6L, embed.value.usage.inputTokens)

        val transcript = OpenAiTranscription(broker, creds).transcribe(account, "gpt-4o-mini-transcribe", byteArrayOf(1, 2, 3), "voice.m4a", "audio/mp4")
        assertIs<Outcome.Success<String>>(transcript)
        assertEquals("مرحبا كيرا", transcript.value)

        val secret = OpenAiRealtimeSecrets(broker, creds).mint(account, "gpt-realtime-mini", voice = "marin")
        assertIs<Outcome.Success<RealtimeClientSecret>>(secret)
        assertEquals("ek_ephemeral_123", secret.value.value)
        assertTrue(secret.value.expiresAtEpochSeconds > 0)
        broker.close()
    }

    @Test fun truncatedStreamWithoutCompletedFailsWithNetworkError() = runTest {
        val truncatedSse = buildString {
            append("event: response.output_text.delta\n")
            append("""data: {"type":"response.output_text.delta","delta":"Half "}""" + "\n\n")
            append("event: response.output_text.delta\n")
            append("""data: {"type":"response.output_text.delta","delta":"reply"}""" + "\n\n")
        }
        val engine = MockEngine {
            respond(truncatedSse, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/event-stream"))
        }
        val (broker, creds) = fixtureBroker(engine)
        val adapter = OpenAiResponsesAdapter(broker, creds)
        val events = adapter.stream(
            InferenceRequest(route, account, messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("hi"))))),
        ).toList()
        assertTrue(events.filterIsInstance<InferenceEvent.Completed>().isEmpty(), "truncated stream must NOT emit Completed")
        val failed = events.filterIsInstance<InferenceEvent.Failed>().single()
        assertIs<KiraError.Network>(failed.error)
        broker.close()
    }

    @Test fun reasoningModelOmitsTemperatureAndRequestsSummaryAndEncryptedContent() = runTest {
        val engine = MockEngine { respond("", HttpStatusCode.OK) }
        val (broker, creds) = fixtureBroker(engine)
        val adapter = OpenAiResponsesAdapter(broker, creds)
        val reasoningRoute = route.copy(modelId = "o3-mini")
        val req = InferenceRequest(
            route = reasoningRoute,
            account = account,
            messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("Solve")))),
            temperature = 0.0,
            enableWebSearch = true,
        )
        val body = adapter.buildResponsesRequestBody(req)
        assertFalse(body.containsKey("temperature"), "reasoning models reject temperature")
        assertEquals("auto", body["reasoning"]!!.jsonObject["summary"]!!.jsonPrimitive.content)
        assertTrue("reasoning.encrypted_content" in body["include"].toString())
        assertTrue(""""type":"web_search"""" in body["tools"].toString())
        assertFalse(body.containsKey("service_tier"), "no tier unless the caller asks")
        val priority = adapter.buildResponsesRequestBody(
            req.copy(options = kotlinx.serialization.json.buildJsonObject { put(OpenAiResponsesAdapter.SERVICE_TIER, kotlinx.serialization.json.JsonPrimitive("priority")) }),
        )
        assertEquals("priority", priority["service_tier"]!!.jsonPrimitive.content)
        broker.close()
    }

    @Test fun toolsAreStrictOnlyWhenOpenAiAcceptsTheirSchema() = runTest {
        val engine = MockEngine { respond("", HttpStatusCode.OK) }
        val (broker, creds) = fixtureBroker(engine)
        val adapter = OpenAiResponsesAdapter(broker, creds)
        // OpenAI rejects the whole request (HTTP 400) for a strict schema with an optional property or without
        // additionalProperties=false, so such a tool goes out non-strict.
        val optionalArgument = Json.parseToJsonElement(
            """{"type":"object","properties":{"query":{"type":"string"},"limit":{"type":"integer"}},"required":["query"]}""",
        ).jsonObject
        val compliant = Json.parseToJsonElement(
            """{"type":"object","properties":{"expression":{"type":"string"}},"required":["expression"],"additionalProperties":false}""",
        ).jsonObject
        val req = InferenceRequest(
            route = route,
            account = account,
            messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("Hi")))),
            tools = listOf(
                ToolDefinition("search", "Search", optionalArgument),
                ToolDefinition("calculator", "Calculate", compliant),
                ToolDefinition("loose", "Opted out", compliant, strict = false),
            ),
        )
        val tools = adapter.buildResponsesRequestBody(req)["tools"]!!.jsonArray.associate {
            it.jsonObject["name"]!!.jsonPrimitive.content to it.jsonObject["strict"]!!.jsonPrimitive.boolean
        }
        assertEquals(mapOf("search" to false, "calculator" to true, "loose" to false), tools)
        broker.close()
    }

    @Test fun splitsVolatileSystemSuffixOutOfInstructionsOntoLatestUserMessageForPrefixCaching() = runTest {
        val engine = MockEngine { respond("", HttpStatusCode.OK) }
        val (broker, creds) = fixtureBroker(engine)
        val adapter = OpenAiResponsesAdapter(broker, creds)
        val req = InferenceRequest(
            route = route,
            account = account,
            systemPrompt = "You are Kira.\n\n## User Profile\n- Likes espresso\n\n## Retrieved Memories\n- [m:1] Lives in Cairo\n\n## Vision Extraction Hint\nExtract receipts.\n\n## Current Time\nSaturday 2026-12-05, 12:30 (timezone UTC).",
            messages = listOf(
                InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("First"))),
                InferenceMessage(MessageRole.ASSISTANT, listOf(InferencePart.Text("Reply"))),
                InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("Second"))),
            ),
            promptCacheKey = "chat-cache-1",
        )
        val body = adapter.buildResponsesRequestBody(req)
        val instructions = body["instructions"]!!.jsonPrimitive.content
        assertEquals("You are Kira.\n\n## User Profile\n- Likes espresso", instructions)
        assertFalse("## Current Time" in instructions)
        assertFalse("## Retrieved Memories" in instructions)
        assertFalse("## Vision Extraction Hint" in instructions)
        val input = body["input"]!!.jsonArray
        val lastUserContent = input[2].jsonObject["content"]!!.jsonArray
        val volatileBlock = lastUserContent[0].jsonObject["text"]!!.jsonPrimitive.content
        assertTrue("## Retrieved Memories" in volatileBlock && "## Vision Extraction Hint" in volatileBlock && "## Current Time" in volatileBlock)
        assertEquals("Second", lastUserContent[1].jsonObject["text"]!!.jsonPrimitive.content)
        broker.close()
    }
}
