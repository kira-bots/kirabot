package dev.kira.domain.providers

import dev.kira.core.model.AttachmentId
import dev.kira.core.model.KiraError
import dev.kira.core.model.MessageRole
import dev.kira.core.model.ProviderAccountId
import dev.kira.core.model.RouteId
import dev.kira.core.model.WireValue
import dev.kira.security.secrets.SecretRef
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** The four wire dialects supported in R1 (ADR-019, architecture §7.1). */
enum class Dialect(override val wire: String) : WireValue {
    OPENAI_RESPONSES("openai_responses"),
    OPENAI_CHAT_COMPAT("openai_chat_compat"),
    ANTHROPIC_MESSAGES("anthropic_messages"),
    GEMINI("gemini"),
}

/** How a provider account authenticates (architecture §7.2). */
enum class AuthKind(override val wire: String) : WireValue {
    API_KEY("api_key"),
    OPENROUTER_PKCE("openrouter_pkce"),
    SIWC("siwc"),
    LOCAL_NONE("local_none"),
    LOCAL_KEY("local_key"),
}

/** Model roles used by the orchestrator and voice pipelines (architecture §6.1, §7.4). */
enum class ModelRole(override val wire: String) : WireValue {
    MAIN("main"),
    FAST("fast"),
    VOICE_LIVE("voice_live"),
    TRANSCRIPTION("transcription"),
    EMBEDDINGS("embeddings"),
}

/** A configured provider account. Secret material never appears here; only [secretRef]. */
data class ProviderAccount(
    val id: ProviderAccountId,
    val label: String,
    val dialect: Dialect,
    val authKind: AuthKind,
    val baseUrl: String,
    val allowCleartext: Boolean,
    val secretRef: SecretRef?,
    val extraHeaders: Map<String, String>,
    val enabled: Boolean,
    val validatedAt: Long?,
    val createdAt: Long,
    val updatedAt: Long,
)

/** A configured model route bound to one [ProviderAccount]. */
data class ProviderRoute(
    val id: RouteId,
    val accountId: ProviderAccountId,
    val modelId: String,
    val displayName: String,
    val role: ModelRole?,
    val priority: Int,
    val enabled: Boolean,
    val capabilityOverrides: CapabilityOverrides = CapabilityOverrides(),
    val options: JsonObject = JsonObject(emptyMap()),
    val createdAt: Long,
    val updatedAt: Long,
)

/** Optional user or probe overrides layered over the signed catalog's capabilities. */
@Serializable
data class CapabilityOverrides(
    val vision: Boolean? = null,
    val pdf: Boolean? = null,
    val tools: Boolean? = null,
    val audioIn: Boolean? = null,
    val audioOut: Boolean? = null,
    val jsonSchema: Boolean? = null,
    val webSearch: Boolean? = null,
    val promptCaching: Boolean? = null,
    val embeddings: Boolean? = null,
    val reasoning: Boolean? = null,
    val contextWindow: Int? = null,
    val maxOutputTokens: Int? = null,
)

/** Effective capabilities of a model or route (architecture §7.4). */
@Serializable
data class CapabilitySet(
    val vision: Boolean = false,
    val pdf: Boolean = false,
    val tools: Boolean = false,
    val audioIn: Boolean = false,
    val audioOut: Boolean = false,
    val imageOut: Boolean = false,
    val jsonSchema: Boolean = false,
    val webSearch: Boolean = false,
    val promptCaching: Boolean = false,
    val embeddings: Boolean = false,
    val decision: Boolean = false,
    val reasoning: Boolean = false,
    val contextWindow: Int = 32_768,
    val maxOutputTokens: Int = 4_096,
    /** Explicit reasoning effort levels advertised by the provider or catalog (e.g. ["low", "high", "max"]). */
    val reasoningEfforts: List<String> = emptyList(),
) {
    fun withOverrides(o: CapabilityOverrides): CapabilitySet = CapabilitySet(
        vision = o.vision ?: vision,
        pdf = o.pdf ?: pdf,
        tools = o.tools ?: tools,
        audioIn = o.audioIn ?: audioIn,
        audioOut = o.audioOut ?: audioOut,
        imageOut = imageOut,
        jsonSchema = o.jsonSchema ?: jsonSchema,
        webSearch = o.webSearch ?: webSearch,
        promptCaching = o.promptCaching ?: promptCaching,
        embeddings = o.embeddings ?: embeddings,
        decision = decision,
        reasoning = o.reasoning ?: reasoning,
        contextWindow = o.contextWindow ?: contextWindow,
        maxOutputTokens = o.maxOutputTokens ?: maxOutputTokens,
        reasoningEfforts = reasoningEfforts,
    )

    fun satisfies(req: CapabilityRequirements): Boolean =
        (!req.vision || vision) &&
            (!req.pdf || pdf) &&
            (!req.tools || tools) &&
            (!req.audioIn || audioIn) &&
            (!req.audioOut || audioOut) &&
            (!req.jsonSchema || jsonSchema) &&
            (!req.webSearch || webSearch) &&
            (!req.embeddings || embeddings) &&
            (req.minContextTokens <= 0 || contextWindow >= req.minContextTokens)
}

