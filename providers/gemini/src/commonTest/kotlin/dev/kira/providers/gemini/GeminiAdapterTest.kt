package dev.kira.providers.gemini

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
import dev.kira.domain.providers.DecisionResult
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
import dev.kira.domain.providers.RemoteModel
import dev.kira.domain.providers.RemoteModelKind
import dev.kira.domain.providers.ResponseSchema
import dev.kira.domain.providers.StopReason
import dev.kira.domain.providers.ToolDefinition
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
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

/** Contract replay tests for the Gemini adapter (T-R1-PROV-04, AT-PROV-01/05). */
class GeminiAdapterTest {
    private val account = ProviderAccount(
        id = ProviderAccountId("acc-gem"),
        label = "Gemini",
        dialect = Dialect.GEMINI,
        authKind = AuthKind.API_KEY,
        baseUrl = "https://generativelanguage.googleapis.com",
        allowCleartext = false,
        secretRef = SecretRef.provider("acc-gem"),
        extraHeaders = emptyMap(),
        enabled = true,
        validatedAt = null,
        createdAt = 1L,
        updatedAt = 1L,
    )

    private val route = ProviderRoute(
        id = RouteId("route-gem"),
        accountId = account.id,
        modelId = "gemini-3.8-flash",
        displayName = "Gemini 2.5 Flash",
        role = ModelRole.FAST,
        priority = 0,
        enabled = true,
        createdAt = 1L,
        updatedAt = 1L,
    )

    private suspend fun fixtureBroker(engine: MockEngine): Pair<EgressBroker, CredentialResolver> {
        val secrets = InMemorySecretStore().apply { put(SecretRef.provider("acc-gem"), "AIza-secret".encodeToByteArray()) }
        val policy = DestinationPolicy(
            listOf(AllowedDestination(Origin("https", "generativelanguage.googleapis.com", 443), setOf(EgressPurpose.PROVIDER, EgressPurpose.VOICE), label = "Gemini")),
        )
        return EgressBroker(policy, InMemoryEgressLog(), engines = EngineFactory { engine }) to CredentialResolver(secrets)
    }

