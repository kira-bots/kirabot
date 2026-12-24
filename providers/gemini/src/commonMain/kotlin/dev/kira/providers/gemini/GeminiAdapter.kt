package dev.kira.providers.gemini

import dev.kira.core.logging.KiraLog
import dev.kira.core.model.KiraError
import dev.kira.core.model.MessageRole
import dev.kira.core.model.Outcome
import dev.kira.core.net.EgressBroker
import dev.kira.core.net.toKiraError
import dev.kira.domain.providers.CapabilitySet
import dev.kira.domain.providers.CredentialResolver
import dev.kira.domain.providers.DecisionAnswer
import dev.kira.domain.providers.DecisionProfile
import dev.kira.domain.providers.DecisionProfiles
import dev.kira.domain.providers.DecisionQuestion
import dev.kira.domain.providers.DecisionRequest
import dev.kira.domain.providers.DecisionResult
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.EmbedRequest
import dev.kira.domain.providers.EmbedResult
import dev.kira.domain.providers.InferenceEvent
import dev.kira.domain.providers.InferencePart
import dev.kira.domain.providers.InferencePort
import dev.kira.domain.providers.InferenceRequest
import dev.kira.domain.providers.ProviderAccount
import dev.kira.domain.providers.ProviderHttp
import dev.kira.domain.providers.RemoteModel
import dev.kira.domain.providers.RemoteModelKind
import dev.kira.domain.providers.StopReason
import dev.kira.domain.providers.TokenUsage
import dev.kira.domain.providers.ToolChoice
import dev.kira.domain.providers.parseSseEvents
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.float
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.TimeSource

/**
 * Google Gemini API adapter (T-R1-PROV-04, architecture §7.1, ADR-019).
 *
 * - Always authenticates via the `x-goog-api-key` header, NEVER in URL query parameters.
 * - Streams `POST /v1beta/models/{model}:streamGenerateContent?alt=sse`.
 * - Supports inline images/PDF/audio, function calling, Google Search grounding citations,
 *   structured JSON schema responses, cached token usage, safety block mapping (`StopReason.CONTENT_FILTER`),
 *   and batch embeddings with `outputDimensionality`.
 */
