package dev.kira.providers.openai

import dev.kira.core.model.KiraError
import dev.kira.core.model.MessageRole
import dev.kira.core.model.Outcome
import dev.kira.core.net.EgressBroker
import dev.kira.core.net.toKiraError
import dev.kira.domain.providers.CredentialResolver
import dev.kira.domain.providers.DecisionProfile
import dev.kira.domain.providers.DecisionProfiles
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
import dev.kira.domain.providers.StopReason
import dev.kira.domain.providers.StrictJsonSchema
import dev.kira.domain.providers.TokenUsage
import dev.kira.domain.providers.ToolChoice
import dev.kira.domain.providers.parseSseEvents
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.forms.formData
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlin.coroutines.cancellation.CancellationException

/**
 * OpenAI Responses API adapter (T-R1-PROV-02, architecture §7.1, ADR-019).
 *
 * - `POST /v1/responses` with `stream: true`, `store: false`, `prompt_cache_key` = chat ID.
 * - Supports text, images (`input_image`), PDFs (`input_file`), strict function tools, `web_search_preview`,
 *   structured JSON outputs, reasoning summaries, citations and cached token usage.
 * - Never retries streaming calls automatically; cancellation closes the underlying HTTP stream immediately.
 */
class OpenAiResponsesAdapter(
    private val broker: EgressBroker,
    private val credentials: CredentialResolver,
) : InferencePort {
    override val dialect: Dialect = Dialect.OPENAI_RESPONSES
    override val decisionProfile: DecisionProfile = DecisionProfiles.OPENAI_RESPONSES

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
                if (apiKey != null) header(HttpHeaders.Authorization, "Bearer $apiKey")
                account.extraHeaders.forEach { (k, v) -> header(k, v) }
            }
            val body = response.bodyAsText()
            if (response.status.value !in 200..299) {
                return Outcome.Failure(ProviderHttp.mapHttpError(response.status.value, body, response.headers))
            }
            val root = json.parseToJsonElement(body).jsonObject
            val models = root["data"]?.jsonArray.orEmpty().mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                RemoteModel(
                    id = id,
                    displayName = id,
                    ownedBy = obj["owned_by"]?.jsonPrimitive?.contentOrNull,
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
        val payload = buildResponsesRequestBody(request).toString()
        val callIdByItemId = mutableMapOf<String, String>()
        val argsDeltaSeen = mutableSetOf<String>()
        val endedCalls = mutableSetOf<String>()
        var sawToolCall = false
        var completedEmitted = false

        try {
            client.preparePost(ProviderHttp.endpoint(request.account.baseUrl, "/responses")) {
                contentType(ContentType.Application.Json)
                header(HttpHeaders.Accept, "text/event-stream")
                if (apiKey != null) header(HttpHeaders.Authorization, "Bearer $apiKey")
                request.account.extraHeaders.forEach { (k, v) -> header(k, v) }
                setBody(payload)
            }.execute { response ->
                if (response.status.value !in 200..299) {
                    val errBody = response.bodyAsText()
                    completedEmitted = true
                    send(InferenceEvent.Failed(ProviderHttp.mapHttpError(response.status.value, errBody, response.headers)))
                    return@execute
                }
                response.bodyAsChannel().parseSseEvents().collect { sse ->
                    val data = sse.data.trim()
                    if (data.isEmpty() || data == "[DONE]") return@collect
                    val obj = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: return@collect
                    val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: sse.event ?: return@collect
                    when (type) {
                        "response.output_text.delta" -> {
                            val delta = obj["delta"]?.jsonPrimitive?.contentOrNull
                            if (!delta.isNullOrEmpty()) send(InferenceEvent.TextDelta(delta))
                        }
                        "response.reasoning_summary_text.delta" -> {
                            val delta = obj["delta"]?.jsonPrimitive?.contentOrNull
                            if (!delta.isNullOrEmpty()) send(InferenceEvent.ReasoningSummaryDelta(delta))
                        }
                        "response.output_item.added" -> {
                            val item = obj["item"] as? JsonObject ?: return@collect
                            if (item["type"]?.jsonPrimitive?.contentOrNull == "function_call") {
                                val itemId = item["id"]?.jsonPrimitive?.contentOrNull
                                val callId = item["call_id"]?.jsonPrimitive?.contentOrNull ?: itemId ?: return@collect
                                val name = item["name"]?.jsonPrimitive?.contentOrNull ?: return@collect
                                if (itemId != null) callIdByItemId[itemId] = callId
                                sawToolCall = true
                                send(InferenceEvent.ToolCallStart(callId = callId, name = name))
                            }
                        }
                        "response.function_call_arguments.delta" -> {
                            val itemId = obj["item_id"]?.jsonPrimitive?.contentOrNull
                            val callId = obj["call_id"]?.jsonPrimitive?.contentOrNull ?: itemId?.let(callIdByItemId::get) ?: return@collect
                            val delta = obj["delta"]?.jsonPrimitive?.contentOrNull.orEmpty()
                            if (delta.isNotEmpty()) {
                                argsDeltaSeen += callId
                                send(InferenceEvent.ToolCallArgsDelta(callId, delta))
                            }
                        }
                        "response.function_call_arguments.done" -> {
                            val itemId = obj["item_id"]?.jsonPrimitive?.contentOrNull
                            val callId = obj["call_id"]?.jsonPrimitive?.contentOrNull ?: itemId?.let(callIdByItemId::get) ?: return@collect
                            if (callId !in argsDeltaSeen) {
                                val fullArgs = obj["arguments"]?.jsonPrimitive?.contentOrNull.orEmpty()
                                if (fullArgs.isNotEmpty()) send(InferenceEvent.ToolCallArgsDelta(callId, fullArgs))
                            }
                            if (endedCalls.add(callId)) send(InferenceEvent.ToolCallEnd(callId))
                        }
                        "response.output_item.done" -> {
                            val item = obj["item"] as? JsonObject ?: return@collect
                            if (item["type"]?.jsonPrimitive?.contentOrNull == "reasoning" &&
                                item["encrypted_content"] != null
                            ) {
                                send(InferenceEvent.OpaqueReasoning(item.toString()))
                            }
                        }
                        "response.output_text.annotation.added" -> {
                            val ann = obj["annotation"] as? JsonObject ?: return@collect
                            if (ann["type"]?.jsonPrimitive?.contentOrNull == "url_citation") {
                                val url = ann["url"]?.jsonPrimitive?.contentOrNull ?: return@collect
                                send(
                                    InferenceEvent.Citation(
                                        title = ann["title"]?.jsonPrimitive?.contentOrNull,
                                        url = url,
                                    ),
                                )
                            }
                        }
                        "response.completed", "response.incomplete" -> {
                            callIdByItemId.values.forEach { cid ->
                                if (endedCalls.add(cid)) send(InferenceEvent.ToolCallEnd(cid))
                            }
                            val resp = obj["response"] as? JsonObject
                            parseUsage(resp?.get("usage") as? JsonObject)?.let { send(InferenceEvent.Usage(it)) }
                            val stopReason = when {
                                type == "response.incomplete" -> {
                                    val reason = (resp?.get("incomplete_details") as? JsonObject)
                                        ?.get("reason")?.jsonPrimitive?.contentOrNull
                                    when (reason) {
                                        "max_output_tokens" -> StopReason.MAX_TOKENS
                                        "content_filter" -> StopReason.CONTENT_FILTER
                                        else -> StopReason.OTHER
                                    }
                                }
                                sawToolCall -> StopReason.TOOL_USE
                                else -> StopReason.END_TURN
                            }
                            completedEmitted = true
                            send(InferenceEvent.Completed(stopReason))
                        }
                        "response.failed", "error" -> {
                            val errObj = (obj["error"] as? JsonObject)
                                ?: ((obj["response"] as? JsonObject)?.get("error") as? JsonObject)
                            val code = errObj?.get("code")?.jsonPrimitive?.contentOrNull.orEmpty()
                            val msg = errObj?.get("message")?.jsonPrimitive?.contentOrNull?.take(300).orEmpty()
                            val detail = when {
                                code.isNotEmpty() && msg.isNotEmpty() -> "$code: $msg"
                                msg.isNotEmpty() -> msg
                                code.isNotEmpty() -> code
                                else -> type
                            }
                            val mapped = when {
                                "insufficient_quota" in code -> KiraError.Quota(detail)
                                "rate_limit" in code -> KiraError.RateLimit(detail = detail)
                                "invalid" in code -> KiraError.InvalidRequest(detail)
                                else -> KiraError.ProviderUnavailable(detail)
                            }
                            completedEmitted = true
                            send(InferenceEvent.Failed(mapped))
                        }
                    }
                }
            }
            if (!completedEmitted) {
                send(InferenceEvent.Failed(KiraError.Network("stream ended before completion")))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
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
        val bodyObj = buildJsonObject {
            put("model", request.route.modelId)
            put("input", buildJsonArray { request.texts.forEach { add(JsonPrimitive(it)) } })
            request.dimensions?.let { put("dimensions", it) }
        }
        return try {
            val response = client.post(ProviderHttp.endpoint(request.account.baseUrl, "/embeddings")) {
                contentType(ContentType.Application.Json)
                if (apiKey != null) header(HttpHeaders.Authorization, "Bearer $apiKey")
                request.account.extraHeaders.forEach { (k, v) -> header(k, v) }
                setBody(bodyObj.toString())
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
            val usageObj = root["usage"] as? JsonObject
            val usage = TokenUsage(
                inputTokens = usageObj?.get("prompt_tokens")?.jsonPrimitive?.longOrNull ?: 0L,
            )
            Outcome.Success(EmbedResult(vectors = vectors, modelId = request.route.modelId, usage = usage))
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Outcome.Failure(t.toKiraError())
        }
    }

    internal fun buildResponsesRequestBody(request: InferenceRequest): JsonObject = buildJsonObject {
        val isReasoningModel = isReasoningModel(request)
        // Keep `instructions` byte-stable across turns so OpenAI prefix caching (`prompt_cache_key`) hits
        // consistently; move per-turn volatile suffixes onto the latest user message.
        val lastUserIdx = request.messages.indexOfLast { it.role == MessageRole.USER }
        val (stableSystem, volatileTurnContext) = if (lastUserIdx >= 0) {
            splitVolatileSystemSuffix(request.systemPrompt)
        } else {
            request.systemPrompt to null
        }
        put("model", request.route.modelId)
        put("stream", true)
        put("store", false)
        stableSystem?.takeIf { it.isNotBlank() }?.let { put("instructions", it) }
        request.promptCacheKey?.takeIf { it.isNotBlank() }?.let { put("prompt_cache_key", it) }
        request.maxOutputTokens?.let { put("max_output_tokens", it) }
        // A caller may ask for a processing tier ("priority" trades price for latency); none leaves the account default.
        request.options[SERVICE_TIER]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { put("service_tier", it) }
        if (!isReasoningModel) {
            request.temperature?.let { put("temperature", it) }
        } else {
            val effort = request.options["reasoning_effort"]?.jsonPrimitive?.contentOrNull
            val skipSummary = request.options["skip_reasoning_summary"]?.jsonPrimitive?.contentOrNull == "true"
            put(
                "reasoning",
                buildJsonObject {
                    if (!skipSummary) put("summary", "auto")
                    if (!effort.isNullOrBlank()) put("effort", effort)
                },
            )
            if (!skipSummary) {
                put("include", buildJsonArray { add(JsonPrimitive("reasoning.encrypted_content")) })
            }
        }
        put("input", buildInputItems(request, volatileTurnContext, lastUserIdx))

        val toolsArray = buildJsonArray {
            request.tools.forEach { tool ->
                add(
                    buildJsonObject {
                        put("type", "function")
                        put("name", tool.name)
                        put("description", tool.description)
                        put("parameters", tool.inputSchema)
                        // A strict schema OpenAI would reject fails the whole request (HTTP 400); send it non-strict.
                        put("strict", tool.strict && StrictJsonSchema.accepts(tool.inputSchema))
                    },
                )
            }
            if (request.enableWebSearch) {
                add(buildJsonObject { put("type", "web_search") })
            }
        }
        if (toolsArray.isNotEmpty()) {
            put("tools", toolsArray)
            when (val choice = request.toolChoice) {
                ToolChoice.Auto -> put("tool_choice", "auto")
                ToolChoice.None -> put("tool_choice", "none")
                ToolChoice.Required -> put("tool_choice", "required")
                is ToolChoice.Specific -> put(
                    "tool_choice",
                    buildJsonObject { put("type", "function"); put("name", choice.name) },
                )
            }
        }
        request.responseSchema?.let { schema ->
            put(
                "text",
                buildJsonObject {
                    put(
                        "format",
                        buildJsonObject {
                            put("type", "json_schema")
                            put("name", schema.name)
                            put("schema", schema.schema)
                            put("strict", schema.strict && StrictJsonSchema.accepts(schema.schema))
                        },
                    )
                },
            )
        }
    }

    private fun buildInputItems(
        request: InferenceRequest,
        volatileTurnContext: String? = null,
        lastUserIdx: Int = -1,
    ): JsonArray = buildJsonArray {
        request.messages.forEachIndexed { idx, msg ->
            val contentParts = mutableListOf<JsonElement>()
            val opaqueReasoning = mutableListOf<JsonObject>()
            val toolCalls = mutableListOf<InferencePart.ToolCall>()
            val toolResults = mutableListOf<InferencePart.ToolResult>()

            if (idx == lastUserIdx && !volatileTurnContext.isNullOrBlank()) {
                contentParts += buildJsonObject {
                    put("type", "input_text")
                    put("text", volatileTurnContext)
                }
            }

            msg.parts.forEach { part ->
                when (part) {
                    is InferencePart.Text -> contentParts += buildJsonObject {
                        put("type", if (msg.role == MessageRole.ASSISTANT) "output_text" else "input_text")
                        put("text", part.text)
                    }
                    is InferencePart.Attachment -> {
                        when {
                            part.base64Data != null && part.mime.startsWith("image/") -> contentParts += buildJsonObject {
                                put("type", "input_image")
                                put("image_url", "data:${part.mime};base64,${part.base64Data}")
                            }
                            part.base64Data != null && part.mime == "application/pdf" -> contentParts += buildJsonObject {
                                put("type", "input_file")
                                put("filename", part.filename ?: "document.pdf")
                                put("file_data", "data:application/pdf;base64,${part.base64Data}")
                            }
                            part.extractedText != null -> contentParts += buildJsonObject {
                                put("type", "input_text")
                                put("text", part.extractedText)
                            }
                        }
                    }
                    is InferencePart.OpaqueReasoning -> {
                        runCatching { json.parseToJsonElement(part.rawJson).jsonObject }.getOrNull()?.let {
                            opaqueReasoning += it
                        }
                    }
                    is InferencePart.ToolCall -> toolCalls += part
                    is InferencePart.ToolResult -> toolResults += part
                    is InferencePart.ReasoningSummary, is InferencePart.ThinkingBlock -> Unit
                }
            }
            opaqueReasoning.forEach { add(it) }
            if (contentParts.isNotEmpty()) {
                add(
                    buildJsonObject {
                        put("role", msg.role.wire)
                        put("content", JsonArray(contentParts))
                    },
                )
            }
            toolCalls.forEach { tc ->
                add(
                    buildJsonObject {
                        put("type", "function_call")
                        put("call_id", tc.callId)
                        put("name", tc.name)
                        put("arguments", tc.argsJson)
                    },
                )
            }
            toolResults.forEach { tr ->
                add(
                    buildJsonObject {
                        put("type", "function_call_output")
                        put("call_id", tr.callId)
                        put("output", tr.content)
                    },
                )
            }
        }
    }

    private fun parseUsage(obj: JsonObject?): TokenUsage? {
        if (obj == null) return null
        val inputDetails = obj["input_tokens_details"] as? JsonObject
        val outputDetails = obj["output_tokens_details"] as? JsonObject
        return TokenUsage(
            inputTokens = obj["input_tokens"]?.jsonPrimitive?.longOrNull ?: 0L,
            cachedInputTokens = inputDetails?.get("cached_tokens")?.jsonPrimitive?.longOrNull ?: 0L,
            outputTokens = obj["output_tokens"]?.jsonPrimitive?.longOrNull ?: 0L,
            reasoningTokens = outputDetails?.get("reasoning_tokens")?.jsonPrimitive?.longOrNull ?: 0L,
        )
    }

    private fun splitVolatileSystemSuffix(systemPrompt: String?): Pair<String?, String?> {
        if (systemPrompt.isNullOrBlank()) return systemPrompt to null
        val splitAt = VOLATILE_MARKERS.mapNotNull { marker ->
            systemPrompt.indexOf(marker).takeIf { it >= 0 }
        }.minOrNull() ?: return systemPrompt to null
        val stable = systemPrompt.substring(0, splitAt).trimEnd()
        val volatile = systemPrompt.substring(splitAt).trim()
        return stable.takeIf { it.isNotBlank() } to volatile.takeIf { it.isNotBlank() }
    }

    companion object {
        /** [InferenceRequest.options] key for the Responses API `service_tier` ("auto", "default", "flex", "priority"). */
        const val SERVICE_TIER: String = "service_tier"

        private val VOLATILE_MARKERS = listOf(
            "\n\n## Retrieved Memories",
            "\n\n## Relevant Past Excerpts",
            "\n\n## Memory Note",
            "\n\n## Routing Hint",
            "\n\n## Life Hub Context",
            "\n\n## Vision Extraction Hint",
            "\n\n## Current Time",
            "\n\n## Approved External Web Results",
        )
    }

    private fun isReasoningModel(request: InferenceRequest): Boolean {
        if (request.route.capabilityOverrides.reasoning == true) return true
        if (request.options["reasoning_effort"] != null) return true
        val id = request.route.modelId.lowercase()
        return id.startsWith("o1") || id.startsWith("o3") || id.startsWith("o4") || id.startsWith("gpt-5")
    }
}

/** Audio transcription helper (`POST /v1/audio/transcriptions`, T-R1-PROV-02 / T-R1-VOICE-03). */
class OpenAiTranscription(
    private val broker: EgressBroker,
    private val credentials: CredentialResolver,
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun transcribe(
        account: ProviderAccount,
        modelId: String,
        audioBytes: ByteArray,
        filename: String,
        mimeType: String,
        language: String? = null,
        vocabularyPrompt: String? = null,
    ): Outcome<String> {
        val apiKey = when (val k = credentials.resolveApiKey(account)) {
            is Outcome.Failure -> return k
            is Outcome.Success -> k.value
        }
        val client = when (val c = ProviderHttp.clientFor(broker, account)) {
            is Outcome.Failure -> return c
            is Outcome.Success -> c.value
        }
        return try {
            val response = client.post(ProviderHttp.endpoint(account.baseUrl, "/audio/transcriptions")) {
                if (apiKey != null) header(HttpHeaders.Authorization, "Bearer $apiKey")
                setBody(
                    MultiPartFormDataContent(
                        formData {
                            append("model", modelId)
                            if (!language.isNullOrBlank()) append("language", language)
                            if (!vocabularyPrompt.isNullOrBlank()) append("prompt", vocabularyPrompt)
                            append(
                                "file",
                                audioBytes,
                                Headers.build {
                                    append(HttpHeaders.ContentType, mimeType)
                                    append(HttpHeaders.ContentDisposition, "filename=\"$filename\"")
                                },
                            )
                        },
                    ),
                )
            }
            val text = response.bodyAsText()
            if (response.status.value !in 200..299) {
                return Outcome.Failure(ProviderHttp.mapHttpError(response.status.value, text, response.headers))
            }
            val parsed = json.parseToJsonElement(text).jsonObject["text"]?.jsonPrimitive?.contentOrNull
                ?: return Outcome.Failure(KiraError.Unknown("missing transcript text"))
            Outcome.Success(parsed)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Outcome.Failure(t.toKiraError())
        }
    }
}

data class RealtimeClientSecret(
    val value: String,
    val expiresAtEpochSeconds: Long,
)

/**
 * Mints a short-lived ephemeral client secret via `POST /v1/realtime/client_secrets` so the user's
 * long-lived OpenAI API key never travels on the Realtime WebSocket (T-R1-PROV-02, T-R1-VOICE-04, ADR-016).
 */
class OpenAiRealtimeSecrets(
    private val broker: EgressBroker,
    private val credentials: CredentialResolver,
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun mint(
        account: ProviderAccount,
        modelId: String,
        voice: String? = null,
    ): Outcome<RealtimeClientSecret> {
        val apiKey = when (val k = credentials.resolveApiKey(account)) {
            is Outcome.Failure -> return k
            is Outcome.Success -> k.value
        }
        val client = when (val c = ProviderHttp.clientFor(broker, account)) {
            is Outcome.Failure -> return c
            is Outcome.Success -> c.value
        }
        val body = buildJsonObject {
            put(
                "session",
                buildJsonObject {
                    put("type", "realtime")
                    put("model", modelId)
                    if (!voice.isNullOrBlank()) {
                        put("audio", buildJsonObject { put("output", buildJsonObject { put("voice", voice) }) })
                    }
                },
            )
        }
        return try {
            val response = client.post(ProviderHttp.endpoint(account.baseUrl, "/realtime/client_secrets")) {
                contentType(ContentType.Application.Json)
                if (apiKey != null) header(HttpHeaders.Authorization, "Bearer $apiKey")
                setBody(body.toString())
            }
            val text = response.bodyAsText()
            if (response.status.value !in 200..299) {
                return Outcome.Failure(ProviderHttp.mapHttpError(response.status.value, text, response.headers))
            }
            val root = json.parseToJsonElement(text).jsonObject
            val secretObj = (root["client_secret"] as? JsonObject) ?: root
            val value = secretObj["value"]?.jsonPrimitive?.contentOrNull
                ?: return Outcome.Failure(KiraError.Unknown("missing realtime client secret value"))
            val expiresAt = secretObj["expires_at"]?.jsonPrimitive?.longOrNull ?: 0L
            Outcome.Success(RealtimeClientSecret(value = value, expiresAtEpochSeconds = expiresAt))
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Outcome.Failure(t.toKiraError())
        }
    }
}
