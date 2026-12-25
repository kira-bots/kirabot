package dev.kira.providers.anthropic

import dev.kira.core.model.KiraError
import dev.kira.core.model.MessageRole
import dev.kira.core.model.Outcome
import dev.kira.core.net.EgressBroker
import dev.kira.core.net.toKiraError
import dev.kira.domain.providers.CacheBreakpoint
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
import dev.kira.domain.providers.TokenUsage
import dev.kira.domain.providers.ToolChoice
import dev.kira.domain.providers.parseSseEvents
import io.ktor.client.request.get
import io.ktor.client.request.header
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
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlin.coroutines.cancellation.CancellationException

/**
 * Anthropic Messages API adapter (T-R1-PROV-03, architecture §7.1, ADR-019).
 *
 * - API keys only (`x-api-key`, never consumer OAuth).
 * - Maps [CacheBreakpoint] markers to `cache_control: {"type": "ephemeral"}` (up to 4 breakpoints).
 * - Supports native PDF `document` blocks, base64 images, `web_search` server tool, optional extended
 *   thinking (`options.thinking_budget_tokens`), cache read/write token usage and `529 overloaded_error`.
 */
class AnthropicMessagesAdapter(
    private val broker: EgressBroker,
    private val credentials: CredentialResolver,
) : InferencePort {
    override val dialect: Dialect = Dialect.ANTHROPIC_MESSAGES
    override val decisionProfile: DecisionProfile = DecisionProfiles.ANTHROPIC_MESSAGES

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun listModels(account: ProviderAccount): Outcome<List<RemoteModel>> {
        val apiKey = when (val k = credentials.resolveApiKey(account)) {
            is Outcome.Failure -> return k
            is Outcome.Success -> k.value ?: return Outcome.Failure(KiraError.Auth("Anthropic requires an API key"))
        }
        val client = when (val c = ProviderHttp.clientFor(broker, account)) {
            is Outcome.Failure -> return c
            is Outcome.Success -> c.value
        }
        return try {
            val response = client.get(ProviderHttp.endpoint(account.baseUrl, "/models")) {
                header("x-api-key", apiKey)
                header("anthropic-version", ANTHROPIC_VERSION)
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
                    displayName = obj["display_name"]?.jsonPrimitive?.contentOrNull ?: id,
                    ownedBy = "anthropic",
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
            is Outcome.Success -> k.value ?: run {
                send(InferenceEvent.Failed(KiraError.Auth("Anthropic requires an API key")))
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
        val payload = buildMessagesRequestBody(request).toString()
        val structuredOutputToolName = request.responseSchema?.takeIf { request.tools.isEmpty() }?.name
        val toolCallIdsByIndex = mutableMapOf<Int, String>()
        val structuredOutputBuffers = mutableMapOf<Int, StringBuilder>()
        val thinkingTextByIndex = mutableMapOf<Int, StringBuilder>()
        val thinkingSigByIndex = mutableMapOf<Int, StringBuilder>()
        var inputTokens = 0L
        var cachedInputTokens = 0L
        var cacheWriteTokens = 0L
        var outputTokens = 0L
        var stopReason = StopReason.END_TURN
        var terminated = false

        try {
            client.preparePost(ProviderHttp.endpoint(request.account.baseUrl, "/messages")) {
                contentType(ContentType.Application.Json)
                header(HttpHeaders.Accept, "text/event-stream")
                header("x-api-key", apiKey)
                header("anthropic-version", ANTHROPIC_VERSION)
                request.account.extraHeaders.forEach { (k, v) -> header(k, v) }
                setBody(payload)
            }.execute { response ->
                if (response.status.value !in 200..299) {
                    val errBody = response.bodyAsText()
                    terminated = true
                    send(InferenceEvent.Failed(ProviderHttp.mapHttpError(response.status.value, errBody, response.headers)))
                    return@execute
                }
                response.bodyAsChannel().parseSseEvents().collect { sse ->
                    val data = sse.data.trim()
                    if (data.isEmpty()) return@collect
                    val obj = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: return@collect
                    val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: sse.event ?: return@collect
                    when (type) {
                        "message_start" -> {
                            val usage = ((obj["message"] as? JsonObject)?.get("usage") as? JsonObject)
                            if (usage != null) {
                                inputTokens = usage["input_tokens"]?.jsonPrimitive?.longOrNull ?: 0L
                                cachedInputTokens = usage["cache_read_input_tokens"]?.jsonPrimitive?.longOrNull ?: 0L
                                cacheWriteTokens = usage["cache_creation_input_tokens"]?.jsonPrimitive?.longOrNull ?: 0L
                            }
                        }
                        "content_block_start" -> {
                            val index = obj["index"]?.jsonPrimitive?.intOrNull ?: return@collect
                            val block = obj["content_block"] as? JsonObject ?: return@collect
                            when (block["type"]?.jsonPrimitive?.contentOrNull) {
                                "tool_use" -> {
                                    val id = block["id"]?.jsonPrimitive?.contentOrNull ?: return@collect
                                    val name = block["name"]?.jsonPrimitive?.contentOrNull ?: return@collect
                                    if (structuredOutputToolName != null && name == structuredOutputToolName) {
                                        structuredOutputBuffers[index] = StringBuilder()
                                    } else {
                                        toolCallIdsByIndex[index] = id
                                        send(InferenceEvent.ToolCallStart(callId = id, name = name))
                                    }
                                }
                                "thinking" -> {
                                    val initial = block["thinking"]?.jsonPrimitive?.contentOrNull.orEmpty()
                                    val initialSig = block["signature"]?.jsonPrimitive?.contentOrNull.orEmpty()
                                    thinkingTextByIndex[index] = StringBuilder(initial)
                                    thinkingSigByIndex[index] = StringBuilder(initialSig)
                                    if (initial.isNotEmpty()) send(InferenceEvent.ReasoningSummaryDelta(initial))
                                }
                                "text" -> {
                                    val initial = block["text"]?.jsonPrimitive?.contentOrNull
                                    if (!initial.isNullOrEmpty()) send(InferenceEvent.TextDelta(initial))
                                }
                            }
                        }
                        "content_block_delta" -> {
                            val index = obj["index"]?.jsonPrimitive?.intOrNull
                            val delta = obj["delta"] as? JsonObject ?: return@collect
                            when (delta["type"]?.jsonPrimitive?.contentOrNull) {
                                "text_delta" -> {
                                    val text = delta["text"]?.jsonPrimitive?.contentOrNull
                                    if (!text.isNullOrEmpty()) send(InferenceEvent.TextDelta(text))
                                }
                                "thinking_delta" -> {
                                    val thinking = delta["thinking"]?.jsonPrimitive?.contentOrNull
                                    if (!thinking.isNullOrEmpty()) {
                                        if (index != null) {
                                            thinkingTextByIndex.getOrPut(index) { StringBuilder() }.append(thinking)
                                        }
                                        send(InferenceEvent.ReasoningSummaryDelta(thinking))
                                    }
                                }
                                "signature_delta" -> {
                                    val sig = delta["signature"]?.jsonPrimitive?.contentOrNull
                                    if (!sig.isNullOrEmpty() && index != null) {
                                        thinkingSigByIndex.getOrPut(index) { StringBuilder() }.append(sig)
                                    }
                                }
                                "input_json_delta" -> {
                                    val partial = delta["partial_json"]?.jsonPrimitive?.contentOrNull.orEmpty()
                                    if (partial.isNotEmpty() && index != null) {
                                        val structuredBuf = structuredOutputBuffers[index]
                                        if (structuredBuf != null) {
                                            structuredBuf.append(partial)
                                        } else {
                                            val callId = toolCallIdsByIndex[index] ?: return@collect
                                            send(InferenceEvent.ToolCallArgsDelta(callId, partial))
                                        }
                                    }
                                }
                                "citations_delta" -> {
                                    val citation = delta["citation"] as? JsonObject ?: return@collect
                                    val url = citation["url"]?.jsonPrimitive?.contentOrNull ?: return@collect
                                    send(
                                        InferenceEvent.Citation(
                                            title = citation["title"]?.jsonPrimitive?.contentOrNull,
                                            url = url,
                                            snippet = citation["cited_text"]?.jsonPrimitive?.contentOrNull,
                                        ),
                                    )
                                }
                            }
                        }
                        "content_block_stop" -> {
                            val index = obj["index"]?.jsonPrimitive?.intOrNull ?: return@collect
                            structuredOutputBuffers.remove(index)?.let { buf ->
                                if (buf.isNotEmpty()) send(InferenceEvent.TextDelta(buf.toString()))
                            }
                            toolCallIdsByIndex.remove(index)?.let { callId ->
                                send(InferenceEvent.ToolCallEnd(callId))
                            }
                            val thinkingText = thinkingTextByIndex.remove(index)?.toString()
                            val thinkingSig = thinkingSigByIndex.remove(index)?.toString().orEmpty()
                            if (thinkingText != null && thinkingSig.isNotEmpty()) {
                                send(InferenceEvent.ThinkingBlock(thinkingText, thinkingSig))
                            }
                        }
                        "message_delta" -> {
                            val delta = obj["delta"] as? JsonObject
                            delta?.get("stop_reason")?.jsonPrimitive?.contentOrNull?.let { reason ->
                                stopReason = when (reason) {
                                    "end_turn" -> StopReason.END_TURN
                                    "tool_use" -> if (structuredOutputToolName != null) StopReason.END_TURN else StopReason.TOOL_USE
                                    "max_tokens" -> StopReason.MAX_TOKENS
                                    "stop_sequence" -> StopReason.STOP_SEQUENCE
                                    "refusal" -> StopReason.CONTENT_FILTER
                                    else -> StopReason.OTHER
                                }
                            }
                            val usage = obj["usage"] as? JsonObject
                            usage?.get("output_tokens")?.jsonPrimitive?.longOrNull?.let { outputTokens = it }
                        }
                        "message_stop" -> {
                            // Normalized TokenUsage contract (Issue #21):
                            // inputTokens = uncached + cachedInput (excluding cacheWriteTokens which is billed separately).
                            send(
                                InferenceEvent.Usage(
                                    TokenUsage(
                                        inputTokens = inputTokens + cachedInputTokens,
                                        cachedInputTokens = cachedInputTokens,
                                        cacheWriteTokens = cacheWriteTokens,
                                        outputTokens = outputTokens,
                                    ),
                                ),
                            )
                            terminated = true
                            send(InferenceEvent.Completed(stopReason))
                        }
                        "error" -> {
                            val err = obj["error"] as? JsonObject
                            val errType = err?.get("type")?.jsonPrimitive?.contentOrNull.orEmpty()
                            val mapped = when (errType) {
                                "authentication_error", "permission_error" -> KiraError.Auth(errType)
                                "rate_limit_error" -> KiraError.RateLimit(detail = errType)
                                "overloaded_error" -> KiraError.ProviderUnavailable(errType)
                                "invalid_request_error" -> KiraError.InvalidRequest(errType)
                                else -> KiraError.ProviderUnavailable(errType.ifEmpty { "anthropic_error" })
                            }
                            terminated = true
                            send(InferenceEvent.Failed(mapped))
                        }
                    }
                }
            }
            if (!terminated) {
                send(InferenceEvent.Failed(KiraError.Network("stream ended before completion")))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            send(InferenceEvent.Failed(t.toKiraError()))
        }
    }

    override suspend fun embed(request: EmbedRequest): Outcome<EmbedResult> =
        Outcome.Failure(KiraError.Policy("Anthropic Messages API does not provide embeddings"))

    internal fun buildMessagesRequestBody(request: InferenceRequest): JsonObject = buildJsonObject {
        var remainingBreakpoints = MAX_CACHE_BREAKPOINTS
        put("model", request.route.modelId)
        put("stream", true)
        val structuredSchema = request.responseSchema?.takeIf { request.tools.isEmpty() }
        val forcedToolChoice = structuredSchema != null ||
            request.toolChoice is ToolChoice.Required ||
            request.toolChoice is ToolChoice.Specific
        val requestedThinkingBudget = request.options["thinking_budget_tokens"]?.jsonPrimitive?.intOrNull
        val requestedMaxTokens = request.maxOutputTokens ?: DEFAULT_MAX_TOKENS
        val modelCap = request.route.capabilityOverrides.maxOutputTokens?.takeIf { it > 0 } ?: 64_000
        // Anthropic rejects extended thinking when tool_choice forces tool use (any/tool/structured schema)
        // and strictly requires max_tokens > thinking.budget_tokens.
        val effectiveThinkingBudget = if (!forcedToolChoice && requestedThinkingBudget != null && requestedThinkingBudget >= 1024) {
            val desiredMax = maxOf(requestedMaxTokens, requestedThinkingBudget + MIN_THINKING_OUTPUT_HEADROOM)
                .coerceAtMost(modelCap)
            val maxAllowedBudget = desiredMax - MIN_THINKING_OUTPUT_HEADROOM
            if (maxAllowedBudget >= 1024) minOf(requestedThinkingBudget, maxAllowedBudget) else null
        } else {
            null
        }
        val effectiveMaxTokens = if (effectiveThinkingBudget != null) {
            maxOf(requestedMaxTokens, effectiveThinkingBudget + MIN_THINKING_OUTPUT_HEADROOM)
                .coerceAtMost(modelCap)
        } else {
            requestedMaxTokens
        }
        put("max_tokens", effectiveMaxTokens)
        if (effectiveThinkingBudget != null) {
            put("thinking", buildJsonObject { put("type", "enabled"); put("budget_tokens", effectiveThinkingBudget) })
        } else {
            // Anthropic rejects explicit temperature != 1.0 when extended thinking is enabled.
            request.temperature?.let { put("temperature", it) }
        }

        // Keep the cached `system` block byte-stable across turns so Anthropic prompt caching hits on
        // TOOLS -> SYSTEM -> HISTORY_PREFIX. Volatile per-turn suffixes move onto the latest user message
        // (after the HISTORY_PREFIX cache breakpoint), or into an uncached trailing system block if no user
        // message is present.
        val lastUserIdx = request.messages.indexOfLast { it.role == MessageRole.USER }
        val (stableSystem, volatileSuffix) = splitVolatileSystemSuffix(request.systemPrompt)
        val systemVolatileTail = if (lastUserIdx < 0) volatileSuffix else null
        val userVolatilePrefix = if (lastUserIdx >= 0) volatileSuffix else null

        if (!stableSystem.isNullOrBlank() || !systemVolatileTail.isNullOrBlank()) {
            val cacheSys = !stableSystem.isNullOrBlank() && CacheBreakpoint.SYSTEM in request.cachePlan && remainingBreakpoints > 0
            if (cacheSys) remainingBreakpoints--
            put(
                "system",
                buildJsonArray {
                    stableSystem?.takeIf { it.isNotBlank() }?.let { sys ->
                        add(
                            buildJsonObject {
                                put("type", "text")
                                put("text", sys)
                                if (cacheSys) put("cache_control", EPHEMERAL_CACHE)
                            },
                        )
                    }
                    systemVolatileTail?.takeIf { it.isNotBlank() }?.let { tail ->
                        add(
                            buildJsonObject {
                                put("type", "text")
                                put("text", tail)
                            },
                        )
                    }
                },
            )
        }

        val emittedTools = if (request.enableWebSearch) {
            request.tools.filterNot { it.name == "web_search" }
        } else {
            request.tools
        }
        val toolsArray = buildJsonArray {
            val cacheTools = CacheBreakpoint.TOOLS in request.cachePlan && remainingBreakpoints > 0 && emittedTools.isNotEmpty()
            if (cacheTools) remainingBreakpoints--
            emittedTools.forEachIndexed { idx, tool ->
                add(
                    buildJsonObject {
                        put("name", tool.name)
                        put("description", tool.description)
                        put("input_schema", tool.inputSchema)
                        if (cacheTools && idx == emittedTools.lastIndex) put("cache_control", EPHEMERAL_CACHE)
                    },
                )
            }
            if (structuredSchema != null) {
                add(
                    buildJsonObject {
                        put("name", structuredSchema.name)
                        put("description", "Return structured JSON matching the required schema.")
                        put("input_schema", structuredSchema.schema)
                    },
                )
            }
            if (request.enableWebSearch) {
                add(buildJsonObject { put("type", "web_search_20250305"); put("name", "web_search") })
            }
        }
        if (toolsArray.isNotEmpty()) {
            put("tools", toolsArray)
            if (structuredSchema != null) {
                put("tool_choice", buildJsonObject { put("type", "tool"); put("name", structuredSchema.name) })
            } else {
                when (val choice = request.toolChoice) {
                    ToolChoice.Auto -> put("tool_choice", buildJsonObject { put("type", "auto") })
                    ToolChoice.None -> put("tool_choice", buildJsonObject { put("type", "none") })
                    ToolChoice.Required -> put("tool_choice", buildJsonObject { put("type", "any") })
                    is ToolChoice.Specific -> put(
                        "tool_choice",
                        buildJsonObject { put("type", "tool"); put("name", choice.name) },
                    )
                }
            }
        }

        // Apply up to remainingBreakpoints cache_control markers on history messages marked cacheBreakpoint
        val breakpointIndices = if (CacheBreakpoint.HISTORY_PREFIX in request.cachePlan && remainingBreakpoints > 0) {
            request.messages.mapIndexedNotNull { idx, m -> if (m.cacheBreakpoint) idx else null }
                .takeLast(remainingBreakpoints)
                .toSet()
        } else {
            emptySet()
        }

        put(
            "messages",
            buildJsonArray {
                // Anthropic requires strictly alternating user/assistant turns; merge adjacent same-role blocks cleanly.
                val merged = mutableListOf<Pair<String, MutableList<JsonObject>>>()
                request.messages.forEachIndexed { idx, msg ->
                    val role = when (msg.role) {
                        MessageRole.ASSISTANT -> "assistant"
                        MessageRole.USER, MessageRole.TOOL, MessageRole.SYSTEM -> "user"
                    }
                    val effectiveParts = if (idx == lastUserIdx && !userVolatilePrefix.isNullOrBlank()) {
                        listOf(InferencePart.Text(userVolatilePrefix)) + msg.parts
                    } else {
                        msg.parts
                    }
                    val blocks = buildContentBlocks(effectiveParts, applyCacheControl = idx in breakpointIndices)
                    if (blocks.isNotEmpty()) {
                        val last = merged.lastOrNull()
                        if (last != null && last.first == role) {
                            last.second.addAll(blocks)
                        } else {
                            merged += role to blocks.toMutableList()
                        }
                    }
                }
                merged.forEach { (role, blocks) ->
                    add(buildJsonObject { put("role", role); put("content", JsonArray(blocks)) })
                }
            },
        )
    }

    private fun buildContentBlocks(parts: List<InferencePart>, applyCacheControl: Boolean): List<JsonObject> {
        val raw = mutableListOf<JsonObject>()
        parts.forEach { part ->
            when (part) {
                is InferencePart.Text -> raw += buildJsonObject { put("type", "text"); put("text", part.text) }
                is InferencePart.ToolCall -> {
                    val inputObj = runCatching { json.parseToJsonElement(part.argsJson).jsonObject }
                        .getOrDefault(JsonObject(emptyMap()))
                    raw += buildJsonObject {
                        put("type", "tool_use")
                        put("id", part.callId)
                        put("name", part.name)
                        put("input", inputObj)
                    }
                }
                is InferencePart.ToolResult -> raw += buildJsonObject {
                    put("type", "tool_result")
                    put("tool_use_id", part.callId)
                    put("content", part.content)
                    if (part.isError) put("is_error", true)
                }
                is InferencePart.Attachment -> when {
                    part.base64Data != null && part.mime.startsWith("image/") -> raw += buildJsonObject {
                        put("type", "image")
                        put(
                            "source",
                            buildJsonObject {
                                put("type", "base64")
                                put("media_type", part.mime)
                                put("data", part.base64Data)
                            },
                        )
                    }
                    part.base64Data != null && part.mime == "application/pdf" -> raw += buildJsonObject {
                        put("type", "document")
                        put(
                            "source",
                            buildJsonObject {
                                put("type", "base64")
                                put("media_type", "application/pdf")
                                put("data", part.base64Data)
                            },
                        )
                    }
                    part.extractedText != null -> raw += buildJsonObject { put("type", "text"); put("text", part.extractedText) }
                }
                is InferencePart.ThinkingBlock -> raw += buildJsonObject {
                    put("type", "thinking")
                    put("thinking", part.thinking)
                    put("signature", part.signature)
                }
                is InferencePart.ReasoningSummary, is InferencePart.OpaqueReasoning -> Unit
            }
        }
        if (applyCacheControl && raw.isNotEmpty()) {
            val last = raw.removeAt(raw.lastIndex)
            val withCache = JsonObject(last + ("cache_control" to EPHEMERAL_CACHE))
            raw.add(withCache)
        }
        return raw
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
        const val ANTHROPIC_VERSION: String = "2023-06-01"
        private const val DEFAULT_MAX_TOKENS: Int = 4_096
        private const val MIN_THINKING_OUTPUT_HEADROOM: Int = 1_024
        private const val MAX_CACHE_BREAKPOINTS: Int = 4
        private val EPHEMERAL_CACHE: JsonElement = buildJsonObject { put("type", "ephemeral") }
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
}