class GeminiAdapter(
    private val broker: EgressBroker,
    private val credentials: CredentialResolver,
) : InferencePort {
    override val dialect: Dialect = Dialect.GEMINI
    override val decisionProfile: DecisionProfile = DecisionProfiles.GEMINI

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun listModels(account: ProviderAccount): Outcome<List<RemoteModel>> {
        val apiKey = when (val k = credentials.resolveApiKey(account)) {
            is Outcome.Failure -> return k
            is Outcome.Success -> k.value ?: return Outcome.Failure(KiraError.Auth("Gemini requires an API key"))
        }
        val client = when (val c = ProviderHttp.clientFor(broker, account)) {
            is Outcome.Failure -> return c
            is Outcome.Success -> c.value
        }
        return try {
            val models = mutableListOf<RemoteModel>()
            var pageToken: String? = null
            var pages = 0
            do {
                val query = buildString {
                    append("/v1beta/models?pageSize=1000")
                    if (!pageToken.isNullOrBlank()) append("&pageToken=$pageToken")
                }
                val response = client.get(ProviderHttp.endpoint(account.baseUrl, query)) {
                    header("x-goog-api-key", apiKey)
                    account.extraHeaders.forEach { (k, v) -> header(k, v) }
                }
                val body = response.bodyAsText()
                if (response.status.value !in 200..299) {
                    return Outcome.Failure(ProviderHttp.mapHttpError(response.status.value, body, response.headers))
                }
                val root = json.parseToJsonElement(body).jsonObject
                root["models"]?.jsonArray.orEmpty().forEach { el ->
                    val obj = el as? JsonObject ?: return@forEach
                    val rawName = obj["name"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                    val id = rawName.removePrefix("models/")
                    val methods = obj["supportedGenerationMethods"]?.jsonArray
                        ?.mapNotNull { it.jsonPrimitive.contentOrNull?.lowercase() }
                        .orEmpty()
                    val lowerId = id.lowercase()
                    val isDecision = "decision" in lowerId || methods.any { "decide" in it || "decision" in it }
                    val isEmbedding = "embed" in lowerId || (methods.isNotEmpty() && methods.all { "embed" in it })
                    val isImageGen = isGeminiImageModel(id)
                    val kind = when {
                        isDecision -> RemoteModelKind.DECISION
                        isEmbedding -> RemoteModelKind.EMBEDDING
                        else -> RemoteModelKind.CHAT
                    }
                    val ctx = obj["inputTokenLimit"]?.jsonPrimitive?.intOrNull
                    models += RemoteModel(
                        id = id,
                        displayName = obj["displayName"]?.jsonPrimitive?.contentOrNull ?: id,
                        ownedBy = "google",
                        contextWindow = ctx,
                        capabilities = when {
                            isDecision -> CapabilitySet(
                                vision = true,
                                pdf = true,
                                audioIn = true,
                                decision = true,
                                contextWindow = ctx ?: 262_144,
                                maxOutputTokens = 0,
                            )
                            isImageGen -> CapabilitySet(
                                vision = true,
                                imageOut = true,
                                tools = false,
                                contextWindow = ctx ?: 32_768,
                                maxOutputTokens = 8_192,
                            )
                            else -> null
                        },
                        kind = kind,
                        recommendedApi = if (isDecision) "google-decisions" else null,
                    )
                }
                pageToken = root["nextPageToken"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                pages++
            } while (pageToken != null && pages < 5)
            Outcome.Success(models)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Outcome.Failure(t.toKiraError())
        }
    }

    override fun stream(request: InferenceRequest): Flow<InferenceEvent> = channelFlow {
        val apiKey = when (val k = credentials.resolveApiKey(request.account)) {
            is Outcome.Failure -> {
                send(InferenceEvent.Failed(k.error))
                return@channelFlow
            }
            is Outcome.Success -> k.value ?: run {
                send(InferenceEvent.Failed(KiraError.Auth("Gemini requires an API key")))
                return@channelFlow
            }
        }
        val client = when (val c = ProviderHttp.clientFor(broker, request.account)) {
            is Outcome.Failure -> {
                send(InferenceEvent.Failed(c.error))
                return@channelFlow
            }
            is Outcome.Success -> c.value
        }
        val modelPath = normalizeModelPath(request.route.modelId)
        val isImagenPredict = request.route.modelId.removePrefix("models/").lowercase().startsWith("imagen")
        if (isImagenPredict) {
            val promptText = request.messages
                .lastOrNull { it.role == MessageRole.USER }
                ?.parts
                ?.filterIsInstance<InferencePart.Text>()
                ?.joinToString("\n") { it.text }
                ?.trim()
                .orEmpty()
            val predictUrl = ProviderHttp.endpoint(request.account.baseUrl, "/v1beta/$modelPath:predict")
            val predictBody = buildJsonObject {
                put("instances", buildJsonArray { add(buildJsonObject { put("prompt", promptText) }) })
                put("parameters", buildJsonObject { put("sampleCount", 1) })
            }.toString()
            try {
                val response = client.post(predictUrl) {
                    contentType(ContentType.Application.Json)
                    header("x-goog-api-key", apiKey)
                    request.account.extraHeaders.forEach { (k, v) -> header(k, v) }
                    setBody(predictBody)
                }
                val raw = response.bodyAsText()
                if (response.status.value !in 200..299) {
                    send(InferenceEvent.Failed(ProviderHttp.mapHttpError(response.status.value, raw, response.headers)))
                    return@channelFlow
                }
                val root = json.parseToJsonElement(raw).jsonObject
                var imgCount = 0
                root["predictions"]?.jsonArray.orEmpty().forEach { el ->
                    val pred = el as? JsonObject ?: return@forEach
                    val b64 = pred["bytesBase64Encoded"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@forEach
                    val mime = pred["mimeType"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "image/png"
                    imgCount++
                    send(InferenceEvent.GeneratedImage(mimeType = mime, base64Data = b64, altText = promptText.take(120)))
                }
                send(InferenceEvent.Usage(TokenUsage(generatedImageCount = imgCount)))
                send(InferenceEvent.Completed(StopReason.END_TURN))
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                send(InferenceEvent.Failed(t.toKiraError()))
            }
            return@channelFlow
        }

        val url = ProviderHttp.endpoint(request.account.baseUrl, "/v1beta/$modelPath:streamGenerateContent?alt=sse")
        val initialBodyObj = buildGenerateRequestBody(request)
        val hasCachedContent = "cachedContent" in initialBodyObj
        val initialPayload = initialBodyObj.toString()
        val payloadBytes = initialPayload.encodeToByteArray().size
        val startMark = kotlin.time.TimeSource.Monotonic.markNow()
        KiraLog.i(
            "GeminiAdapter",
            "stream start model=${request.route.modelId} messages=${request.messages.size} tools=${if (isGeminiImageModel(request.route.modelId)) 0 else request.tools.size} payloadBytes=$payloadBytes webSearch=${request.enableWebSearch} responseSchema=${request.responseSchema != null} cachedContent=$hasCachedContent",
        )
        var lastUsage: TokenUsage? = null
        var stopReason = StopReason.END_TURN
        var sawToolCall = false
        var sawTerminalEvent = false
        var callSeq = 0
        var toolCallCount = 0
        var failed = false
        var textChars = 0
        var generatedImages = 0

        try {
            var activePayload = initialPayload
            var retriedWithoutCache = false
            while (true) {
                var shouldRetryWithoutCache = false
                client.preparePost(url) {
                    contentType(ContentType.Application.Json)
                    header(HttpHeaders.Accept, "text/event-stream")
                    header("x-goog-api-key", apiKey)
                    request.account.extraHeaders.forEach { (k, v) -> header(k, v) }
                    setBody(activePayload)
                }.execute { response ->
                    if (response.status.value !in 200..299) {
                        val errBody = response.bodyAsText()
                        if (response.status.value == 404 && hasCachedContent && !retriedWithoutCache) {
                            KiraLog.w(
                                "GeminiAdapter",
                                "stream HTTP 404 with cachedContent for model=${request.route.modelId}; invalidating cache handle and retrying once without cachedContent",
                            )
                            shouldRetryWithoutCache = true
                            return@execute
                        }
                        val mapped = ProviderHttp.mapHttpError(
                            response.status.value,
                            errBody.ifBlank { """{"error":{"message":"HTTP ${response.status.value} ($modelPath:streamGenerateContent: empty response body)"}}""" },
                            response.headers,
                        )
                        KiraLog.e(
                            "GeminiAdapter",
                            "stream HTTP ${response.status.value} model=${request.route.modelId} tools=${request.tools.map { it.name }} detail=${mapped.detail}",
                        )
                        failed = true
                        send(InferenceEvent.Failed(mapped))
                        return@execute
                    }
                    response.bodyAsChannel().parseSseEvents().collect { sse ->
                        val data = sse.data.trim()
                        if (data.isEmpty() || data == "[DONE]") return@collect
                        val chunk = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: return@collect

                        val blockReason = (chunk["promptFeedback"] as? JsonObject)
                            ?.get("blockReason")?.jsonPrimitive?.contentOrNull
                        if (!blockReason.isNullOrBlank()) {
                            stopReason = StopReason.CONTENT_FILTER
                            sawTerminalEvent = true
                        }

                        (chunk["usageMetadata"] as? JsonObject)?.let { u ->
                            val candidateOut = u["candidatesTokenCount"]?.jsonPrimitive?.longOrNull ?: 0L
                            val thoughtsOut = u["thoughtsTokenCount"]?.jsonPrimitive?.longOrNull ?: 0L
                            lastUsage = TokenUsage(
                                inputTokens = u["promptTokenCount"]?.jsonPrimitive?.longOrNull ?: 0L,
                                cachedInputTokens = u["cachedContentTokenCount"]?.jsonPrimitive?.longOrNull ?: 0L,
                                outputTokens = candidateOut + thoughtsOut,
                                reasoningTokens = thoughtsOut,
                            )
                        }

                        val candidate = chunk["candidates"]?.jsonArray?.firstOrNull() as? JsonObject
                        val content = candidate?.get("content") as? JsonObject
                        content?.get("parts")?.jsonArray.orEmpty().forEach { partEl ->
                            val part = partEl as? JsonObject ?: return@forEach
                            val text = part["text"]?.jsonPrimitive?.contentOrNull
                            val isThought = part["thought"]?.jsonPrimitive?.booleanOrNull == true
                            if (!text.isNullOrEmpty()) {
                                if (isThought) send(InferenceEvent.ReasoningSummaryDelta(text))
                                else {
                                    textChars += text.length
                                    send(InferenceEvent.TextDelta(text))
                                }
                            }
                            ((part["inlineData"] ?: part["inline_data"]) as? JsonObject)?.let { inline ->
                                val mime = (inline["mimeType"] ?: inline["mime_type"])?.jsonPrimitive?.contentOrNull.orEmpty()
                                val b64 = inline["data"]?.jsonPrimitive?.contentOrNull.orEmpty()
                                if (mime.startsWith("image/", ignoreCase = true) && b64.isNotBlank()) {
                                    generatedImages++
                                    send(InferenceEvent.GeneratedImage(mimeType = mime, base64Data = b64))
                                }
                            }
                            (part["functionCall"] as? JsonObject)?.let { fc ->
                                val name = fc["name"]?.jsonPrimitive?.contentOrNull ?: return@let
                                toolCallCount++
                                val callId = fc["id"]?.jsonPrimitive?.contentOrNull ?: "gemini_call_${++callSeq}"
                                val argsJson = (fc["args"] as? JsonObject)?.toString() ?: "{}"
                                val thoughtSig = part["thoughtSignature"]?.jsonPrimitive?.contentOrNull
                                sawToolCall = true
                                send(InferenceEvent.ToolCallStart(callId, name, thoughtSignature = thoughtSig))
                                send(InferenceEvent.ToolCallArgsDelta(callId, argsJson))
                                send(InferenceEvent.ToolCallEnd(callId))
                            }
                        }

                        val grounding = candidate?.get("groundingMetadata") as? JsonObject
                        grounding?.get("groundingChunks")?.jsonArray.orEmpty().forEach { gcEl ->
                            val web = (gcEl as? JsonObject)?.get("web") as? JsonObject ?: return@forEach
                            val webUrl = web["uri"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                            send(
                                InferenceEvent.Citation(
                                    title = web["title"]?.jsonPrimitive?.contentOrNull,
                                    url = webUrl,
                                ),
                            )
                        }

                        candidate?.get("finishReason")?.jsonPrimitive?.contentOrNull?.let { reason ->
                            sawTerminalEvent = true
                            stopReason = when (reason) {
                                "STOP" -> if (sawToolCall) StopReason.TOOL_USE else StopReason.END_TURN
                                "MAX_TOKENS" -> StopReason.MAX_TOKENS
                                "SAFETY", "RECITATION", "PROHIBITED_CONTENT", "BLOCKLIST", "SPII" -> StopReason.CONTENT_FILTER
                                else -> if (sawToolCall) StopReason.TOOL_USE else StopReason.OTHER
                            }
                        }
                    }
                }
                if (shouldRetryWithoutCache) {
                    retriedWithoutCache = true
                    activePayload = JsonObject(initialBodyObj.filterKeys { it != "cachedContent" }).toString()
                    continue
                }
                break
            }
            if (!failed) {
                val elapsedMs = startMark.elapsedNow().inWholeMilliseconds
                if (!sawTerminalEvent) {
                    KiraLog.w(
                        "GeminiAdapter",
                        "stream truncated model=${request.route.modelId} ms=$elapsedMs textChars=$textChars calls=$toolCallCount",
                    )
                    send(InferenceEvent.Failed(KiraError.Network("stream ended before completion")))
                } else {
                    val u = lastUsage
                    KiraLog.i(
                        "GeminiAdapter",
                        "stream done model=${request.route.modelId} ms=$elapsedMs stop=$stopReason in=${u?.inputTokens ?: 0} cached=${u?.cachedInputTokens ?: 0} out=${u?.outputTokens ?: 0} thoughts=${u?.reasoningTokens ?: 0} textChars=$textChars images=$generatedImages calls=$toolCallCount",
                    )
                    val finalUsage = lastUsage?.copy(generatedImageCount = generatedImages)
                        ?: if (generatedImages > 0) TokenUsage(generatedImageCount = generatedImages) else null
                    finalUsage?.let { send(InferenceEvent.Usage(it)) }
                    send(InferenceEvent.Completed(stopReason))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            KiraLog.e("GeminiAdapter", "stream exception model=${request.route.modelId}", t)
            send(InferenceEvent.Failed(t.toKiraError()))
        }
    }

    override suspend fun embed(request: EmbedRequest): Outcome<EmbedResult> {
        if (request.texts.isEmpty()) {
            return Outcome.Success(EmbedResult(emptyList(), request.route.modelId))
        }
        val apiKey = when (val k = credentials.resolveApiKey(request.account)) {
            is Outcome.Failure -> return k
            is Outcome.Success -> k.value ?: return Outcome.Failure(KiraError.Auth("Gemini requires an API key"))
        }
        val client = when (val c = ProviderHttp.clientFor(broker, request.account)) {
            is Outcome.Failure -> return c
            is Outcome.Success -> c.value
        }
        val modelPath = normalizeModelPath(request.route.modelId)
        val url = ProviderHttp.endpoint(request.account.baseUrl, "/v1beta/$modelPath:batchEmbedContents")
        val body = buildJsonObject {
            put(
                "requests",
                buildJsonArray {
                    request.texts.forEach { text ->
                        add(
                            buildJsonObject {
                                put("model", modelPath)
                                put(
                                    "content",
                                    buildJsonObject {
                                        put("parts", buildJsonArray { add(buildJsonObject { put("text", text) }) })
                                    },
                                )
                                request.dimensions?.let { put("outputDimensionality", it) }
                            },
                        )
                    }
                },
            )
        }
        return try {
            val response = client.post(url) {
                contentType(ContentType.Application.Json)
                header("x-goog-api-key", apiKey)
                request.account.extraHeaders.forEach { (k, v) -> header(k, v) }
                setBody(body.toString())
            }
            val text = response.bodyAsText()
            if (response.status.value !in 200..299) {
                return Outcome.Failure(ProviderHttp.mapHttpError(response.status.value, text, response.headers))
            }
            val root = json.parseToJsonElement(text).jsonObject
            val vectors = root["embeddings"]?.jsonArray.orEmpty().map { el ->
                val values = (el as JsonObject)["values"]!!.jsonArray
                FloatArray(values.size) { i -> values[i].jsonPrimitive.float }
            }
            Outcome.Success(EmbedResult(vectors = vectors, modelId = request.route.modelId))
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Outcome.Failure(t.toKiraError())
        }
    }

    /**
     * Google Gemini Decisions API (`POST /v1beta/decisions`) for `gemini-decision-2` and `gemini-decision-1`.
     * Always authenticates via `x-goog-api-key` header and returns calibrated probabilities with zero prose output tokens.
     */
    override suspend fun decide(request: DecisionRequest): Outcome<DecisionResult> {
        val apiKey = when (val k = credentials.resolveApiKey(request.account)) {
            is Outcome.Failure -> return k
            is Outcome.Success -> k.value ?: return Outcome.Failure(KiraError.Auth("Gemini requires an API key"))
        }
        val client = when (val c = ProviderHttp.clientFor(broker, request.account)) {
            is Outcome.Failure -> return c
            is Outcome.Success -> c.value
        }
        val url = ProviderHttp.endpoint(request.account.baseUrl, "/v1beta/decisions")
        val payload = buildGoogleDecisionsBody(request).toString()
        val started = TimeSource.Monotonic.markNow()
        return try {
            val response = client.post(url) {
                contentType(ContentType.Application.Json)
                header("x-goog-api-key", apiKey)
                request.account.extraHeaders.forEach { (k, v) -> header(k, v) }
                setBody(payload)
            }
            val raw = response.bodyAsText()
            val latencyMs = started.elapsedNow().inWholeMilliseconds
            if (response.status.value !in 200..299) {
                KiraLog.e("GeminiAdapter", "decide HTTP ${response.status.value} model=${request.modelId} body=${raw.take(260)}")
                return Outcome.Failure(ProviderHttp.mapHttpError(response.status.value, raw, response.headers))
            }
            val root = json.parseToJsonElement(raw).jsonObject
            val answersObj = root["answers"] as? JsonObject
                ?: return Outcome.Failure(KiraError.ProviderUnavailable("Gemini decisions response missing answers"))
            val parsedAnswers = parseGoogleDecisionAnswers(answersObj)
            val usageObj = root["usage"] as? JsonObject
            val usage = usageObj?.let { u ->
                TokenUsage(
                    inputTokens = u["total_input_tokens"]?.jsonPrimitive?.longOrNull
                        ?: u["input_tokens"]?.jsonPrimitive?.longOrNull
                        ?: 0L,
                    outputTokens = u["total_output_tokens"]?.jsonPrimitive?.longOrNull
                        ?: u["output_tokens"]?.jsonPrimitive?.longOrNull
                        ?: 0L,
                )
            }
            KiraLog.i(
                "GeminiAdapter",
                "decide done model=${request.modelId} ms=$latencyMs in=${usage?.inputTokens ?: 0} answers=${parsedAnswers.size}",
            )
            Outcome.Success(
                DecisionResult(
                    modelId = request.modelId,
                    answers = parsedAnswers,
                    usage = usage,
                    latencyMs = latencyMs,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Outcome.Failure(t.toKiraError())
        }
    }

    internal fun buildGoogleDecisionsBody(request: DecisionRequest): JsonObject = buildJsonObject {
        put("model", request.modelId.removePrefix("models/"))
        put(
            "input",
            buildJsonArray {
                add(buildJsonObject { put("type", "text"); put("text", request.stateText) })
            },
        )
        put(
            "questions",
            buildJsonObject {
                request.questions.forEach { (name, q) ->
                    put(
                        name,
                        buildJsonObject {
                            when (q) {
                                is DecisionQuestion.Noul -> {
                                    put("type", "noul")
                                    put("instructions", q.instructions)
                                    if (q.trueDescription != null || q.falseDescription != null) {
                                        put(
                                            "criteria",
                                            buildJsonObject {
                                                q.trueDescription?.let { put("true_description", it) }
                                                q.falseDescription?.let { put("false_description", it) }
                                            },
                                        )
                                    }
                                }
                                is DecisionQuestion.Choice -> {
                                    put("type", "choice")
                                    put("instructions", q.instructions)
                                    put(
                                        "criteria",
                                        buildJsonObject {
                                            q.criteria.forEach { (k, v) -> put(k, v) }
                                        },
                                    )
                                }
                                is DecisionQuestion.Score -> {
                                    put("type", "score")
                                    put("instructions", q.instructions)
                                    put(
                                        "criteria",
                                        buildJsonArray {
                                            q.criteria.forEach { add(JsonPrimitive(it)) }
                                        },
                                    )
                                }
                            }
                        },
                    )
                }
            },
        )
    }

    private fun parseGoogleDecisionAnswers(obj: JsonObject): Map<String, DecisionAnswer> = buildMap {
        for ((name, el) in obj) {
            val a = el as? JsonObject ?: continue
            when (a["type"]?.jsonPrimitive?.contentOrNull?.lowercase()) {
                "noul" -> (a["noul"] ?: a["probability"])?.jsonPrimitive?.doubleOrNull?.let { put(name, DecisionAnswer.Noul(it)) }
                "choice" -> {
                    val choice = a["choice"]?.jsonPrimitive?.contentOrNull ?: continue
                    val probs = (a["probabilities"] as? JsonObject)?.entries
                        ?.mapNotNull { (k, v) -> v.jsonPrimitive.doubleOrNull?.let { k to it } }
                        ?.toMap()
                        .orEmpty()
                    val conf = a["confidence"]?.jsonPrimitive?.doubleOrNull
                    put(name, DecisionAnswer.Choice(choice, probs, conf))
                }
                "score" -> {
                    val score = a["score"]?.jsonPrimitive?.doubleOrNull ?: continue
                    val probs = (a["probabilities"] as? JsonObject)?.entries
                        ?.mapNotNull { (k, v) -> v.jsonPrimitive.doubleOrNull?.let { k to it } }
                        ?.toMap()
                        .orEmpty()
                    val conf = a["confidence"]?.jsonPrimitive?.doubleOrNull
                    put(name, DecisionAnswer.Score(score, probs, conf))
                }
                "refusal" -> put(name, DecisionAnswer.Refusal(a["message"]?.jsonPrimitive?.contentOrNull))
                else -> {
                    a["noul"]?.jsonPrimitive?.doubleOrNull?.let { put(name, DecisionAnswer.Noul(it)) }
                        ?: a["choice"]?.jsonPrimitive?.contentOrNull?.let { put(name, DecisionAnswer.Choice(it)) }
                }
            }
        }
    }

    internal fun buildGenerateRequestBody(request: InferenceRequest): JsonObject = buildJsonObject {
        val isImageModel = isGeminiImageModel(request.route.modelId)
        // Keep systemInstruction byte-stable across turns so Gemini's implicit prefix cache (up to 95% input discount)
        // hits on system + tools + earlier conversation turns. Any per-turn volatile suffix (Retrieved Memories,
        // Memory Note, Current Time with HH:mm) is moved onto the latest user message instead.
        val lastUserIdx = request.messages.indexOfLast { it.role == MessageRole.USER }
        val (stableSystem, volatileTurnContext) = if (lastUserIdx >= 0) {
            splitVolatileSystemSuffix(request.systemPrompt)
        } else {
            request.systemPrompt to null
        }
        if (!isImageModel) {
            (request.options["cachedContent"] ?: request.options["cached_content"])
                ?.jsonPrimitive
                ?.contentOrNull
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { put("cachedContent", it) }
            stableSystem?.takeIf { it.isNotBlank() }?.let { sys ->
                put(
                    "systemInstruction",
                    buildJsonObject {
                        put("parts", buildJsonArray { add(buildJsonObject { put("text", sys) }) })
                    },
                )
            }
        }
        put(
            "contents",
            buildJsonArray {
                request.messages.forEachIndexed { msgIdx, msg ->
                    val role = when (msg.role) {
                        MessageRole.ASSISTANT -> "model"
                        MessageRole.USER, MessageRole.TOOL, MessageRole.SYSTEM -> "user"
                    }
                    val parts = buildJsonArray {
                        if (!isImageModel && msgIdx == lastUserIdx && !volatileTurnContext.isNullOrBlank()) {
                            add(buildJsonObject { put("text", volatileTurnContext) })
                        }
                        msg.parts.forEach { part ->
                            when (part) {
                                is InferencePart.Text -> add(buildJsonObject { put("text", part.text) })
                                is InferencePart.ToolCall -> if (!isImageModel) {
                                    val argsObj = runCatching { json.parseToJsonElement(part.argsJson).jsonObject }
                                        .getOrDefault(JsonObject(emptyMap()))
                                    add(
                                        buildJsonObject {
                                            put(
                                                "functionCall",
                                                buildJsonObject {
                                                    put("id", part.callId)
                                                    put("name", part.name)
                                                    put("args", argsObj)
                                                },
                                            )
                                            part.thoughtSignature?.let { put("thoughtSignature", it) }
                                        },
                                    )
                                }
                                is InferencePart.ToolResult -> if (!isImageModel) add(
                                    buildJsonObject {
                                        put(
                                            "functionResponse",
                                            buildJsonObject {
                                                put("id", part.callId)
                                                put("name", part.name)
                                                put("response", buildJsonObject { put("content", part.content) })
                                            },
                                        )
                                    },
                                )
                                is InferencePart.Attachment -> when {
                                    part.base64Data != null -> add(
                                        buildJsonObject {
                                            put(
                                                "inlineData",
                                                buildJsonObject { put("mimeType", part.mime); put("data", part.base64Data) },
                                            )
                                        },
                                    )
                                    part.extractedText != null -> add(buildJsonObject { put("text", part.extractedText) })
                                }
                                is InferencePart.ReasoningSummary,
                                is InferencePart.ThinkingBlock,
                                is InferencePart.OpaqueReasoning,
                                -> Unit
                            }
                        }
                    }
                    if (parts.isNotEmpty()) {
                        add(buildJsonObject { put("role", role); put("parts", parts) })
                    }
                }
            },
        )
        val toolsArray = buildJsonArray {
            if (!isImageModel && request.tools.isNotEmpty()) {
                add(
                    buildJsonObject {
                        put(
                            "functionDeclarations",
                            buildJsonArray {
                                request.tools.forEach { tool ->
                                    add(
                                        buildJsonObject {
                                            put("name", tool.name)
                                            put("description", tool.description)
                                            // Gemini refuses additionalProperties AND any OBJECT schema with empty/missing properties.
                                            val sanitized = sanitizeForGeminiSchema(tool.inputSchema, isRoot = true) as? JsonObject
                                            val hasProps = (sanitized?.get("properties") as? JsonObject)?.isNotEmpty() == true
                                            if (sanitized != null && hasProps) {
                                                put("parameters", sanitized)
                                            }
                                        },
                                    )
                                }
                            },
                        )
                    },
                )
            }
            if (!isImageModel && request.enableWebSearch) {
                add(buildJsonObject { put("googleSearch", JsonObject(emptyMap())) })
            }
        }
        if (toolsArray.isNotEmpty()) {
            put("tools", toolsArray)
            val mode = when (val choice = request.toolChoice) {
                ToolChoice.Auto -> buildJsonObject { put("mode", "AUTO") }
                ToolChoice.None -> buildJsonObject { put("mode", "NONE") }
                ToolChoice.Required -> buildJsonObject { put("mode", "ANY") }
                is ToolChoice.Specific -> buildJsonObject {
                    put("mode", "ANY")
                    put("allowedFunctionNames", buildJsonArray { add(JsonPrimitive(choice.name)) })
                }
            }
            put("toolConfig", buildJsonObject { put("functionCallingConfig", mode) })
        }
        val genConfig = buildJsonObject {
            if (isImageModel) {
                put("responseModalities", buildJsonArray { add(JsonPrimitive("TEXT")); add(JsonPrimitive("IMAGE")) })
            }
            request.maxOutputTokens?.let { put("maxOutputTokens", it) }
            request.temperature?.let { put("temperature", it) }
            if (!isImageModel) {
                request.responseSchema?.let { schema ->
                    put("responseMimeType", "application/json")
                    put("responseSchema", sanitizeForGeminiSchema(schema.schema))
                }
                thinkingConfig(request)?.let { put("thinkingConfig", it) }
            }
        }
        if (genConfig.isNotEmpty()) put("generationConfig", genConfig)
    }

    /**
     * How much the model may think before answering, from the request's options: `thinking_level` (Gemini 3 and later,
     * e.g. "minimal") or `thinking_budget` (tokens, Gemini 2.5; 0 turns thinking off). Only a caller that asks gets
     * one; without either the model's own default applies. The T1 planner asks, because thinking costs it its
     * latency budget (AT-ORCH-06).
     */
    private fun thinkingConfig(request: InferenceRequest): JsonObject? {
        val level = request.options[THINKING_LEVEL]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val budget = request.options[THINKING_BUDGET]?.jsonPrimitive?.intOrNull
        if (level == null && budget == null) return null
        return buildJsonObject {
            level?.let { put("thinkingLevel", it) }
            budget?.let { put("thinkingBudget", it) }
        }
    }

    /**
     * Strips JSON Schema keywords unsupported by Gemini's OpenAPI subset (`additionalProperties`, `$schema`,
     * `$defs`/`definitions`, `default`, `examples`, `title`, `const`, `exclusiveMinimum`/`exclusiveMaximum`, Issue #19),
     * flattens `oneOf`/`anyOf` to their first non-null branch, and omits empty `properties: {}` on objects.
     */
    private fun sanitizeForGeminiSchema(
        element: kotlinx.serialization.json.JsonElement,
        isRoot: Boolean = false,
    ): kotlinx.serialization.json.JsonElement =
        when (element) {
            is JsonObject -> {
                val union = (element["anyOf"] ?: element["oneOf"]) as? kotlinx.serialization.json.JsonArray
                if (union != null && union.isNotEmpty()) {
                    val chosen = union.firstOrNull { el ->
                        (el as? JsonObject)?.get("type")?.jsonPrimitive?.contentOrNull != "null"
                    } ?: union.first()
                    val base = sanitizeForGeminiSchema(chosen, isRoot = isRoot) as? JsonObject ?: buildJsonObject { put("type", "string") }
                    val extraDesc = element["description"]
                    if (extraDesc != null && "description" !in base) JsonObject(base + ("description" to extraDesc)) else base
                } else {
                    val filtered = buildMap<String, kotlinx.serialization.json.JsonElement> {
                        element.forEach { (k, v) ->
                            if (k in GEMINI_UNSUPPORTED_SCHEMA_KEYS) return@forEach
                            if (k == "type" && v is kotlinx.serialization.json.JsonArray) {
                                // JSON Schema 2020-12 union `["string", "null"]` -> OpenAPI 3.0 `type: "string", nullable: true`.
                                val types = v.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                                val nonNull = types.firstOrNull { !it.equals("null", ignoreCase = true) } ?: "string"
                                put("type", JsonPrimitive(nonNull))
                                if (types.any { it.equals("null", ignoreCase = true) }) {
                                    put("nullable", JsonPrimitive(true))
                                }
                                return@forEach
                            }
                            if (k == "properties" && v is JsonObject) {
                                if (v.isEmpty()) return@forEach
                                // Keys inside "properties" are parameter names (e.g. "title", "default"), not schema keywords.
                                put(k, JsonObject(v.mapValues { (_, propSchema) -> sanitizeForGeminiSchema(propSchema, isRoot = false) }))
                                return@forEach
                            }
                            put(k, sanitizeForGeminiSchema(v, isRoot = false))
                        }
                    }.toMutableMap()
                    val propsObj = filtered["properties"] as? JsonObject
                    val reqArr = filtered["required"] as? kotlinx.serialization.json.JsonArray
                    if (reqArr != null) {
                        val validReq = reqArr.filter { reqEl ->
                            val name = (reqEl as? JsonPrimitive)?.contentOrNull
                            name != null && propsObj?.containsKey(name) == true
                        }
                        if (validReq.isEmpty()) filtered.remove("required")
                        else filtered["required"] = kotlinx.serialization.json.JsonArray(validReq)
                    }
                    // Gemini requires every `type: "array"` schema to specify `items` (HTTP 400 INVALID_ARGUMENT otherwise).
                    val typeStr = (filtered["type"] as? JsonPrimitive)?.contentOrNull
                    if (typeStr.equals("array", ignoreCase = true) && "items" !in filtered) {
                        filtered["items"] = buildJsonObject { put("type", "string") }
                    }
                    // Gemini rejects any nested OBJECT schema with empty/missing properties (HTTP 400 INVALID_ARGUMENT).
                    val typeName = (filtered["type"] as? JsonPrimitive)?.contentOrNull
                    val hasProps = propsObj?.isNotEmpty() == true
                    if (!isRoot && typeName.equals("object", ignoreCase = true) && !hasProps) {
                        filtered.remove("required")
                        JsonObject(filtered + ("type" to JsonPrimitive("string")))
                    } else {
                        JsonObject(filtered)
                    }
                }
            }
            is kotlinx.serialization.json.JsonArray -> kotlinx.serialization.json.JsonArray(
                element.map { sanitizeForGeminiSchema(it, isRoot = false) },
            )
            else -> element
        }

    private fun normalizeModelPath(modelId: String): String =
        if (modelId.startsWith("models/")) modelId else "models/$modelId"

    private fun splitVolatileSystemSuffix(systemPrompt: String?): Pair<String?, String?> {
        if (systemPrompt.isNullOrBlank()) return systemPrompt to null
        val volatileMarkers = listOf(
            "\n\n## Retrieved Memories",
            "\n\n## Relevant Past Excerpts",
            "\n\n## Memory Note",
            "\n\n## Routing Hint",
            "\n\n## Life Hub Context",
            "\n\n## Vision Extraction Hint",
            "\n\n## Current Time",
            "\n\n## Approved External Web Results",
        )
        val splitAt = volatileMarkers.mapNotNull { marker ->
            systemPrompt.indexOf(marker).takeIf { it >= 0 }
        }.minOrNull() ?: return systemPrompt to null
        val stable = systemPrompt.substring(0, splitAt).trimEnd()
        val volatile = systemPrompt.substring(splitAt).trim()
        return stable.takeIf { it.isNotBlank() } to volatile.takeIf { it.isNotBlank() }
    }

    companion object {
        /** [InferenceRequest.options] key: Gemini 3+ thinking level ("minimal", "low", "medium", "high"). */
        const val THINKING_LEVEL: String = "thinking_level"

        /** [InferenceRequest.options] key: Gemini 2.5 thinking budget in tokens (0 = off). */
        const val THINKING_BUDGET: String = "thinking_budget"

        /** Identifies native Gemini/Imagen image-generation models that require `responseModalities = ["TEXT", "IMAGE"]` and no function declarations. */
        fun isGeminiImageModel(modelId: String): Boolean {
            val lower = modelId.removePrefix("models/").lowercase()
            return "nano-banana" in lower ||
                lower.startsWith("imagen") ||
                ("image" in lower && ("gemini" in lower || "flash" in lower || "pro" in lower))
        }

        private val GEMINI_UNSUPPORTED_SCHEMA_KEYS = setOf(
            "\$schema",
            "\$defs",
            "definitions",
            "\$id",
            "additionalProperties",
            "default",
            "examples",
            "title",
            "const",
            "exclusiveMinimum",
            "exclusiveMaximum",
        )
    }
}

/** Gemini audio transcription via `generateContent` with inline audio (T-R1-PROV-04 / T-R1-VOICE-03). */
class GeminiAudioTranscription(
    private val broker: EgressBroker,
    private val credentials: CredentialResolver,
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun transcribe(
        account: ProviderAccount,
        modelId: String,
        audioBase64: String,
        mimeType: String,
        languageHint: String? = null,
        vocabularyPrompt: String? = null,
    ): Outcome<String> {
        val apiKey = when (val k = credentials.resolveApiKey(account)) {
            is Outcome.Failure -> return k
            is Outcome.Success -> k.value ?: return Outcome.Failure(KiraError.Auth("Gemini requires an API key"))
        }
        val client = when (val c = ProviderHttp.clientFor(broker, account)) {
            is Outcome.Failure -> return c
            is Outcome.Success -> c.value
        }
        val modelPath = if (modelId.startsWith("models/")) modelId else "models/$modelId"
        val url = ProviderHttp.endpoint(account.baseUrl, "/v1beta/$modelPath:generateContent")
        val prompt = buildString {
            append("Transcribe the speech verbatim in its original language. Output only the transcript text.")
            if (!languageHint.isNullOrBlank()) append(" Language hint: $languageHint.")
            if (!vocabularyPrompt.isNullOrBlank()) append(" Domain terms: $vocabularyPrompt.")
        }
        val lowerModel = modelId.lowercase()
        val thinkingCfg = when {
            lowerModel.startsWith("gemini-3") || lowerModel.startsWith("gemini-4") ->
                buildJsonObject { put("thinkingLevel", "minimal") }
            lowerModel.startsWith("gemini-2.5") ->
                buildJsonObject { put("thinkingBudget", 0) }
            else -> null
        }
        val body = buildJsonObject {
            put(
                "contents",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("role", "user")
                            put(
                                "parts",
                                buildJsonArray {
                                    add(buildJsonObject { put("text", prompt) })
                                    add(
                                        buildJsonObject {
                                            put("inlineData", buildJsonObject { put("mimeType", mimeType); put("data", audioBase64) })
                                        },
                                    )
                                },
                            )
                        },
                    )
                },
            )
            put(
                "generationConfig",
                buildJsonObject {
                    put("temperature", 0.0)
                    put("maxOutputTokens", 1024)
                    thinkingCfg?.let { put("thinkingConfig", it) }
                },
            )
        }
        val started = TimeSource.Monotonic.markNow()
        return try {
            val response = client.post(url) {
                contentType(ContentType.Application.Json)
                header("x-goog-api-key", apiKey)
                setBody(body.toString())
            }
            val text = response.bodyAsText()
            if (response.status.value !in 200..299) {
                return Outcome.Failure(ProviderHttp.mapHttpError(response.status.value, text, response.headers))
            }
            val root = json.parseToJsonElement(text).jsonObject
            val candidate = root["candidates"]?.jsonArray?.firstOrNull() as? JsonObject
            val parts = (candidate?.get("content") as? JsonObject)?.get("parts")?.jsonArray.orEmpty()
            val transcript = parts
                .filter { (it as? JsonObject)?.get("thought")?.jsonPrimitive?.booleanOrNull != true }
                .mapNotNull { (it as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull }
                .joinToString("").trim()
            KiraLog.i(
                "GeminiAudioTranscription",
                "transcribed model=$modelId mime=$mimeType b64Len=${audioBase64.length} ms=${started.elapsedNow().inWholeMilliseconds} chars=${transcript.length}",
            )
            Outcome.Success(transcript)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Outcome.Failure(t.toKiraError())
        }
    }
}