/** Requirements a turn or pipeline asks [RouteSelector] to satisfy (architecture §7.4). */
data class CapabilityRequirements(
    val vision: Boolean = false,
    val pdf: Boolean = false,
    val tools: Boolean = false,
    val audioIn: Boolean = false,
    val audioOut: Boolean = false,
    val jsonSchema: Boolean = false,
    val webSearch: Boolean = false,
    val embeddings: Boolean = false,
    val minContextTokens: Int = 0,
)

/** High-level model category advertised by a provider's model-list endpoint. */
enum class RemoteModelKind { CHAT, DECISION, EMBEDDING, OTHER }

/** One model returned by a provider's model-list endpoint. */
data class RemoteModel(
    val id: String,
    val displayName: String? = null,
    val ownedBy: String? = null,
    val contextWindow: Int? = null,
    val capabilities: CapabilitySet? = null,
    val kind: RemoteModelKind = RemoteModelKind.CHAT,
    val recommendedApi: String? = null,
    val decisionBaseUrl: String? = null,
    val inputPriceMicrosPerMillion: Long? = null,
)

/** A typed question sent to a dedicated Decisions API (`gemini-decision-2`, `jev-1.16`, System One, etc.). */
sealed interface DecisionQuestion {
    val instructions: String

    /** Yes/No calibrated probability (`type = "noul"`). */
    data class Noul(
        override val instructions: String,
        val trueDescription: String? = null,
        val falseDescription: String? = null,
    ) : DecisionQuestion

    /** Single-select classification (`type = "choice"`). Keys are option IDs; values are descriptions. */
    data class Choice(
        override val instructions: String,
        val criteria: Map<String, String>,
    ) : DecisionQuestion

    /** Ordinal rubric scoring (`type = "score"`). */
    data class Score(
        override val instructions: String,
        val criteria: List<String>,
    ) : DecisionQuestion
}

/** Single-pass structured decision request (zero generated prose tokens, zero tools). */
data class DecisionRequest(
    val account: ProviderAccount,
    val modelId: String,
    val stateText: String,
    val questions: Map<String, DecisionQuestion>,
    /** Optional explicit API base URL discovered from `/models` (e.g. `https://opencode.ai/inference/go/systemone/v1`). */
    val apiBaseUrl: String? = null,
)

/** Typed calibrated answer returned by a Decisions API model. */
sealed interface DecisionAnswer {
    data class Noul(val probability: Double) : DecisionAnswer
    data class Choice(
        val choice: String,
        val probabilities: Map<String, Double> = emptyMap(),
        val confidence: Double? = null,
    ) : DecisionAnswer
    data class Score(
        val score: Double,
        val probabilities: Map<String, Double> = emptyMap(),
        val confidence: Double? = null,
    ) : DecisionAnswer
    data class Refusal(val message: String? = null) : DecisionAnswer
}

/** Result of a single-pass Decisions API call. */
data class DecisionResult(
    val modelId: String,
    val answers: Map<String, DecisionAnswer>,
    val usage: TokenUsage? = null,
    val costMicrosOverride: Long? = null,
    val latencyMs: Long = 0L,
)

/** Prompt-caching markers mapped by adapters (Anthropic `cache_control`, OpenAI `prompt_cache_key`, Gemini). */
enum class CacheBreakpoint { SYSTEM, TOOLS, HISTORY_PREFIX }

/** Provider-neutral message part inside an [InferenceRequest]. */
sealed interface InferencePart {
    data class Text(val text: String) : InferencePart

    data class ReasoningSummary(val text: String) : InferencePart

    /** Opaque Anthropic thinking block + signature preserved across multi-step tool loops (Issue #9). */
    data class ThinkingBlock(val thinking: String, val signature: String) : InferencePart

    /** Opaque provider reasoning item (e.g. OpenAI encrypted_content) preserved across tool steps (Issue #20). */
    data class OpaqueReasoning(val rawJson: String) : InferencePart

