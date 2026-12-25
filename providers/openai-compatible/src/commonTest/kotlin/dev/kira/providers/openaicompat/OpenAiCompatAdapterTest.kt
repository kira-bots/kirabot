package dev.kira.providers.openaicompat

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
import dev.kira.domain.providers.DecisionAnswer
import dev.kira.domain.providers.DecisionQuestion
import dev.kira.domain.providers.DecisionRequest
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.InferenceEvent
import dev.kira.domain.providers.InferenceMessage
import dev.kira.domain.providers.InferencePart
import dev.kira.domain.providers.InferenceRequest
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.ProviderAccount
import dev.kira.domain.providers.ProviderRoute
import dev.kira.domain.providers.RemoteModel
import dev.kira.domain.providers.RemoteModelKind
import dev.kira.domain.providers.StopReason
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Contract replay tests for OpenAI-compatible & OpenRouter adapter (T-R1-PROV-05, AT-PROV-01/03). */
class OpenAiCompatAdapterTest {
    private val openRouterAccount = ProviderAccount(
        id = ProviderAccountId("acc-or"),
        label = "OpenRouter",
        dialect = Dialect.OPENAI_CHAT_COMPAT,
        authKind = AuthKind.OPENROUTER_PKCE,
        baseUrl = "https://openrouter.ai/api/v1",
        allowCleartext = false,
        secretRef = SecretRef.provider("acc-or"),
        extraHeaders = emptyMap(),
        enabled = true,
        validatedAt = null,
        createdAt = 1L,
        updatedAt = 1L,
    )

    private val localAccount = ProviderAccount(
        id = ProviderAccountId("acc-local"),
        label = "llama.cpp",
        dialect = Dialect.OPENAI_CHAT_COMPAT,
        authKind = AuthKind.LOCAL_NONE,
        baseUrl = "http://127.0.0.1:8080/v1",
        allowCleartext = true,
        secretRef = null,
        extraHeaders = emptyMap(),
        enabled = true,
        validatedAt = null,
        createdAt = 1L,
        updatedAt = 1L,
    )

    private val route = ProviderRoute(
        id = RouteId("route-or"),
        accountId = openRouterAccount.id,
        modelId = "openai/gpt-4.1-mini",
        displayName = "GPT-4.1 mini",
        role = ModelRole.FAST,
        priority = 0,
        enabled = true,
        createdAt = 1L,
        updatedAt = 1L,
    )