    @Test fun sendsKeyInHeaderNeverQueryAndParsesStreamGroundingAndUsage() = runTest {
        var headerKey: String? = null
        var fullUrl = ""
        val sse = buildString {
            append("""data: {"candidates":[{"content":{"parts":[{"text":"Thinking","thought":true},{"text":"Hello!"}]}}]}""" + "\n\n")
            append("""data: {"candidates":[{"content":{"parts":[{"functionCall":{"name":"calendar_read","args":{"days":7}}}]},"groundingMetadata":{"groundingChunks":[{"web":{"uri":"https://g.co","title":"Google"}}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":500,"cachedContentTokenCount":300,"candidatesTokenCount":40}}""" + "\n\n")
        }
        val engine = MockEngine { req ->
            headerKey = req.headers["x-goog-api-key"]
            fullUrl = req.url.toString()
            respond(sse, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/event-stream"))
        }
        val (broker, creds) = fixtureBroker(engine)
        val adapter = GeminiAdapter(broker, creds)

        val events = adapter.stream(
            InferenceRequest(
                route = route,
                account = account,
                messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("Schedule?")))),
                enableWebSearch = true,
            ),
        ).toList()

        assertEquals("AIza-secret", headerKey)
        assertFalse("AIza-secret" in fullUrl, "API key must never appear in URL query")
        assertEquals("Thinking", events.filterIsInstance<InferenceEvent.ReasoningSummaryDelta>().single().text)
        assertEquals("Hello!", events.filterIsInstance<InferenceEvent.TextDelta>().single().text)
        assertEquals("calendar_read", events.filterIsInstance<InferenceEvent.ToolCallStart>().single().name)
        assertEquals("https://g.co", events.filterIsInstance<InferenceEvent.Citation>().single().url)
        val usage = events.filterIsInstance<InferenceEvent.Usage>().single().usage
        assertEquals(500L, usage.inputTokens)
        assertEquals(300L, usage.cachedInputTokens)
        assertEquals(40L, usage.outputTokens)
        assertEquals(StopReason.TOOL_USE, events.filterIsInstance<InferenceEvent.Completed>().single().stopReason)
        broker.close()
    }

    @Test fun mapsSafetyBlockAndSupportsBatchEmbeddingsAndAudioTranscription() = runTest {
        val engine = MockEngine { req ->
            when {
                req.url.encodedPath.endsWith(":streamGenerateContent") -> respond(
                    """data: {"candidates":[{"finishReason":"SAFETY"}]}""" + "\n\n",
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "text/event-stream"),
                )
                req.url.encodedPath.endsWith(":batchEmbedContents") -> respond(
                    """{"embeddings":[{"values":[0.1,0.2,0.3]}]}""",
                    HttpStatusCode.OK,
                )
                req.url.encodedPath.endsWith(":generateContent") -> respond(
                    """{"candidates":[{"content":{"parts":[{"text":"Transcribed text"}]}}]}""",
                    HttpStatusCode.OK,
                )
                else -> respond("", HttpStatusCode.NotFound)
            }
        }
        val (broker, creds) = fixtureBroker(engine)
        val adapter = GeminiAdapter(broker, creds)

        val events = adapter.stream(
            InferenceRequest(route, account, messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("test"))))),
        ).toList()
        assertEquals(StopReason.CONTENT_FILTER, events.filterIsInstance<InferenceEvent.Completed>().single().stopReason)

        val emb = adapter.embed(EmbedRequest(route.copy(modelId = "gemini-embedding-001"), account, listOf("hi"), dimensions = 512))
        assertIs<Outcome.Success<EmbedResult>>(emb)
        assertEquals(3, emb.value.vectors.single().size)

        val tx = GeminiAudioTranscription(broker, creds).transcribe(account, "gemini-3.8-flash", "AAAA", "audio/mp4", languageHint = "ar")
        assertIs<Outcome.Success<String>>(tx)
        assertEquals("Transcribed text", tx.value)
        broker.close()
    }

    @Test fun truncatedStreamFailsAndCountsThinkingTokensAndPreservesThoughtSignaturesAndIds() = runTest {
        val truncated = """data: {"candidates":[{"content":{"parts":[{"text":"Cut off"}]}}]}""" + "\n\n"
        val withThoughtsAndSig = """data: {"candidates":[{"content":{"parts":[{"functionCall":{"id":"fc-9","name":"lookup","args":{"q":"a"}},"thoughtSignature":"tsig_xyz"}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":200,"candidatesTokenCount":30,"thoughtsTokenCount":170}}""" + "\n\n"
        var call = 0
        val engine = MockEngine {
            respond(if (call++ == 0) truncated else withThoughtsAndSig, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/event-stream"))
        }
        val (broker, creds) = fixtureBroker(engine)
        val adapter = GeminiAdapter(broker, creds)

        val truncEvents = adapter.stream(
            InferenceRequest(route, account, messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("hi"))))),
        ).toList()
        assertTrue(truncEvents.filterIsInstance<InferenceEvent.Completed>().isEmpty())
        assertIs<KiraError.Network>(truncEvents.filterIsInstance<InferenceEvent.Failed>().single().error)

        val okEvents = adapter.stream(
            InferenceRequest(route, account, messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("hi"))))),
        ).toList()
        val tc = okEvents.filterIsInstance<InferenceEvent.ToolCallStart>().single()
        assertEquals("fc-9", tc.callId)
        assertEquals("tsig_xyz", tc.thoughtSignature)
        // outputTokens = candidatesTokenCount (30) + thoughtsTokenCount (170) = 200 (Issue #21)
        assertEquals(200L, okEvents.filterIsInstance<InferenceEvent.Usage>().single().usage.outputTokens)

        // Verify replay includes thoughtSignature, id on functionCall & functionResponse, and strips additionalProperties
        val replayBody = adapter.buildGenerateRequestBody(
            InferenceRequest(
                route = route,
                account = account,
                messages = listOf(
                    InferenceMessage(MessageRole.ASSISTANT, listOf(InferencePart.ToolCall("fc-9", "lookup", """{"q":"a"}""", thoughtSignature = "tsig_xyz"))),
                    InferenceMessage(MessageRole.TOOL, listOf(InferencePart.ToolResult("fc-9", "lookup", """{"ok":true}"""))),
                ),
                responseSchema = ResponseSchema(
                    name = "plan",
                    schema = buildJsonObject {
                        put("type", "object")
                        put("additionalProperties", false)
                    },
                ),
            ),
        )
        val contents = replayBody["contents"]!!.jsonArray
        val fcPart = contents[0].jsonObject["parts"]!!.jsonArray[0].jsonObject
        assertEquals("tsig_xyz", fcPart["thoughtSignature"]!!.jsonPrimitive.content)
        assertEquals("fc-9", fcPart["functionCall"]!!.jsonObject["id"]!!.jsonPrimitive.content)
        val frPart = contents[1].jsonObject["parts"]!!.jsonArray[0].jsonObject
        assertEquals("fc-9", frPart["functionResponse"]!!.jsonObject["id"]!!.jsonPrimitive.content)
        val respSchema = replayBody["generationConfig"]!!.jsonObject["responseSchema"]!!.jsonObject
        assertFalse(respSchema.containsKey("additionalProperties"))
        // No thinking options: the model's default thinking, with no thinkingConfig sent.
        assertFalse(replayBody["generationConfig"]!!.jsonObject.containsKey("thinkingConfig"))

        // The planner asks for minimal thinking (AT-ORCH-06); Gemini 2.5 takes a token budget instead.
        fun thinking(level: String?, budget: Int?) = adapter.buildGenerateRequestBody(
            InferenceRequest(
                route = route,
                account = account,
                messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("plan")))),
                options = buildJsonObject {
                    level?.let { put(GeminiAdapter.THINKING_LEVEL, it) }
                    budget?.let { put(GeminiAdapter.THINKING_BUDGET, it) }
                },
            ),
        )["generationConfig"]!!.jsonObject["thinkingConfig"]!!.jsonObject
        assertEquals("minimal", thinking("minimal", null)["thinkingLevel"]!!.jsonPrimitive.content)
        assertEquals("0", thinking(null, 0)["thinkingBudget"]!!.jsonPrimitive.content)

        // Tool parameters too: the live API refused Kira's strict tool schemas while they carried additionalProperties.
        val toolBody = adapter.buildGenerateRequestBody(
            InferenceRequest(
                route = route,
                account = account,
                messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("weather in Cairo?")))),
                tools = listOf(
                    ToolDefinition(
                        "get_weather",
                        "Get the weather.",
                        buildJsonObject {
                            put("type", "object")
                            put("additionalProperties", false)
                            put("properties", buildJsonObject { put("city", buildJsonObject { put("type", "string") }) })
                        },
                        strict = true,
                    ),
                ),
            ),
        )
        val params = toolBody["tools"]!!.jsonArray[0].jsonObject["functionDeclarations"]!!.jsonArray[0].jsonObject["parameters"]!!.jsonObject
        assertFalse(params.containsKey("additionalProperties"))
        assertEquals("string", params["properties"]!!.jsonObject["city"]!!.jsonObject["type"]!!.jsonPrimitive.content)

        // Parameter names inside `properties` (like "title" or "default") must NEVER be stripped as schema keywords,
        // empty-property object tools omit `parameters`, and `required` only keeps keys present in `properties`.
        val fullToolsBody = adapter.buildGenerateRequestBody(
            InferenceRequest(
                route = route,
                account = account,
                messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("هاي")))),
                tools = listOf(
                    ToolDefinition(
                        "reminder_create",
                        "Create a reminder.",
                        buildJsonObject {
                            put("type", "object")
                            put("title", "ReminderSchemaTitle")
                            put("properties", buildJsonObject {
                                put("title", buildJsonObject { put("type", "string") })
                                put("local_iso", buildJsonObject { put("type", "string") })
                            })
                            put("required", buildJsonArray {
                                add(JsonPrimitive("title"))
                                add(JsonPrimitive("local_iso"))
                                add(JsonPrimitive("ghost_field"))
                            })
                        },
                    ),
                    ToolDefinition(
                        "note_list",
                        "List notes.",
                        buildJsonObject {
                            put("type", "object")
                            put("properties", buildJsonObject {})
                        },
                    ),
                ),
            ),
        )
        val decls = fullToolsBody["tools"]!!.jsonArray[0].jsonObject["functionDeclarations"]!!.jsonArray
        val remParams = decls[0].jsonObject["parameters"]!!.jsonObject
        assertFalse(remParams.containsKey("title"), "schema-level title metadata must be stripped")
        assertTrue(remParams["properties"]!!.jsonObject.containsKey("title"), "property named 'title' must be preserved")
        assertEquals(listOf("title", "local_iso"), remParams["required"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertFalse(decls[1].jsonObject.containsKey("parameters"), "empty-object tool must omit parameters")

        // Volatile per-turn suffixes (Retrieved Memories / Current Time) move onto the latest user message so
        // systemInstruction stays byte-stable across turns for Gemini's 95% implicit prefix cache discount.
        val cachedTurnBody = adapter.buildGenerateRequestBody(
            InferenceRequest(
                route = route,
                account = account,
                systemPrompt = "You are Kira.\n\n## User Profile\n- Speaks Arabic\n\n## Retrieved Memories\n- [m:1] Likes coffee\n\n## Current Time\nSaturday 2026-12-05, 12:30 (timezone Africa/Cairo).",
                messages = listOf(
                    InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("First"))),
                    InferenceMessage(MessageRole.ASSISTANT, listOf(InferencePart.Text("Reply"))),
                    InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("Second"))),
                ),
            ),
        )
        val sysText = cachedTurnBody["systemInstruction"]!!.jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        assertTrue("You are Kira." in sysText && "## User Profile" in sysText)
        assertFalse("## Current Time" in sysText, "volatile minute timestamp must not bust systemInstruction cache")
        assertFalse("## Retrieved Memories" in sysText, "volatile retrieved memories must not bust systemInstruction cache")
        val lastUserParts = cachedTurnBody["contents"]!!.jsonArray[2].jsonObject["parts"]!!.jsonArray
        assertTrue("## Current Time" in lastUserParts[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals("Second", lastUserParts[1].jsonObject["text"]!!.jsonPrimitive.content)

        // Vision Extraction Hint is also treated as volatile so systemInstruction stays cache-stable on image turns.
        val visionTurnBody = adapter.buildGenerateRequestBody(
            InferenceRequest(
                route = route,
                account = account,
                systemPrompt = "You are Kira.\n\n## Vision Extraction Hint\nExtract receipt fields.\n\n## Current Time\nSaturday 2026-12-05, 12:30 (timezone UTC).",
                messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("Save receipt")))),
            ),
        )
        assertEquals(
            "You are Kira.",
            visionTurnBody["systemInstruction"]!!.jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content,
        )
        assertTrue(
            "## Vision Extraction Hint" in visionTurnBody["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content,
        )

        // Consecutive MessageRole.TOOL turns must merge into one "user" content entry, and cachedContent must omit systemInstruction/tools.
        val parallelToolsBody = adapter.buildGenerateRequestBody(
            InferenceRequest(
                route = route,
                account = account,
                systemPrompt = "System prompt",
                messages = listOf(
                    InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("Check both"))),
                    InferenceMessage(MessageRole.ASSISTANT, listOf(InferencePart.ToolCall("c1", "t1", "{}"), InferencePart.ToolCall("c2", "t2", "{}"))),
                    InferenceMessage(MessageRole.TOOL, listOf(InferencePart.ToolResult("c1", "t1", "ok1"))),
                    InferenceMessage(MessageRole.TOOL, listOf(InferencePart.ToolResult("c2", "t2", "ok2"))),
                ),
                tools = listOf(ToolDefinition("t1", "d1", buildJsonObject { put("type", "object") })),
                options = buildJsonObject { put("cachedContent", "cachedContents/abc123") },
            ),
        )
        assertEquals("cachedContents/abc123", parallelToolsBody["cachedContent"]!!.jsonPrimitive.content)
        assertFalse(parallelToolsBody.containsKey("systemInstruction"), "cachedContent must omit systemInstruction")
        assertFalse(parallelToolsBody.containsKey("tools"), "cachedContent must omit tools")
        val mergedContents = parallelToolsBody["contents"]!!.jsonArray
        assertEquals(3, mergedContents.size, "adjacent TOOL messages must merge into a single user turn")
        assertEquals(2, mergedContents[2].jsonObject["parts"]!!.jsonArray.size)

        broker.close()
    }

    @Test fun geminiAdapterDiscoversDecisionModelsAndCallsGoogleDecisionsApi() = runTest {
        var capturedUrl: String? = null
        var capturedKey: String? = null
        var capturedBody: String? = null
        val engine = MockEngine { request ->
            val url = request.url.toString()
            when {
                url.contains("/v1beta/models") -> respond(
                    content = """
                        {
                          "models": [
                            {"name": "models/gemini-4-hydrogen", "displayName": "Gemini 4 Hydrogen", "supportedGenerationMethods": ["generateContent"]},
                            {"name": "models/gemini-decision-2", "displayName": "Gemini Decision 2", "supportedGenerationMethods": ["decide"]}
                          ]
                        }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                )
                url.endsWith("/v1beta/decisions") -> {
                    capturedUrl = url
                    capturedKey = request.headers["x-goog-api-key"]
                    capturedBody = (request.body as? TextContent)?.text
                    respond(
                        content = """
                            {
                              "answers": {
                                "needs_memory": {"type": "noul", "noul": 0.88},
                                "route_intent": {"type": "choice", "choice": "personal_memory", "probabilities": {"personal_memory": 0.85, "direct": 0.15}}
                              },
                              "usage": {"total_input_tokens": 180, "total_output_tokens": 0, "total_tokens": 180}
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
                listOf(
                    AllowedDestination(Origin("https", "generativelanguage.googleapis.com", 443), setOf(EgressPurpose.PROVIDER), label = "Gemini"),
                ),
            ),
            InMemoryEgressLog(),
            engines = EngineFactory { engine },
        )
        val secrets = InMemorySecretStore()
        secrets.put(SecretRef.provider("acc-gem-dec"), "gem-secret-key".encodeToByteArray())
        val account = ProviderAccount(
            id = ProviderAccountId("acc-gem-dec"),
            label = "Gemini",
            dialect = Dialect.GEMINI,
            authKind = AuthKind.API_KEY,
            baseUrl = "https://generativelanguage.googleapis.com",
            allowCleartext = false,
            secretRef = SecretRef.provider("acc-gem-dec"),
            extraHeaders = emptyMap(),
            enabled = true,
            validatedAt = null,
            createdAt = 1L,
            updatedAt = 1L,
        )
        val adapter = GeminiAdapter(broker, CredentialResolver(secrets))

        val models = assertIs<Outcome.Success<List<RemoteModel>>>(adapter.listModels(account)).value
        val decModel = models.first { it.id == "gemini-decision-2" }
        assertEquals(RemoteModelKind.DECISION, decModel.kind)
        assertTrue(decModel.capabilities?.decision == true)

        val decided = assertIs<Outcome.Success<DecisionResult>>(
            adapter.decide(
                DecisionRequest(
                    account = account,
                    modelId = "gemini-decision-2",
                    stateText = "User message: what is my favorite coffee?",
                    questions = mapOf(
                        "needs_memory" to DecisionQuestion.Noul(
                            instructions = "Needs personal memory?",
                            trueDescription = "Needs memory",
                            falseDescription = "Does not need memory",
                        ),
                        "route_intent" to DecisionQuestion.Choice(
                            instructions = "Route intent",
                            criteria = mapOf("personal_memory" to "Memory recall", "direct" to "Direct chat"),
                        ),
                    ),
                ),
            ),
        ).value

        assertEquals("https://generativelanguage.googleapis.com/v1beta/decisions", capturedUrl)
        assertEquals("gem-secret-key", capturedKey)
        val reqJson = Json.parseToJsonElement(capturedBody!!).jsonObject
        assertEquals("gemini-decision-2", reqJson["model"]!!.jsonPrimitive.content)
        val inputArr = reqJson["input"]!!.jsonArray
        assertEquals("text", inputArr[0].jsonObject["type"]!!.jsonPrimitive.content)
        val qMem = reqJson["questions"]!!.jsonObject["needs_memory"]!!.jsonObject
        assertEquals("noul", qMem["type"]!!.jsonPrimitive.content)
        val qMemCriteria = qMem["criteria"]!!.jsonObject
        assertEquals("Needs memory", qMemCriteria["true_description"]!!.jsonPrimitive.content)
        assertEquals("Does not need memory", qMemCriteria["false_description"]!!.jsonPrimitive.content)

        val memAns = assertIs<DecisionAnswer.Noul>(decided.answers["needs_memory"])
        assertEquals(0.88, memAns.probability)
        val choiceAns = assertIs<DecisionAnswer.Choice>(decided.answers["route_intent"])
        assertEquals("personal_memory", choiceAns.choice)
        assertEquals(180L, decided.usage?.inputTokens)
        broker.close()
    }

    @Test fun nanoBananaImageModelOmitsToolsSendsImageModalityAndEmitsGeneratedImage() = runTest {
        var capturedRequestText: String? = null
        val pngBase64 = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="
        val engine = MockEngine { req ->
            capturedRequestText = (req.body as? TextContent)?.text
            respond(
                content = """data: {"candidates":[{"content":{"parts":[{"text":"Here is your app icon."},{"inlineData":{"mimeType":"image/png","data":"$pngBase64"}}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":24,"candidatesTokenCount":1290}}""" + "\n\n",
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "text/event-stream"),
            )
        }
        val (broker, creds) = fixtureBroker(engine)
        val adapter = GeminiAdapter(broker, creds)
        val imageRoute = route.copy(modelId = "gemini-nano-banana-3", displayName = "Nano Banana 3")
        val events = adapter.stream(
            InferenceRequest(
                route = imageRoute,
                account = account,
                systemPrompt = "You are Kira.",
                messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("Generate an app icon")))),
                tools = listOf(
                    ToolDefinition("calculator", "Calc", buildJsonObject { put("type", "object") }),
                ),
                enableWebSearch = true,
            ),
        ).toList()

        val reqObj = Json.parseToJsonElement(capturedRequestText!!).jsonObject
        assertFalse(reqObj.containsKey("tools"), "Nano Banana image model must NOT send function declarations")
        assertFalse(reqObj.containsKey("toolConfig"), "Nano Banana image model must NOT send toolConfig")
        val modalities = reqObj["generationConfig"]!!.jsonObject["responseModalities"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("TEXT", "IMAGE"), modalities)

        val genImg = events.filterIsInstance<InferenceEvent.GeneratedImage>().single()
        assertEquals("image/png", genImg.mimeType)
        assertEquals(pngBase64, genImg.base64Data)
        assertEquals("Here is your app icon.", events.filterIsInstance<InferenceEvent.TextDelta>().single().text)
        val usage = events.filterIsInstance<InferenceEvent.Usage>().single().usage
        assertEquals(1, usage.generatedImageCount)
        assertEquals(StopReason.END_TURN, events.filterIsInstance<InferenceEvent.Completed>().single().stopReason)
        broker.close()
    }

    @Test fun streamTelemetryCountsFunctionCallsWithExplicitIdsAndLogsCacheAndUtf8PayloadBytes() = runTest {
        val ring = dev.kira.core.logging.LogRingBuffer(maxBytes = 64 * 1024)
        dev.kira.core.logging.KiraLog.attach(ring)
        val sse = buildString {
            append("""data: {"candidates":[{"content":{"parts":[{"functionCall":{"id":"fc-1","name":"tool_a","args":{"q":"مرحبا"}}},{"functionCall":{"id":"fc-2","name":"tool_b","args":{"q":"عالم"}}}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":1200,"cachedContentTokenCount":900,"candidatesTokenCount":35,"thoughtsTokenCount":15}}""" + "\n\n")
        }
        val engine = MockEngine {
            respond(sse, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/event-stream"))
        }
        val (broker, creds) = fixtureBroker(engine)
        val adapter = GeminiAdapter(broker, creds)
        val events = adapter.stream(
            InferenceRequest(
                route = route,
                account = account,
                messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("مرحبا بالعالم")))),
            ),
        ).toList()
        dev.kira.core.logging.KiraLog.flush()

        assertEquals(2, events.filterIsInstance<InferenceEvent.ToolCallStart>().size)
        val entries = ring.snapshot()
        val startLog = entries.last { it.tag == "GeminiAdapter" && it.message.startsWith("stream start ") }
        assertTrue(startLog.message.contains("payloadBytes="), startLog.message)
        val doneLog = entries.last { it.tag == "GeminiAdapter" && it.message.startsWith("stream done ") }
        assertTrue(doneLog.message.contains("calls=2"), "Explicit functionCall.id must still increment calls: ${doneLog.message}")
        assertTrue(doneLog.message.contains("in=1200"), doneLog.message)
        assertTrue(doneLog.message.contains("cached=900"), doneLog.message)
        assertTrue(doneLog.message.contains("out=50"), doneLog.message)
        assertTrue(doneLog.message.contains("thoughts=15"), doneLog.message)
        broker.close()
    }

    @Test fun streamRetriesOnceWithoutCachedContentOnHttp404AndNeverEmitsBlank404() = runTest {
        var callCount = 0
        val capturedBodies = mutableListOf<String>()
        val engine = MockEngine { request ->
            callCount++
            capturedBodies += (request.body as? TextContent)?.text.orEmpty()
            if (callCount == 1) {
                respond(
                    content = """{"error":{"code":404,"message":"CachedContent not found","status":"NOT_FOUND"}}""",
                    status = HttpStatusCode.NotFound,
                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                )
            } else {
                val sse = """data: {"candidates":[{"content":{"parts":[{"text":"Recovered without stale cache"}]},"finishReason":"STOP"}]}""" + "\n\n"
                respond(sse, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/event-stream"))
            }
        }
        val (broker, creds) = fixtureBroker(engine)
        val adapter = GeminiAdapter(broker, creds)
        val events = adapter.stream(
            InferenceRequest(
                route = route,
                account = account,
                systemPrompt = "You are Kira, a helpful assistant.",
                messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("hi")))),
                tools = listOf(
                    ToolDefinition(
                        name = "calculator",
                        description = "Evaluate math",
                        inputSchema = buildJsonObject {
                            put("type", "object")
                            put("properties", buildJsonObject { put("expr", buildJsonObject { put("type", "string") }) })
                        },
                    ),
                ),
                options = kotlinx.serialization.json.JsonObject(mapOf("cachedContent" to kotlinx.serialization.json.JsonPrimitive("cachedContents/expired-123"))),
            ),
        ).toList()

        assertEquals(2, callCount, "Expected exactly 1 retry without cachedContent on HTTP 404")
        val firstReq = Json.parseToJsonElement(capturedBodies[0]).jsonObject
        val retryReq = Json.parseToJsonElement(capturedBodies[1]).jsonObject
        assertEquals("cachedContents/expired-123", firstReq["cachedContent"]!!.jsonPrimitive.content)
        assertFalse(firstReq.containsKey("systemInstruction"), "Initial cached request omits systemInstruction")
        assertFalse(firstReq.containsKey("tools"), "Initial cached request omits tools")
        assertFalse(retryReq.containsKey("cachedContent"), "Retry payload must strip stale cachedContent")
        assertTrue(retryReq.containsKey("systemInstruction"), "404 fallback must rebuild systemInstruction")
        assertTrue(retryReq.containsKey("tools"), "404 fallback must rebuild tools")
        assertTrue(retryReq.containsKey("toolConfig"), "404 fallback must rebuild toolConfig")
        assertEquals("Recovered without stale cache", events.filterIsInstance<InferenceEvent.TextDelta>().single().text)
        assertEquals(StopReason.END_TURN, events.filterIsInstance<InferenceEvent.Completed>().single().stopReason)

        // Empty HTTP 404 body without cachedContent must produce a descriptive non-blank error detail.
        val empty404Engine = MockEngine { respond("", HttpStatusCode.NotFound) }
        val (broker2, creds2) = fixtureBroker(empty404Engine)
        val failedEvents = GeminiAdapter(broker2, creds2).stream(
            InferenceRequest(
                route = route,
                account = account,
                messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("hi")))),
            ),
        ).toList()
        val failure = failedEvents.filterIsInstance<InferenceEvent.Failed>().single()
        assertTrue(failure.error.detail?.contains("empty response body") == true, "detail=${failure.error.detail}")

        broker.close()
        broker2.close()
    }
}