    data class ToolCall(
        val callId: String,
        val name: String,
        val argsJson: String,
        val thoughtSignature: String? = null,
    ) : InferencePart

    data class ToolResult(val callId: String, val name: String, val content: String, val isError: Boolean = false) : InferencePart

    /** Attachment payload mapped by dialect (native base64 image/PDF or extracted text fallback). */
    data class Attachment(
        val attachmentId: AttachmentId,
        val mime: String,
        val filename: String? = null,
        val base64Data: String? = null,
        val extractedText: String? = null,
    ) : InferencePart
}

data class InferenceMessage(
    val role: MessageRole,
    val parts: List<InferencePart>,
    val cacheBreakpoint: Boolean = false,
)

data class ToolDefinition(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
    val strict: Boolean = true,
)

sealed interface ToolChoice {
    data object Auto : ToolChoice
    data object None : ToolChoice
    data object Required : ToolChoice
    data class Specific(val name: String) : ToolChoice
}

data class ResponseSchema(
    val name: String,
    val schema: JsonObject,
    val strict: Boolean = true,
)

/** Provider-neutral inference request passed to an [InferencePort] (architecture §7.1). */
data class InferenceRequest(
    val route: ProviderRoute,
    val account: ProviderAccount,
    val systemPrompt: String? = null,
    val messages: List<InferenceMessage>,
    val tools: List<ToolDefinition> = emptyList(),
    val toolChoice: ToolChoice = ToolChoice.Auto,
    val maxOutputTokens: Int? = null,
    val temperature: Double? = null,
    val cachePlan: Set<CacheBreakpoint> = emptySet(),
    val promptCacheKey: String? = null,
    val responseSchema: ResponseSchema? = null,
    val enableWebSearch: Boolean = false,
    val options: JsonObject = JsonObject(emptyMap()),
)

enum class StopReason {
    END_TURN,
    TOOL_USE,
    MAX_TOKENS,
    CONTENT_FILTER,
    STOP_SEQUENCE,
    CANCELLED,
    OTHER,
}

data class TokenUsage(
    val inputTokens: Long = 0,
    val cachedInputTokens: Long = 0,
    val cacheWriteTokens: Long = 0,
    val outputTokens: Long = 0,
    val reasoningTokens: Long = 0,
    val audioInputSeconds: Double = 0.0,
    val audioOutputSeconds: Double = 0.0,
    val generatedImageCount: Int = 0,
)

/** Provider-neutral stream events emitted by [InferencePort.stream] (architecture §7.1). */
sealed interface InferenceEvent {
    data class TextDelta(val text: String) : InferenceEvent

    /** Inline generated image bytes (base64) returned by image-generation models (e.g. Nano Banana 3 / Imagen). */
    data class GeneratedImage(
        val mimeType: String,
        val base64Data: String,
        val altText: String? = null,
    ) : InferenceEvent

    data class ReasoningSummaryDelta(val text: String) : InferenceEvent

    /** Completed signed thinking block from Anthropic extended thinking (Issue #9). */
    data class ThinkingBlock(val thinking: String, val signature: String) : InferenceEvent

    /** Completed opaque reasoning item from OpenAI Responses (`reasoning.encrypted_content`, Issue #20). */
    data class OpaqueReasoning(val rawJson: String) : InferenceEvent

    data class ToolCallStart(
        val callId: String,
        val name: String,
        val thoughtSignature: String? = null,
    ) : InferenceEvent

    data class ToolCallArgsDelta(val callId: String, val argsDelta: String) : InferenceEvent

    /**
     * The call's arguments are complete. [thoughtSignature] carries a signature the provider sent after the call
     * started (Gemini's OpenAI-compatible stream), to be sent back with the call like [ToolCallStart.thoughtSignature].
     */
    data class ToolCallEnd(val callId: String, val thoughtSignature: String? = null) : InferenceEvent

    data class Citation(val title: String?, val url: String, val snippet: String? = null) : InferenceEvent

    data class Usage(val usage: TokenUsage) : InferenceEvent

    data class Completed(val stopReason: StopReason) : InferenceEvent

    data class Failed(val error: KiraError) : InferenceEvent
}

data class EmbedRequest(
    val route: ProviderRoute,
    val account: ProviderAccount,
    val texts: List<String>,
    val dimensions: Int? = null,
)

data class EmbedResult(
    val vectors: List<FloatArray>,
    val modelId: String,
    val usage: TokenUsage = TokenUsage(),
)
