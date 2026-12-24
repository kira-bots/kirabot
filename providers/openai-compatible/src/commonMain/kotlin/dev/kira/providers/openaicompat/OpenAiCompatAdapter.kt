package dev.kira.providers.openaicompat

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
import dev.kira.domain.providers.StrictJsonSchema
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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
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
import kotlin.math.roundToLong

/**
 * OpenAI-compatible Chat Completions adapter for OpenRouter, Ollama, LM Studio, `llama.cpp` server,
 * vLLM and custom endpoints (T-R1-PROV-05, architecture §7.1, ADR-012, ADR-019).
 *
 * - Tolerant SSE parser handling server variations (`reasoning_content` / `reasoning`, chunked tool calls,
 *   trailing usage chunks, optional `[DONE]`).
 * - Automatically attaches OpenRouter attribution headers when targeting `openrouter.ai` unless overridden.
 * - Cleartext LAN/localhost servers are governed by [ProviderAccount.allowCleartext] + [EgressBroker].
 */
class OpenAiCompatAdapter(
    private val broker: EgressBroker,
    private val credentials: CredentialResolver,
) : InferencePort {
    override val dialect: Dialect = Dialect.OPENAI_CHAT_COMPAT
    override val decisionProfile: DecisionProfile = DecisionProfiles.OPENAI_CHAT_COMPAT

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun listModels(account: ProviderAccount): Outcome<List<RemoteModel>> {
        val apiKey = when (val k = credentials.resolveApiKey(account)) {
            is Outcome.Failure -> return k
            is Outcome.Success -> k.value
        }
        val client = when (val c = ProviderHttp.clientFor(broker, account)) {
            is Outcome.Failure -> return c
            is Outcome.Success -> c.value
        }
        return try {
            val response = client.get(ProviderHttp.endpoint(account.baseUrl, "/models")) {
                applyHeaders(account, apiKey)
            }
            val body = response.bodyAsText()
            if (response.status.value !in 200..299) {
                return Outcome.Failure(ProviderHttp.mapHttpError(response.status.value, body, response.headers))
            }
            val parsed = json.parseToJsonElement(body)
            val list = when (parsed) {
                is JsonObject -> parsed["data"]?.jsonArray ?: parsed["models"]?.jsonArray.orEmpty()
                is JsonArray -> parsed
                else -> emptyList()
            }
            val models = list.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val modelType = obj["type"]?.jsonPrimitive?.contentOrNull?.lowercase()
                if (modelType == "embedding" || modelType == "embeddings") return@mapNotNull null
                val id = obj["id"]?.jsonPrimitive?.contentOrNull
                    ?: obj["name"]?.jsonPrimitive?.contentOrNull
                    ?: return@mapNotNull null
                val recommendedApi = obj["recommended_api"]?.jsonPrimitive?.contentOrNull?.lowercase()
                val apiObj = obj["api"] as? JsonObject
                val systemOneBaseUrl = (apiObj?.get("systemone") as? JsonObject)
                    ?.get("base_url")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                val isDecision = modelType == "decision" || recommendedApi == "systemone"
                val kind = if (isDecision) RemoteModelKind.DECISION else RemoteModelKind.CHAT
                val inputPriceUsd = (((obj["cost"] as? JsonObject)?.get("text") as? JsonObject)?.get("input") as? JsonObject)
                    ?.get("price")?.jsonPrimitive?.doubleOrNull
                val inputPriceMicros = inputPriceUsd?.let { (it * 1_000_000.0).roundToLong() }
                val limitObj = obj["limit"] as? JsonObject
                val ctx = obj["context_length"]?.jsonPrimitive?.intOrNull
                    ?: obj["context_window"]?.jsonPrimitive?.intOrNull
                    ?: limitObj?.get("context")?.jsonPrimitive?.intOrNull
                val maxOut = limitObj?.get("output")?.jsonPrimitive?.intOrNull
                val supported = obj["supported_parameters"]?.jsonArray
                    ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                    ?.toSet()
                val capObj = obj["capabilities"] as? JsonObject
                val inputModalities = (obj["modalities"] as? JsonObject)
                    ?.get("input")?.jsonArray
                    ?.mapNotNull { it.jsonPrimitive.contentOrNull?.lowercase() }
                    .orEmpty()
                val hasVision = inputModalities.any { it.startsWith("image/") || it == "image" }
                val hasAudioIn = inputModalities.any { it.startsWith("audio/") || it == "audio" }
                val hasPdf = inputModalities.any { it == "application/pdf" || it == "pdf" }
                val capTools = (capObj?.get("tools") as? JsonObject)?.get("supported")?.jsonPrimitive?.booleanOrNull
                    ?: capObj?.get("tools")?.jsonPrimitive?.booleanOrNull
                val reasoningObj = capObj?.get("reasoning") as? JsonObject
                val capReasoning = reasoningObj?.get("supported")?.jsonPrimitive?.booleanOrNull
                    ?: capObj?.get("reasoning")?.jsonPrimitive?.booleanOrNull
                val capEfforts = reasoningObj?.get("effort")?.jsonArray
                    ?.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.lowercase() }
                    ?.filter { it.isNotEmpty() }
                    .orEmpty()
                val capStructured = capObj?.get("structured_output")?.jsonPrimitive?.booleanOrNull
                val caps = if (ctx != null || supported != null || capObj != null || inputModalities.isNotEmpty() || isDecision) {
                    CapabilitySet(
                        vision = hasVision,
                        pdf = hasPdf,
                        audioIn = hasAudioIn,
                        tools = capTools ?: supported?.contains("tools") ?: false,
                        decision = isDecision,
                        reasoning = capReasoning ?: false,
                        jsonSchema = capStructured ?: supported?.contains("response_format") ?: false,
                        contextWindow = ctx ?: 32_768,
                        maxOutputTokens = if (isDecision) 0 else (maxOut ?: 4_096),
                        reasoningEfforts = capEfforts,
                    )
                } else {
                    null
                }
                RemoteModel(
                    id = id,
                    displayName = obj["name"]?.jsonPrimitive?.contentOrNull ?: id,
                    ownedBy = obj["owned_by"]?.jsonPrimitive?.contentOrNull,
                    contextWindow = ctx,
                    capabilities = caps,
                    kind = kind,
                    recommendedApi = recommendedApi,
                    decisionBaseUrl = systemOneBaseUrl,
                    inputPriceMicrosPerMillion = inputPriceMicros,
                )
            }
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
            is Outcome.Success -> k.value
        }
        val client = when (val c = ProviderHttp.clientFor(broker, request.account)) {
            is Outcome.Failure -> {
                send(InferenceEvent.Failed(c.error))
                return@channelFlow
            }
            is Outcome.Success -> c.value
        }
        val payload = buildChatCompletionsRequestBody(request).toString()
        val payloadBytes = payload.encodeToByteArray().size
        val startMark = kotlin.time.TimeSource.Monotonic.markNow()
        KiraLog.i(
            "OpenAiCompat",
            "stream start model=${request.route.modelId} messages=${request.messages.size} tools=${request.tools.size} payloadBytes=$payloadBytes effort=${request.options["reasoning_effort"]?.jsonPrimitive?.contentOrNull ?: "default"}",
        )
        // The call each `index` is currently streaming. Gemini's OpenAI-compatible endpoint can stream parallel calls
        // without distinct indexes, so a delta with a new `id` always starts a new call (live Android run 46801334517).
        val activeCallsByIndex = mutableMapOf<Int, String>()
        val startedCalls = linkedSetOf<String>()
        val signatures = mutableMapOf<String, String>()
        var lastUsage: TokenUsage? = null
        var stopReason = StopReason.END_TURN
        var sawToolCall = false
        var sawTerminalEvent = false
        var failed = false

        try {
            client.preparePost(ProviderHttp.endpoint(request.account.baseUrl, "/chat/completions")) {
                contentType(ContentType.Application.Json)
                header(HttpHeaders.Accept, "text/event-stream")
                applyHeaders(request.account, apiKey, sessionId = request.promptCacheKey)
                setBody(payload)
            }.execute { response ->
                if (response.status.value !in 200..299) {
                    val errBody = response.bodyAsText()
                    KiraLog.e("OpenAiCompat", "stream HTTP ${response.status.value} model=${request.route.modelId} body=${errBody.take(300)}")
                    failed = true
                    send(InferenceEvent.Failed(ProviderHttp.mapHttpError(response.status.value, errBody, response.headers)))
                    return@execute
                }
                response.bodyAsChannel().parseSseEvents().collect { sse ->
                    if (failed) return@collect
                    val data = sse.data.trim()
                    if (data.isEmpty()) return@collect
                    if (data == "[DONE]") {
                        sawTerminalEvent = true
                        return@collect
                    }
                    val chunk = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: return@collect

                    // A provider can report an error inside a stream that already started (OpenRouter sends an `error`
                    // object, sometimes with finish_reason "error"). The reply failed: a later [DONE] must not turn it
                    // into a completed answer, and nothing it started may run (#112).
                    (chunk["error"] as? JsonObject)?.let { err ->
                        val status = err["code"]?.jsonPrimitive?.intOrNull?.takeIf { it in 400..599 } ?: 502
                        failed = true
                        send(InferenceEvent.Failed(ProviderHttp.mapHttpError(status, data, response.headers)))
                        return@collect
                    }

                    (chunk["usage"] as? JsonObject)?.let { u ->
                        val promptDetails = u["prompt_tokens_details"] as? JsonObject
                        val completionDetails = u["completion_tokens_details"] as? JsonObject
                        val cached = promptDetails?.get("cached_tokens")?.jsonPrimitive?.longOrNull
                            ?: u["prompt_cache_hit_tokens"]?.jsonPrimitive?.longOrNull
                            ?: 0L
                        val reasoningTokens = completionDetails?.get("reasoning_tokens")?.jsonPrimitive?.longOrNull ?: 0L
                        lastUsage = TokenUsage(
                            inputTokens = u["prompt_tokens"]?.jsonPrimitive?.longOrNull ?: 0L,
                            cachedInputTokens = cached,
                            outputTokens = u["completion_tokens"]?.jsonPrimitive?.longOrNull ?: 0L,
                            reasoningTokens = reasoningTokens,
                        )
                    }

                    val choice = chunk["choices"]?.jsonArray?.firstOrNull() as? JsonObject ?: return@collect
                    val delta = choice["delta"] as? JsonObject
                    if (delta != null) {
                        val reasoning = delta["reasoning_content"]?.jsonPrimitive?.contentOrNull
                            ?: delta["reasoning"]?.jsonPrimitive?.contentOrNull
                        if (!reasoning.isNullOrEmpty()) send(InferenceEvent.ReasoningSummaryDelta(reasoning))

                        val content = delta["content"]?.jsonPrimitive?.contentOrNull
                        if (!content.isNullOrEmpty()) send(InferenceEvent.TextDelta(content))

                        delta["tool_calls"]?.jsonArray.orEmpty().forEach { tcEl ->
                            val tc = tcEl as? JsonObject ?: return@forEach
                            val index = tc["index"]?.jsonPrimitive?.intOrNull ?: 0
                            val fn = tc["function"] as? JsonObject
                            val id = tc["id"]?.jsonPrimitive?.contentOrNull
                            val name = fn?.get("name")?.jsonPrimitive?.contentOrNull
                            val signature = thoughtSignatureOf(tc)
                            if (id != null && id !in startedCalls) {
                                activeCallsByIndex[index] = id
                                startedCalls += id
                                sawToolCall = true
                                send(InferenceEvent.ToolCallStart(callId = id, name = name.orEmpty(), thoughtSignature = signature))
                            }
                            val callId = id ?: activeCallsByIndex[index] ?: "compat_call_$index".also {
                                activeCallsByIndex[index] = it
                                startedCalls += it
                                sawToolCall = true
                                send(InferenceEvent.ToolCallStart(callId = it, name = name.orEmpty(), thoughtSignature = signature))
                            }
                            // Some OpenAI-compatible servers send `id` in chunk 1 with an empty name and `function.name` in chunk 2.
                            if (!name.isNullOrEmpty() && callId in startedCalls && id == null) {
                                send(InferenceEvent.ToolCallStart(callId = callId, name = name, thoughtSignature = signature))
                            }
                            if (signature != null) signatures[callId] = signature
                            val argDelta = fn?.get("arguments")?.jsonPrimitive?.contentOrNull.orEmpty()
                            if (argDelta.isNotEmpty()) send(InferenceEvent.ToolCallArgsDelta(callId, argDelta))
                        }
                    }

                    choice["finish_reason"]?.jsonPrimitive?.contentOrNull?.let { reason ->
                        if (reason == "error") {
                            failed = true
                            send(InferenceEvent.Failed(KiraError.ProviderUnavailable("stream finished with an error")))
                            return@collect
                        }
                        sawTerminalEvent = true
                        stopReason = when (reason) {
                            "stop" -> if (sawToolCall) StopReason.TOOL_USE else StopReason.END_TURN
                            "tool_calls", "function_call" -> StopReason.TOOL_USE
                            "length" -> StopReason.MAX_TOKENS
                            "content_filter" -> StopReason.CONTENT_FILTER
                            else -> StopReason.OTHER
                        }
                    }
                }
            }
            if (!failed) {
                if (!sawTerminalEvent) {
                    send(InferenceEvent.Failed(KiraError.Network("stream ended before completion")))
                } else {
                    startedCalls.forEach { send(InferenceEvent.ToolCallEnd(it, thoughtSignature = signatures[it])) }
                    lastUsage?.let { u ->
                        KiraLog.i(
                            "OpenAiCompat",
                            "stream done model=${request.route.modelId} ms=${startMark.elapsedNow().inWholeMilliseconds} stop=$stopReason in=${u.inputTokens} cached=${u.cachedInputTokens} out=${u.outputTokens} toolCalls=${startedCalls.size}",
                        )
                        send(InferenceEvent.Usage(u))
                    }
                    send(InferenceEvent.Completed(stopReason))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            KiraLog.e("OpenAiCompat", "stream exception model=${request.route.modelId}", t)
            send(InferenceEvent.Failed(t.toKiraError()))
        }
    }

    override suspend fun embed(request: EmbedRequest): Outcome<EmbedResult> {
        if (request.texts.isEmpty()) {
            return Outcome.Success(EmbedResult(emptyList(), request.route.modelId))
        }
        val apiKey = when (val k = credentials.resolveApiKey(request.account)) {
            is Outcome.Failure -> return k
            is Outcome.Success -> k.value
        }
        val client = when (val c = ProviderHttp.clientFor(broker, request.account)) {
            is Outcome.Failure -> return c
            is Outcome.Success -> c.value
        }
        val body = buildJsonObject {
            put("model", request.route.modelId)
            put("input", buildJsonArray { request.texts.forEach { add(JsonPrimitive(it)) } })
            request.dimensions?.let { put("dimensions", it) }
        }
        return try {
            val response = client.post(ProviderHttp.endpoint(request.account.baseUrl, "/embeddings")) {
                contentType(ContentType.Application.Json)
                applyHeaders(request.account, apiKey)
                setBody(body.toString())
            }
            val text = response.bodyAsText()
            if (response.status.value !in 200..299) {
                return Outcome.Failure(ProviderHttp.mapHttpError(response.status.value, text, response.headers))
            }
            val root = json.parseToJsonElement(text).jsonObject
            val vectors = root["data"]?.jsonArray.orEmpty()
                .sortedBy { (it as? JsonObject)?.get("index")?.jsonPrimitive?.longOrNull ?: 0L }
                .map { item ->
                    val arr = (item as JsonObject)["embedding"]!!.jsonArray
                    FloatArray(arr.size) { i -> arr[i].jsonPrimitive.float }
                }
            val usage = (root["usage"] as? JsonObject)?.let { u ->
                TokenUsage(inputTokens = u["prompt_tokens"]?.jsonPrimitive?.longOrNull ?: 0L)
            } ?: TokenUsage()
            KiraLog.i("OpenAiCompat", "embed done model=${request.route.modelId} count=${vectors.size} in=${usage.inputTokens}")
            Outcome.Success(EmbedResult(vectors = vectors, modelId = request.route.modelId, usage = usage))
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Outcome.Failure(t.toKiraError())
        }
    }

    /**
     * Single-pass System One Decisions API (`POST .../systemone/v1/systemone`) supporting OpenCode Go,
     * TypeSafe AI, and OpenRouter decision models (`gemini-decision-2`, `jev-1.16`, `gpt-6-luna-decision`).
     */
    override suspend fun decide(request: DecisionRequest): Outcome<DecisionResult> {
        val apiKey = when (val k = credentials.resolveApiKey(request.account)) {
            is Outcome.Failure -> return k
            is Outcome.Success -> k.value
        }
        val client = when (val c = ProviderHttp.clientFor(broker, request.account)) {
            is Outcome.Failure -> return c
            is Outcome.Success -> c.value
        }
        val url = resolveSystemOneEndpoint(request.account.baseUrl, request.apiBaseUrl)
        val body = buildSystemOneDecisionBody(request).toString()
        val started = kotlin.time.TimeSource.Monotonic.markNow()
        return try {
            val response = client.post(url) {
                contentType(ContentType.Application.Json)
                applyHeaders(request.account, apiKey)
                setBody(body)
            }
            val raw = response.bodyAsText()
            val latencyMs = started.elapsedNow().inWholeMilliseconds
            if (response.status.value !in 200..299) {
                KiraLog.e("OpenAiCompat", "decide HTTP ${response.status.value} model=${request.modelId} url=$url body=${raw.take(260)}")
                return Outcome.Failure(ProviderHttp.mapHttpError(response.status.value, raw, response.headers))
            }
            val root = json.parseToJsonElement(raw).jsonObject
            val answersObj = root["answers"] as? JsonObject
                ?: return Outcome.Failure(KiraError.ProviderUnavailable("decisions response missing answers"))
            val parsedAnswers = parseSystemOneAnswers(answersObj)
            val usageObj = root["usage"] as? JsonObject
            val usage = usageObj?.let { u ->
                TokenUsage(
                    inputTokens = u["input_tokens"]?.jsonPrimitive?.longOrNull ?: 0L,
                    outputTokens = u["output_tokens"]?.jsonPrimitive?.longOrNull ?: 0L,
                )
            }
            val costMicrosOverride = usageObj?.get("cost")?.jsonPrimitive?.doubleOrNull
                ?.takeIf { it > 0.0 }
                ?.let { (it * 1_000_000.0).roundToLong() }
            KiraLog.i(
                "OpenAiCompat",
                "decide done model=${request.modelId} ms=$latencyMs in=${usage?.inputTokens ?: 0} answers=${parsedAnswers.size}",
            )
            Outcome.Success(
                DecisionResult(
                    modelId = root["model"]?.jsonPrimitive?.contentOrNull ?: request.modelId,
                    answers = parsedAnswers,
                    usage = usage,
                    costMicrosOverride = costMicrosOverride,
                    latencyMs = latencyMs,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Outcome.Failure(t.toKiraError())
        }
    }

    internal fun resolveSystemOneEndpoint(accountBaseUrl: String, discoveredApiBaseUrl: String?): String {
        val explicit = discoveredApiBaseUrl?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
        if (explicit != null) {
            return if (explicit.endsWith("/systemone")) explicit else "$explicit/systemone"
        }
        val clean = accountBaseUrl.trim().trimEnd('/')
        val lower = clean.lowercase()
        return when {
            lower.endsWith("/systemone") -> clean
            lower.endsWith("/systemone/v1") -> "$clean/systemone"
            lower.endsWith("/openai/v1") -> clean.substring(0, clean.length - "/openai/v1".length) + "/systemone/v1/systemone"
            else -> "$clean/systemone"
        }
    }

    internal fun buildSystemOneDecisionBody(request: DecisionRequest): JsonObject = buildJsonObject {
        put("model", request.modelId)
        put("state", request.stateText)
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
                                                q.trueDescription?.let { put("true", it) }
                                                q.falseDescription?.let { put("false", it) }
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

    private fun parseSystemOneAnswers(obj: JsonObject): Map<String, DecisionAnswer> = buildMap {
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

    /** The Chat Completions `input_audio.format` for an audio MIME type, e.g. audio/x-wav is "wav", audio/mpeg is "mp3". */
    private fun audioFormat(mime: String): String = when (val subtype = mime.substringAfter('/').substringBefore(';').trim()) {
        "wav", "x-wav", "wave", "vnd.wave" -> "wav"
        "mpeg", "mp3", "mpeg3", "x-mpeg-3" -> "mp3"
        "mp4", "x-m4a", "m4a" -> "m4a"
        else -> subtype.removePrefix("x-")
    }

    internal fun buildChatCompletionsRequestBody(request: InferenceRequest): JsonObject = buildJsonObject {
        put("model", request.route.modelId)
        put("stream", true)
        put("stream_options", buildJsonObject { put("include_usage", true) })
        request.maxOutputTokens?.let { put("max_tokens", it) }
        if (!isReasoningModel(request)) {
            request.temperature?.let { put("temperature", it) }
        }
        request.options["reasoning_effort"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let {
            put("reasoning_effort", it)
        }
        // Keep the system prompt byte-identical across turns so prefix prompt caching (e.g. OpenCode Go 98% cache
        // discount) hits consistently; move volatile time & retrieved-memory suffixes onto the latest user message.
        val (stableSystem, volatileSuffix) = splitVolatileSystemSections(request.systemPrompt)
        val lastUserIdx = request.messages.indexOfLast { it.role == MessageRole.USER }
        val effectiveSystem = if (lastUserIdx < 0 && !volatileSuffix.isNullOrBlank()) {
            listOfNotNull(stableSystem?.takeIf { it.isNotBlank() }, volatileSuffix).joinToString("\n\n")
        } else {
            stableSystem
        }
        put(
            "messages",
            buildJsonArray {
                effectiveSystem?.takeIf { it.isNotBlank() }?.let { sys ->
                    add(buildJsonObject { put("role", "system"); put("content", sys) })
                }
                request.messages.forEachIndexed { idx, msg ->
                    val toolCalls = msg.parts.filterIsInstance<InferencePart.ToolCall>()
                    val toolResults = msg.parts.filterIsInstance<InferencePart.ToolResult>()
                    val attachments = msg.parts.filterIsInstance<InferencePart.Attachment>()
                    val textParts = msg.parts.filterIsInstance<InferencePart.Text>()
                    val suffixNote = if (idx == lastUserIdx && !volatileSuffix.isNullOrBlank()) "\n\n$volatileSuffix" else ""

                    if (toolResults.isNotEmpty()) {
                        toolResults.forEach { tr ->
                            add(
                                buildJsonObject {
                                    put("role", "tool")
                                    put("tool_call_id", tr.callId)
                                    put("content", tr.content)
                                },
                            )
                        }
                    } else if (attachments.any { it.base64Data != null }) {
                        // Every attachment the mapper sends as bytes goes out as bytes: images as image_url, PDFs as a
                        // file part and audio as input_audio (Chat Completions content parts). Dropping them left the
                        // model answering about a file it never received (#110).
                        val contentArray = buildJsonArray {
                            textParts.forEach { add(buildJsonObject { put("type", "text"); put("text", it.text) }) }
                            attachments.forEach { att ->
                                val data = att.base64Data
                                val mime = att.mime.lowercase()
                                when {
                                    data != null && mime.startsWith("image/") -> add(
                                        buildJsonObject {
                                            put("type", "image_url")
                                            put("image_url", buildJsonObject { put("url", "data:${att.mime};base64,$data") })
                                        },
                                    )
                                    data != null && mime == "application/pdf" -> add(
                                        buildJsonObject {
                                            put("type", "file")
                                            put(
                                                "file",
                                                buildJsonObject {
                                                    put("filename", att.filename ?: "document.pdf")
                                                    put("file_data", "data:application/pdf;base64,$data")
                                                },
                                            )
                                        },
                                    )
                                    data != null && mime.startsWith("audio/") -> add(
                                        buildJsonObject {
                                            put("type", "input_audio")
                                            put(
                                                "input_audio",
                                                buildJsonObject {
                                                    put("data", data)
                                                    put("format", audioFormat(mime))
                                                },
                                            )
                                        },
                                    )
                                    att.extractedText != null -> add(buildJsonObject { put("type", "text"); put("text", att.extractedText) })
                                }
                            }
                            if (suffixNote.isNotEmpty()) add(buildJsonObject { put("type", "text"); put("text", suffixNote.trimStart()) })
                        }
                        add(buildJsonObject { put("role", msg.role.wire); put("content", contentArray) })
                    } else {
                        val combinedText = buildString {
                            textParts.forEach { append(it.text) }
                            attachments.mapNotNull { it.extractedText }.forEach {
                                if (isNotEmpty()) append("\n\n")
                                append(it)
                            }
                            if (suffixNote.isNotEmpty()) {
                                if (isNotEmpty()) append(suffixNote) else append(suffixNote.trimStart())
                            }
                        }
                        add(
                            buildJsonObject {
                                put("role", msg.role.wire)
                                put("content", if (combinedText.isEmpty() && toolCalls.isNotEmpty()) JsonPrimitive("") else JsonPrimitive(combinedText))
                                if (toolCalls.isNotEmpty()) {
                                    put(
                                        "tool_calls",
                                        buildJsonArray {
                                            toolCalls.forEach { tc ->
                                                add(
                                                    buildJsonObject {
                                                        put("id", tc.callId)
                                                        put("type", "function")
                                                        put("function", buildJsonObject { put("name", tc.name); put("arguments", tc.argsJson) })
                                                        // Gemini 3 and later reject a follow-up whose function call lacks the
                                                        // signature it was sent with (HTTP 400; live Android run 46799563730).
                                                        tc.thoughtSignature?.let { sig ->
                                                            put("extra_content", buildJsonObject { put("google", buildJsonObject { put("thought_signature", sig) }) })
                                                        }
                                                    },
                                                )
                                            }
                                        },
                                    )
                                }
                            },
                        )
                    }
                }
            },
        )
        if (request.tools.isNotEmpty()) {
            put(
                "tools",
                buildJsonArray {
                    request.tools.forEach { tool ->
                        add(
                            buildJsonObject {
                                put("type", "function")
                                put(
                                    "function",
                                    buildJsonObject {
                                        put("name", tool.name)
                                        put("description", tool.description)
                                        put("parameters", tool.inputSchema)
                                    },
                                )
                            },
                        )
                    }
                },
            )
            val choiceEl: JsonElement = when (val c = request.toolChoice) {
                ToolChoice.Auto -> JsonPrimitive("auto")
                ToolChoice.None -> JsonPrimitive("none")
                ToolChoice.Required -> JsonPrimitive("required")
                is ToolChoice.Specific -> buildJsonObject {
                    put("type", "function")
                    put("function", buildJsonObject { put("name", c.name) })
                }
            }
            put("tool_choice", choiceEl)
        }
        if (request.enableWebSearch && "openrouter.ai" in request.account.baseUrl.lowercase()) {
            put("plugins", buildJsonArray { add(buildJsonObject { put("id", "web") }) })
        }
        request.responseSchema?.let { schema ->
            if ("deepseek.com" in request.account.baseUrl.lowercase()) {
                // DeepSeek's Chat Completions API supports json_object but rejects OpenAI's strict json_schema envelope.
                put("response_format", buildJsonObject { put("type", "json_object") })
            } else {
                put(
                    "response_format",
                    buildJsonObject {
                        put("type", "json_schema")
                        put(
                            "json_schema",
                            buildJsonObject {
                                put("name", schema.name)
                                put("schema", schema.schema)
                                put("strict", schema.strict && StrictJsonSchema.accepts(schema.schema))
                            },
                        )
                    },
                )
            }
        }
    }

    /** Gemini's OpenAI-compatible endpoint puts a function call's thought signature in `extra_content.google`. */
    private fun thoughtSignatureOf(toolCall: JsonObject): String? {
        val google = (toolCall["extra_content"] as? JsonObject)?.get("google") as? JsonObject ?: return null
        return (google["thought_signature"] ?: google["thoughtSignature"])?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() }
    }

    private fun splitVolatileSystemSections(systemPrompt: String?): Pair<String?, String?> {
        if (systemPrompt.isNullOrBlank()) return null to null
        val markers = listOf(
            "\n\n## Retrieved Memories",
            "\n\n## Relevant Past Excerpts",
            "\n\n## Memory Note",
            "\n\n## Routing Hint",
            "\n\n## Life Hub Context",
            "\n\n## Vision Extraction Hint",
            "\n\n## Current Time",
            "\n\n## Approved External Web Results",
        )
        val splitIdx = markers.mapNotNull { m -> systemPrompt.indexOf(m).takeIf { it >= 0 } }.minOrNull()
            ?: return systemPrompt to null
        val stable = systemPrompt.substring(0, splitIdx).trimEnd()
        val volatile = systemPrompt.substring(splitIdx).trim()
        return stable.ifBlank { null } to volatile.ifBlank { null }
    }

    private fun isReasoningModel(request: InferenceRequest): Boolean {
        if (request.route.capabilityOverrides.reasoning == true) return true
        val modelPart = request.route.modelId.substringAfter('/').lowercase()
        return modelPart.startsWith("o1") ||
            modelPart.startsWith("o3") ||
            modelPart.startsWith("o4") ||
            modelPart.startsWith("gpt-5") ||
            modelPart.startsWith("gpt-6") ||
            modelPart.startsWith("hy4") ||
            modelPart.startsWith("deepseek-reasoner") ||
            modelPart.startsWith("deepseek-r1") ||
            modelPart.startsWith("deepseek-v4")
    }

    private fun io.ktor.client.request.HttpRequestBuilder.applyHeaders(
        account: ProviderAccount,
        apiKey: String?,
        sessionId: String? = null,
    ) {
        if (apiKey != null) header(HttpHeaders.Authorization, "Bearer $apiKey")
        val lowerBase = account.baseUrl.lowercase()
        if ("openrouter.ai" in lowerBase) {
            // Only send HTTP-Referer when explicitly configured (avoid unconfirmed hard-coded domain, Issue #20).
            if (!account.extraHeaders.containsKey("X-Title")) header("X-Title", OPENROUTER_TITLE)
        }
        if ("opencode.ai" in lowerBase) {
            // Required by OpenCode Go on every inference request (chat, planner, memory extraction, embeddings):
            // identify client UA and attach a stable session ID for routing and 98%-off prompt caching.
            if (!account.extraHeaders.containsKey(HttpHeaders.UserAgent)) header(HttpHeaders.UserAgent, OPENCODE_USER_AGENT)
            if (!account.extraHeaders.containsKey(OPENCODE_SESSION_HEADER)) {
                header(OPENCODE_SESSION_HEADER, sessionId?.takeIf { it.isNotBlank() } ?: "kira-${account.id.value}")
            }
        }
        account.extraHeaders.forEach { (k, v) -> header(k, v) }
    }

    companion object {
        const val OPENROUTER_TITLE: String = "Kira Assistant"
        const val OPENCODE_USER_AGENT: String = "Kira/1.0"
        const val OPENCODE_SESSION_HEADER: String = "x-opencode-session"
    }
}