    @Test fun openRouterSendsAttributionHeadersStreamsReasoningToolsAndUsage() = runTest {
        var referer: String? = null
        var title: String? = null
        val sse = buildString {
            append("""data: {"choices":[{"delta":{"reasoning_content":"Step 1","content":"Answer"}}]}""" + "\n\n")
            append("""data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_9","type":"function","function":{"name":"calc","arguments":"{\"expr\":"}}]}}]}""" + "\n\n")
            append("""data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\"2+2\"}"}}]},"finish_reason":"tool_calls"}]}""" + "\n\n")
            append("""data: {"choices":[],"usage":{"prompt_tokens":300,"prompt_tokens_details":{"cached_tokens":100},"completion_tokens":20}}""" + "\n\n")
            append("data: [DONE]\n\n")
        }
        val engine = MockEngine { req ->
            referer = req.headers["HTTP-Referer"]
            title = req.headers["X-Title"]
            respond(sse, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/event-stream"))
        }
        val secrets = InMemorySecretStore().apply { put(SecretRef.provider("acc-or"), "sk-or-test".encodeToByteArray()) }
        val policy = DestinationPolicy(
            listOf(AllowedDestination(Origin("https", "openrouter.ai", 443), setOf(EgressPurpose.PROVIDER), label = "OpenRouter")),
        )
        val broker = EgressBroker(policy, InMemoryEgressLog(), engines = EngineFactory { engine })
        val adapter = OpenAiCompatAdapter(broker, CredentialResolver(secrets))

        val events = adapter.stream(
            InferenceRequest(route, openRouterAccount, messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("2+2?"))))),
        ).toList()

        assertNull(referer, "HTTP-Referer should not send an unconfirmed hard-coded domain by default")
        assertEquals(OpenAiCompatAdapter.OPENROUTER_TITLE, title)
        assertEquals("Step 1", events.filterIsInstance<InferenceEvent.ReasoningSummaryDelta>().single().text)
        assertEquals("Answer", events.filterIsInstance<InferenceEvent.TextDelta>().single().text)
        assertEquals("calc", events.filterIsInstance<InferenceEvent.ToolCallStart>().single().name)
        assertEquals("""{"expr":"2+2"}""", events.filterIsInstance<InferenceEvent.ToolCallArgsDelta>().joinToString("") { it.argsDelta })
        assertEquals(1, events.filterIsInstance<InferenceEvent.ToolCallEnd>().size)
        val usage = events.filterIsInstance<InferenceEvent.Usage>().single().usage
        assertEquals(300L, usage.inputTokens)
        assertEquals(100L, usage.cachedInputTokens)
        assertEquals(20L, usage.outputTokens)
        assertEquals(StopReason.TOOL_USE, events.filterIsInstance<InferenceEvent.Completed>().single().stopReason)
        broker.close()
    }

    @Test fun localServerWorksWithoutKeyAndListsModels() = runTest {
        val engine = MockEngine { req ->
            when (req.url.encodedPath) {
                "/v1/models" -> respond(
                    """{"data":[{"id":"qwen2.5-7b-instruct","context_length":32768,"supported_parameters":["tools","response_format"]}]}""",
                    HttpStatusCode.OK,
                )
                else -> respond("", HttpStatusCode.NotFound)
            }
        }
        val policy = DestinationPolicy(
            listOf(AllowedDestination(Origin("http", "127.0.0.1", 8080), setOf(EgressPurpose.PROVIDER), allowCleartext = true, label = "Local")),
        )
        val broker = EgressBroker(policy, InMemoryEgressLog(), engines = EngineFactory { engine })
        val adapter = OpenAiCompatAdapter(broker, CredentialResolver(InMemorySecretStore()))
        val models = adapter.listModels(localAccount)
        assertIs<Outcome.Success<List<RemoteModel>>>(models)
        assertEquals("qwen2.5-7b-instruct", models.value.single().id)
        assertEquals(true, models.value.single().capabilities?.tools)
        broker.close()
    }

    @Test fun truncatedStreamWithoutDoneOrFinishReasonFails() = runTest {
        val truncatedSse = """data: {"choices":[{"delta":{"content":"Cut off"}}]}""" + "\n\n"
        val engine = MockEngine { respond(truncatedSse, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/event-stream")) }
        val policy = DestinationPolicy(
            listOf(AllowedDestination(Origin("http", "127.0.0.1", 8080), setOf(EgressPurpose.PROVIDER), allowCleartext = true, label = "Local")),
        )
        val broker = EgressBroker(policy, InMemoryEgressLog(), engines = EngineFactory { engine })
        val adapter = OpenAiCompatAdapter(broker, CredentialResolver(InMemorySecretStore()))
        val events = adapter.stream(
            InferenceRequest(route.copy(accountId = localAccount.id), localAccount, messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("hi"))))),
        ).toList()
        assertTrue(events.filterIsInstance<InferenceEvent.Completed>().isEmpty())
        assertIs<KiraError.Network>(events.filterIsInstance<InferenceEvent.Failed>().single().error)
        broker.close()
    }

    // #112: an error reported inside a stream that already started is a failure, even when [DONE] follows.
    @Test fun anErrorInsideAStartedStreamFailsTheReply() = runTest {
        val streams = listOf(
            buildString {
                append("""data: {"choices":[{"delta":{"content":"Partial"}}]}""" + "\n\n")
                append("""data: {"error":{"code":502,"message":"upstream provider error"},"choices":[{"delta":{},"finish_reason":"error"}]}""" + "\n\n")
                append("data: [DONE]\n\n")
            },
            buildString {
                append("""data: {"choices":[{"delta":{"content":"Partial"}}]}""" + "\n\n")
                append("""data: {"choices":[{"delta":{},"finish_reason":"error"}]}""" + "\n\n")
                append("data: [DONE]\n\n")
            },
            buildString {
                append("""data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"calc","arguments":"{"}}]}}]}""" + "\n\n")
                append("""data: {"error":{"code":429,"message":"rate limited"}}""" + "\n\n")
                append("data: [DONE]\n\n")
            },
        )
        for (sse in streams) {
            val (adapter, broker) = localAdapter(sse)
            val events = adapter.stream(
                InferenceRequest(localRoute, localAccount, messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("hi"))))),
            ).toList()
            assertTrue(events.none { it is InferenceEvent.Completed }, "no completion after a stream error: $events")
            assertTrue(events.none { it is InferenceEvent.ToolCallEnd }, "no started call is finished: $events")
            assertEquals(1, events.count { it is InferenceEvent.Failed })
            broker.close()
        }
    }

    // #110: a PDF and a recording the mapper sends as bytes reach the server as bytes, not only as their text.
    @Test fun pdfAndAudioAttachmentsAreSentAsContentParts() = runTest {
        val (adapter, broker) = localAdapter("data: [DONE]\n\n")
        val body = adapter.buildChatCompletionsRequestBody(
            InferenceRequest(
                localRoute,
                localAccount,
                messages = listOf(
                    InferenceMessage(
                        MessageRole.USER,
                        listOf(
                            InferencePart.Text("What do these say?"),
                            InferencePart.Attachment(AttachmentId("p1"), "application/pdf", "brief.pdf", base64Data = "UERG"),
                            InferencePart.Attachment(AttachmentId("a1"), "audio/x-wav", "memo.wav", base64Data = "UklGRg=="),
                        ),
                    ),
                ),
            ),
        )
        val content = body["messages"]!!.jsonArray.single().jsonObject["content"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("text", "file", "input_audio"), content.map { it["type"]!!.jsonPrimitive.content })
        val file = content[1]["file"]!!.jsonObject
        assertEquals("brief.pdf", file["filename"]!!.jsonPrimitive.content)
        assertEquals("data:application/pdf;base64,UERG", file["file_data"]!!.jsonPrimitive.content)
        val audio = content[2]["input_audio"]!!.jsonObject
        assertEquals("UklGRg==", audio["data"]!!.jsonPrimitive.content)
        assertEquals("wav", audio["format"]!!.jsonPrimitive.content)
        broker.close()
    }

    private fun localAdapter(sse: String): Pair<OpenAiCompatAdapter, EgressBroker> {
        val engine = MockEngine { respond(sse, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/event-stream")) }
        val policy = DestinationPolicy(
            listOf(AllowedDestination(Origin("http", "127.0.0.1", 8080), setOf(EgressPurpose.PROVIDER), allowCleartext = true, label = "Local")),
        )
        val broker = EgressBroker(policy, InMemoryEgressLog(), engines = EngineFactory { engine })
        return OpenAiCompatAdapter(broker, CredentialResolver(InMemorySecretStore())) to broker
    }

    private val localRoute = route.copy(accountId = localAccount.id, modelId = "gemini-3.5-flash-lite")

    // Gemini's OpenAI-compatible endpoint (live Android run 46799563730): a Gemini 3 function call carries a thought
    // signature in extra_content.google, and the follow-up request is refused with HTTP 400 unless it is sent back.
    @Test fun aGeminiThoughtSignatureOnAStreamedToolCallIsKept() = runTest {
        val sse = buildString {
            append("""data: {"choices":[{"delta":{"role":"assistant","tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"memory_save","arguments":"{\"text\":\"teal\"}"},"extra_content":{"google":{"thought_signature":"sig-A"}}}]},"finish_reason":"tool_calls"}]}""" + "\n\n")
            append("data: [DONE]\n\n")
        }
        val (adapter, broker) = localAdapter(sse)
        val events = adapter.stream(
            InferenceRequest(localRoute, localAccount, messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("Remember teal"))))),
        ).toList()
        assertEquals("sig-A", events.filterIsInstance<InferenceEvent.ToolCallStart>().single().thoughtSignature)
        assertEquals("sig-A", events.filterIsInstance<InferenceEvent.ToolCallEnd>().single().thoughtSignature)
        broker.close()
    }

    @Test fun aSignatureThatArrivesAfterTheCallStartedIsReportedAtItsEnd() = runTest {
        val sse = buildString {
            append("""data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"calc","arguments":"{"}}]}}]}""" + "\n\n")
            append("""data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"}"},"extra_content":{"google":{"thought_signature":"sig-late"}}}]},"finish_reason":"tool_calls"}]}""" + "\n\n")
            append("data: [DONE]\n\n")
        }
        val (adapter, broker) = localAdapter(sse)
        val events = adapter.stream(
            InferenceRequest(localRoute, localAccount, messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("2+2?"))))),
        ).toList()
        assertNull(events.filterIsInstance<InferenceEvent.ToolCallStart>().single().thoughtSignature)
        assertEquals("sig-late", events.filterIsInstance<InferenceEvent.ToolCallEnd>().single().thoughtSignature)
        broker.close()
    }

    // Live Android run 46801334517: "remember two things" made Gemini call memory_save twice in one step. Its
    // OpenAI-compatible stream gave both calls the same index, so the second call's arguments were appended to the first
    // and the follow-up request was refused with HTTP 400. A new id is a new call, whatever its index.
    @Test fun parallelCallsStreamedWithTheSameIndexStayApart() = runTest {
        val sse = buildString {
            append("""data: {"choices":[{"delta":{"role":"assistant","tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"memory_save","arguments":"{\"text\":\"teal\"}"},"extra_content":{"google":{"thought_signature":"sig-A"}}}]}}]}""" + "\n\n")
            append("""data: {"choices":[{"delta":{"tool_calls":[{"id":"call_2","type":"function","function":{"name":"memory_save","arguments":"{\"text\":\"Cairo\"}"}}]},"finish_reason":"tool_calls"}]}""" + "\n\n")
            append("data: [DONE]\n\n")
        }
        val (adapter, broker) = localAdapter(sse)
        val events = adapter.stream(
            InferenceRequest(localRoute, localAccount, messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("Remember two things"))))),
        ).toList()
        assertEquals(listOf("call_1", "call_2"), events.filterIsInstance<InferenceEvent.ToolCallStart>().map { it.callId })
        val args = events.filterIsInstance<InferenceEvent.ToolCallArgsDelta>().groupBy({ it.callId }, { it.argsDelta })
        assertEquals(listOf("{\"text\":\"teal\"}"), args["call_1"])
        assertEquals(listOf("{\"text\":\"Cairo\"}"), args["call_2"])
        val ends = events.filterIsInstance<InferenceEvent.ToolCallEnd>()
        assertEquals(listOf("call_1", "call_2"), ends.map { it.callId })
        assertEquals(listOf("sig-A", null), ends.map { it.thoughtSignature })
        assertEquals(StopReason.TOOL_USE, events.filterIsInstance<InferenceEvent.Completed>().single().stopReason)
        broker.close()
    }

    // The usual OpenAI shape: the id only on a call's first delta, later deltas carry just the index.
    @Test fun argumentDeltasWithoutAnIdContinueTheCallAtTheirIndex() = runTest {
        val sse = buildString {
            append("""data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_a","type":"function","function":{"name":"calc","arguments":"{\"x\":"}},{"index":1,"id":"call_b","type":"function","function":{"name":"calc","arguments":"{\"x\":"}}]}}]}""" + "\n\n")
            append("""data: {"choices":[{"delta":{"tool_calls":[{"index":1,"function":{"arguments":"2}"}},{"index":0,"function":{"arguments":"1}"}}]},"finish_reason":"tool_calls"}]}""" + "\n\n")
            append("data: [DONE]\n\n")
        }
        val (adapter, broker) = localAdapter(sse)
        val events = adapter.stream(
            InferenceRequest(localRoute, localAccount, messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("1 and 2"))))),
        ).toList()
        val args = events.filterIsInstance<InferenceEvent.ToolCallArgsDelta>().groupBy({ it.callId }, { it.argsDelta })
        assertEquals("{\"x\":1}", args["call_a"]!!.joinToString(""))
        assertEquals("{\"x\":2}", args["call_b"]!!.joinToString(""))
        assertEquals(listOf("call_a", "call_b"), events.filterIsInstance<InferenceEvent.ToolCallEnd>().map { it.callId })
        broker.close()
    }

    @Test fun aToolCallIsSentBackWithItsThoughtSignatureAndOthersWithout() = runTest {
        val (adapter, broker) = localAdapter("")
        val body = adapter.buildChatCompletionsRequestBody(
            InferenceRequest(
                localRoute,
                localAccount,
                messages = listOf(
                    InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("Remember teal"))),
                    InferenceMessage(
                        MessageRole.ASSISTANT,
                        listOf(
                            InferencePart.ToolCall("call_1", "memory_save", "{}", thoughtSignature = "sig-A"),
                            InferencePart.ToolCall("call_2", "calc", "{}"),
                        ),
                    ),
                    InferenceMessage(MessageRole.TOOL, listOf(InferencePart.ToolResult("call_1", "memory_save", "ok"), InferencePart.ToolResult("call_2", "calc", "4"))),
                ),
            ),
        ).toString()
        assertTrue(""""id":"call_1","type":"function","function":{"name":"memory_save","arguments":"{}"},"extra_content":{"google":{"thought_signature":"sig-A"}}""" in body, body)
        assertTrue(""""id":"call_2","type":"function","function":{"name":"calc","arguments":"{}"}}""" in body, body)
        broker.close()
    }

    @Test fun openCodeGoAlwaysSendsSessionHeaderAndSplitsAllVolatileSystemSections() = runTest {
        val capturedHeaders = mutableListOf<Map<String, String>>()
        val sse = """data: {"choices":[{"delta":{"content":"ok"},"finish_reason":"stop"}]}""" + "\n\n" + "data: [DONE]\n\n"
        val mock = MockEngine { req ->
            capturedHeaders += req.headers.entries().associate { it.key.lowercase() to it.value.joinToString(",") }
            respond(sse, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/event-stream"))
        }
        val secrets = InMemorySecretStore().apply { put(SecretRef.provider("acc-oc"), "sk-oc-test".encodeToByteArray()) }
        val policy = DestinationPolicy(
            listOf(AllowedDestination(Origin("https", "opencode.ai", 443), setOf(EgressPurpose.PROVIDER), label = "OpenCode Go")),
        )
        val broker = EgressBroker(policy, InMemoryEgressLog(), engines = EngineFactory { mock })
        val account = ProviderAccount(
            id = ProviderAccountId("acc-oc"),
            label = "OpenCode Go",
            dialect = Dialect.OPENAI_CHAT_COMPAT,
            authKind = AuthKind.API_KEY,
            baseUrl = "https://opencode.ai/inference/go/openai/v1",
            allowCleartext = false,
            secretRef = SecretRef.provider("acc-oc"),
            extraHeaders = emptyMap(),
            enabled = true,
            validatedAt = null,
            createdAt = 1L,
            updatedAt = 1L,
        )
        val ocRoute = ProviderRoute(
            id = RouteId("r-oc"),
            accountId = account.id,
            modelId = "deepseek-v4.1-flash",
            displayName = "DeepSeek V4.1 Flash",
            role = ModelRole.MAIN,
            priority = 0,
            enabled = true,
            createdAt = 1L,
            updatedAt = 1L,
        )
        val adapter = OpenAiCompatAdapter(broker, CredentialResolver(secrets))

        // 1. Auxiliary request with promptCacheKey == null still sends fallback x-opencode-session and User-Agent.
        adapter.stream(
            InferenceRequest(ocRoute, account, messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("hi"))))),
        ).toList()
        assertEquals("kira-acc-oc", capturedHeaders.last()["x-opencode-session"])
        assertEquals(OpenAiCompatAdapter.OPENCODE_USER_AGENT, capturedHeaders.last()["user-agent"])

        // 2. Chat request with promptCacheKey sends that exact session ID.
        adapter.stream(
            InferenceRequest(
                ocRoute,
                account,
                messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("hi")))),
                promptCacheKey = "chat-42",
            ),
        ).toList()
        assertEquals("chat-42", capturedHeaders.last()["x-opencode-session"])

        // 3. Volatile Memory Note, Vision Extraction Hint, and Current Time suffixes move out of system onto the latest user message.
        val body = adapter.buildChatCompletionsRequestBody(
            InferenceRequest(
                ocRoute,
                account,
                systemPrompt = "You are Kira.\n\n## Memory Note\nNo stored memory matched.\n\n## Vision Extraction Hint\nExtract receipt fields.\n\n## Current Time\nSaturday 2026-12-19, 01:00 (timezone UTC).",
                messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("What is my favorite coffee?")))),
            ),
        )
        val messages = body["messages"]!!.jsonArray
        assertEquals("system", messages[0].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("You are Kira.", messages[0].jsonObject["content"]!!.jsonPrimitive.content)
        val userText = messages[1].jsonObject["content"]!!.jsonPrimitive.content
        assertTrue("## Memory Note" in userText && "## Vision Extraction Hint" in userText && "## Current Time" in userText && "favorite coffee" in userText, userText)
        broker.close()
    }

    @Test fun openCodeGoDiscoversDecisionModelsAndCallsSystemOneWireFormat() = runTest {
        var capturedUrl: String? = null
        var capturedAuth: String? = null
        var capturedBody: String? = null
        val mockEngine = MockEngine { request ->
            val url = request.url.toString()
            when {
                url.endsWith("/models") -> respond(
                    content = """
                        {
                          "data": [
                            {"id": "deepseek-v4.1-flash", "name": "DeepSeek V4.1 Flash", "type": "chat"},
                            {
                              "id": "gemini-decision-2",
                              "name": "Gemini Decision 2",
                              "type": "decision",
                              "recommended_api": "systemone",
                              "api": {
                                "systemone": {
                                  "base_url": "https://opencode.ai/inference/go/systemone/v1"
                                }
                              },
                              "pricing": {"input": 0.5}
                            },
                            {
                              "id": "jev-1.16",
                              "name": "Jev 1.16",
                              "type": "decision"
                            }
                          ]
                        }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                )
                url.endsWith("/systemone") -> {
                    capturedUrl = url
                    capturedAuth = request.headers[HttpHeaders.Authorization]
                    capturedBody = (request.body as? TextContent)?.text
                    respond(
                        content = """
                            {
                              "model": "gemini-decision-2",
                              "answers": {
                                "needs_web_search": {"type": "noul", "noul": 0.92},
                                "route_intent": {"type": "choice", "choice": "web_lookup", "probabilities": {"web_lookup": 0.91, "direct": 0.09}, "confidence": 0.91}
                              },
                              "usage": {"input_tokens": 210, "output_tokens": 0, "cost": 0.000105}
                            }
                        """.trimIndent(),
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }
                else -> respond("{}", HttpStatusCode.NotFound)
            }
        }
        val broker = EgressBroker(
            DestinationPolicy(
                listOf(AllowedDestination(Origin("https", "opencode.ai", 443), setOf(EgressPurpose.PROVIDER), label = "OpenCode Go")),
            ),
            InMemoryEgressLog(),
            engines = EngineFactory { mockEngine },
        )
        val secrets = InMemorySecretStore()
        secrets.put(SecretRef.provider("acc-oc-dec"), "oc-secret-key".encodeToByteArray())
        val account = ProviderAccount(
            id = ProviderAccountId("acc-oc-dec"),
            label = "OpenCode Go",
            dialect = Dialect.OPENAI_CHAT_COMPAT,
            authKind = AuthKind.API_KEY,
            baseUrl = "https://opencode.ai/inference/go/openai/v1",
            allowCleartext = false,
            secretRef = SecretRef.provider("acc-oc-dec"),
            extraHeaders = emptyMap(),
            enabled = true,
            validatedAt = null,
            createdAt = 1L,
            updatedAt = 1L,
        )
        val adapter = OpenAiCompatAdapter(broker, CredentialResolver(secrets))

        val listed = assertIs<Outcome.Success<List<RemoteModel>>>(adapter.listModels(account)).value
        val chatModel = listed.first { it.id == "deepseek-v4.1-flash" }
        val decModel = listed.first { it.id == "gemini-decision-2" }
        val jevModel = listed.first { it.id == "jev-1.16" }
        assertEquals(RemoteModelKind.CHAT, chatModel.kind)
        assertEquals(RemoteModelKind.DECISION, decModel.kind)
        assertTrue(decModel.capabilities?.decision == true)
        assertEquals("https://opencode.ai/inference/go/systemone/v1", decModel.decisionBaseUrl)
        assertEquals(RemoteModelKind.DECISION, jevModel.kind)

        val decided = assertIs<Outcome.Success<dev.kira.domain.providers.DecisionResult>>(
            adapter.decide(
                DecisionRequest(
                    account = account,
                    modelId = "gemini-decision-2",
                    stateText = "User message: latest Kotlin 2.2 release notes",
                    questions = mapOf(
                        "needs_web_search" to DecisionQuestion.Noul(
                            instructions = "Does this need live open-web search?",
                            trueDescription = "Needs web",
                            falseDescription = "No web needed",
                        ),
                        "route_intent" to DecisionQuestion.Choice(
                            instructions = "Best route",
                            criteria = mapOf("web_lookup" to "Needs web", "direct" to "Direct chat"),
                        ),
                    ),
                    apiBaseUrl = decModel.decisionBaseUrl,
                ),
            ),
        ).value

        assertEquals("https://opencode.ai/inference/go/systemone/v1/systemone", capturedUrl)
        assertEquals("Bearer oc-secret-key", capturedAuth)
        val reqJson = Json.parseToJsonElement(capturedBody!!).jsonObject
        assertEquals("gemini-decision-2", reqJson["model"]!!.jsonPrimitive.content)
        assertTrue(reqJson["state"]!!.jsonPrimitive.content.contains("Kotlin 2.2"))
        val qWeb = reqJson["questions"]!!.jsonObject["needs_web_search"]!!.jsonObject
        assertEquals("noul", qWeb["type"]!!.jsonPrimitive.content)
        assertEquals("Needs web", qWeb["criteria"]!!.jsonObject["true"]!!.jsonPrimitive.content)
        assertEquals("No web needed", qWeb["criteria"]!!.jsonObject["false"]!!.jsonPrimitive.content)

        val webAns = assertIs<DecisionAnswer.Noul>(decided.answers["needs_web_search"])
        assertEquals(0.92, webAns.probability)
        val intentAns = assertIs<DecisionAnswer.Choice>(decided.answers["route_intent"])
        assertEquals("web_lookup", intentAns.choice)
        assertEquals(210L, decided.usage?.inputTokens)
        assertEquals(105L, decided.costMicrosOverride)
        broker.close()
    }

    @Test fun streamStartLogsUtf8PayloadBytesForMultibyteArabicPrompt() = runTest {
        val ring = dev.kira.core.logging.LogRingBuffer(maxBytes = 64 * 1024)
        dev.kira.core.logging.KiraLog.attach(ring)
        val arabicPrompt = "مرحبا بك في كيرا لتجربة حساب البايتات بالعربية"
        val (adapter, broker) = localAdapter(
            """data: {"choices":[{"delta":{"content":"أهلاً"},"finish_reason":"stop"}]}""" + "\n\n" + "data: [DONE]\n\n",
        )
        val req = InferenceRequest(
            localRoute,
            localAccount,
            messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text(arabicPrompt)))),
        )
        val bodyStr = adapter.buildChatCompletionsRequestBody(req).toString()
        val utf8Bytes = bodyStr.encodeToByteArray().size
        assertTrue(utf8Bytes > bodyStr.length, "Arabic JSON must have more UTF-8 bytes than UTF-16 chars")

        adapter.stream(req).toList()
        dev.kira.core.logging.KiraLog.flush()

        val startLog = ring.snapshot().last { it.tag == "OpenAiCompat" && it.message.startsWith("stream start ") }
        assertTrue(startLog.message.contains("payloadBytes=$utf8Bytes"), "Expected UTF-8 payloadBytes=$utf8Bytes in: ${startLog.message}")
        broker.close()
    }

    @Test fun blankToolCallIdOnContinuationChunkReusesActiveCallId() = runTest {
        val sse = buildString {
            append("""data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_42","type":"function","function":{"name":"calc","arguments":"{\"expr\":"}}]}}]}""" + "\n\n")
            append("""data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"","function":{"arguments":"\"3*7\"}"}}]},"finish_reason":"tool_calls"}]}""" + "\n\n")
            append("data: [DONE]\n\n")
        }
        val (adapter, broker) = localAdapter(sse)
        val events = adapter.stream(
            InferenceRequest(localRoute, localAccount, messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("3*7"))))),
        ).toList()
        val starts = events.filterIsInstance<InferenceEvent.ToolCallStart>()
        assertEquals(listOf("call_42"), starts.map { it.callId })
        val args = events.filterIsInstance<InferenceEvent.ToolCallArgsDelta>()
        assertTrue(args.all { it.callId == "call_42" })
        assertEquals("""{"expr":"3*7"}""", args.joinToString("") { it.argsDelta })
        assertEquals(listOf("call_42"), events.filterIsInstance<InferenceEvent.ToolCallEnd>().map { it.callId })
        broker.close()
    }
}
