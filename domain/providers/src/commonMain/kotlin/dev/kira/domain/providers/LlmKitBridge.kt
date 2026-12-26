package dev.kira.domain.providers

import dev.kira.core.logging.KiraLog
import dev.kira.core.model.KiraError
import dev.kira.core.model.MessageRole
import dev.kira.core.model.Outcome
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.Origin
import dev.kira.core.net.toKiraError
import dev.kira.security.secrets.SecretRef
import dev.kira.security.secrets.SecretStore
import dev.kira.llm.anthropic.AnthropicMessagesAdapter as KitAnthropicMessagesAdapter
import dev.kira.llm.core.CredentialResolver as KitCredentialResolver
import dev.kira.llm.core.InferencePort as KitInferencePort
import dev.kira.llm.core.LlmError
import dev.kira.llm.core.LlmHttpProvider
import dev.kira.llm.core.LlmLogger
import dev.kira.llm.core.LlmMessageRole
import dev.kira.llm.core.LlmResult
import dev.kira.llm.core.LlmSecretVault
import dev.kira.llm.gemini.GeminiAdapter as KitGeminiAdapter
import dev.kira.llm.gemini.GeminiAudioTranscription as KitGeminiAudioTranscription
import dev.kira.llm.openai.OpenAiRealtimeSecrets as KitOpenAiRealtimeSecrets
import dev.kira.llm.openai.OpenAiResponsesAdapter as KitOpenAiResponsesAdapter
import dev.kira.llm.openai.OpenAiTranscription as KitOpenAiTranscription
import dev.kira.llm.openaicompat.OpenAiCompatAdapter as KitOpenAiCompatAdapter
import io.ktor.client.HttpClient
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

typealias RealtimeClientSecret = dev.kira.llm.openai.RealtimeClientSecret

internal fun LlmError.toKiraError(): KiraError = when (this) {
    is LlmError.Network -> KiraError.Network(detail)
    is LlmError.Auth -> KiraError.Auth(detail)
    is LlmError.RateLimit -> KiraError.RateLimit(retryAfterMillis = retryAfterMillis, detail = detail)
    is LlmError.Quota -> KiraError.Quota(detail)
    is LlmError.InvalidRequest -> KiraError.InvalidRequest(detail)
    is LlmError.ProviderUnavailable -> KiraError.ProviderUnavailable(detail)
    is LlmError.Policy -> KiraError.Policy(detail)
    LlmError.Cancelled -> KiraError.Cancelled
    is LlmError.Unknown -> KiraError.Unknown(detail)
}

internal fun KiraError.toLlmError(): LlmError = when (this) {
    is KiraError.Network -> LlmError.Network(detail)
    is KiraError.Auth -> LlmError.Auth(detail)
    is KiraError.RateLimit -> LlmError.RateLimit(retryAfterMillis = retryAfterMillis, detail = detail)
    is KiraError.Quota -> LlmError.Quota(detail)
    is KiraError.InvalidRequest -> LlmError.InvalidRequest(detail)
    is KiraError.ProviderUnavailable -> LlmError.ProviderUnavailable(detail)
    is KiraError.Policy -> LlmError.Policy(detail)
    KiraError.Cancelled -> LlmError.Cancelled
    else -> LlmError.Unknown(detail ?: messageKey)
}

internal fun <T> LlmResult<T>.toOutcome(): Outcome<T> = when (this) {
    is LlmResult.Success -> Outcome.Success(value)
    is LlmResult.Failure -> Outcome.Failure(error.toKiraError())
}

private fun EgressBroker.toLlmHttpProvider(): LlmHttpProvider = object : LlmHttpProvider {
    override fun clientFor(baseUrl: String): LlmResult<HttpClient> {
        val origin = Origin.parse(baseUrl)
            ?: return LlmResult.Failure(LlmError.InvalidRequest("invalid provider base URL: $baseUrl"))
        return LlmResult.Success(client(EgressPurpose.PROVIDER, origin))
    }

    override fun mapThrowable(t: Throwable): LlmError = t.toKiraError().toLlmError()
}

private fun SecretStore.toLlmVault(): LlmSecretVault = LlmSecretVault { ref -> get(SecretRef(ref)) }

private object KiraLlmLogger : LlmLogger {
    override fun info(tag: String, message: String) = KiraLog.i(tag, message)
    override fun warn(tag: String, message: String) = KiraLog.w(tag, message)
    override fun error(tag: String, message: String, throwable: Throwable?) = KiraLog.e(tag, message, throwable)
    override fun debug(tag: String, message: String) = KiraLog.d(tag, message)
}

private fun Dialect.toKit(): dev.kira.llm.core.Dialect = when (this) {
    Dialect.OPENAI_RESPONSES -> dev.kira.llm.core.Dialect.OPENAI_RESPONSES
    Dialect.OPENAI_CHAT_COMPAT -> dev.kira.llm.core.Dialect.OPENAI_CHAT_COMPAT
    Dialect.ANTHROPIC_MESSAGES -> dev.kira.llm.core.Dialect.ANTHROPIC_MESSAGES
    Dialect.GEMINI -> dev.kira.llm.core.Dialect.GEMINI
}

private fun dev.kira.llm.core.Dialect.toKira(): Dialect = when (this) {
    dev.kira.llm.core.Dialect.OPENAI_RESPONSES -> Dialect.OPENAI_RESPONSES
    dev.kira.llm.core.Dialect.OPENAI_CHAT_COMPAT -> Dialect.OPENAI_CHAT_COMPAT
    dev.kira.llm.core.Dialect.ANTHROPIC_MESSAGES -> Dialect.ANTHROPIC_MESSAGES
    dev.kira.llm.core.Dialect.GEMINI -> Dialect.GEMINI
}

private fun AuthKind.toKit(): dev.kira.llm.core.AuthKind = when (this) {
    AuthKind.API_KEY -> dev.kira.llm.core.AuthKind.API_KEY
    AuthKind.OPENROUTER_PKCE -> dev.kira.llm.core.AuthKind.OPENROUTER_PKCE
    AuthKind.SIWC -> dev.kira.llm.core.AuthKind.SIWC
    AuthKind.LOCAL_NONE -> dev.kira.llm.core.AuthKind.LOCAL_NONE
    AuthKind.LOCAL_KEY -> dev.kira.llm.core.AuthKind.LOCAL_KEY
}

private fun ModelRole.toKit(): dev.kira.llm.core.ModelRole = when (this) {
    ModelRole.MAIN -> dev.kira.llm.core.ModelRole.MAIN
    ModelRole.FAST -> dev.kira.llm.core.ModelRole.FAST
    ModelRole.VOICE_LIVE -> dev.kira.llm.core.ModelRole.VOICE_LIVE
    ModelRole.TRANSCRIPTION -> dev.kira.llm.core.ModelRole.TRANSCRIPTION
    ModelRole.EMBEDDINGS -> dev.kira.llm.core.ModelRole.EMBEDDINGS
}

private fun ProviderAccount.toKit(): dev.kira.llm.core.ProviderAccount = dev.kira.llm.core.ProviderAccount(
    id = id.value,
    label = label,
    dialect = dialect.toKit(),
    authKind = authKind.toKit(),
    baseUrl = baseUrl,
    allowCleartext = allowCleartext,
    secretRef = secretRef?.value,
    extraHeaders = extraHeaders,
    enabled = enabled,
    validatedAt = validatedAt,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

private fun CapabilityOverrides.toKit(): dev.kira.llm.core.CapabilityOverrides = dev.kira.llm.core.CapabilityOverrides(
    vision = vision,
    pdf = pdf,
    tools = tools,
    audioIn = audioIn,
    audioOut = audioOut,
    jsonSchema = jsonSchema,
    webSearch = webSearch,
    promptCaching = promptCaching,
    embeddings = embeddings,
    reasoning = reasoning,
    contextWindow = contextWindow,
    maxOutputTokens = maxOutputTokens,
)

private fun dev.kira.llm.core.CapabilitySet.toKira(): CapabilitySet = CapabilitySet(
    vision = vision,
    pdf = pdf,
    tools = tools,
    audioIn = audioIn,
    audioOut = audioOut,
    imageOut = imageOut,
    jsonSchema = jsonSchema,
    webSearch = webSearch,
    promptCaching = promptCaching,
    embeddings = embeddings,
    decision = decision,
    reasoning = reasoning,
    contextWindow = contextWindow,
    maxOutputTokens = maxOutputTokens,
    reasoningEfforts = reasoningEfforts,
)

private fun ProviderRoute.toKit(): dev.kira.llm.core.ProviderRoute = dev.kira.llm.core.ProviderRoute(
    id = id.value,
    accountId = accountId.value,
    modelId = modelId,
    displayName = displayName,
    role = role?.toKit(),
    priority = priority,
    enabled = enabled,
    capabilityOverrides = capabilityOverrides.toKit(),
    options = options,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

private fun MessageRole.toKit(): LlmMessageRole = when (this) {
    MessageRole.SYSTEM -> LlmMessageRole.SYSTEM
    MessageRole.USER -> LlmMessageRole.USER
    MessageRole.ASSISTANT -> LlmMessageRole.ASSISTANT
    MessageRole.TOOL -> LlmMessageRole.TOOL
}

private fun InferencePart.toKit(): dev.kira.llm.core.InferencePart = when (this) {
    is InferencePart.Text -> dev.kira.llm.core.InferencePart.Text(text)
    is InferencePart.ReasoningSummary -> dev.kira.llm.core.InferencePart.ReasoningSummary(text)
    is InferencePart.ThinkingBlock -> dev.kira.llm.core.InferencePart.ThinkingBlock(thinking, signature)
    is InferencePart.OpaqueReasoning -> dev.kira.llm.core.InferencePart.OpaqueReasoning(rawJson)
    is InferencePart.ToolCall -> dev.kira.llm.core.InferencePart.ToolCall(callId, name, argsJson, thoughtSignature)
    is InferencePart.ToolResult -> dev.kira.llm.core.InferencePart.ToolResult(callId, name, content, isError)
    is InferencePart.Attachment -> dev.kira.llm.core.InferencePart.Attachment(attachmentId.value, mime, filename, base64Data, extractedText)
}

private fun InferenceRequest.toKit(): dev.kira.llm.core.InferenceRequest = dev.kira.llm.core.InferenceRequest(
    route = route.toKit(),
    account = account.toKit(),
    systemPrompt = systemPrompt,
    messages = messages.map { m ->
        dev.kira.llm.core.InferenceMessage(
            role = m.role.toKit(),
            parts = m.parts.map { it.toKit() },
            cacheBreakpoint = m.cacheBreakpoint,
        )
    },
    tools = tools.map { dev.kira.llm.core.ToolDefinition(it.name, it.description, it.inputSchema, it.strict) },
    toolChoice = when (val c = toolChoice) {
        ToolChoice.Auto -> dev.kira.llm.core.ToolChoice.Auto
        ToolChoice.None -> dev.kira.llm.core.ToolChoice.None
        ToolChoice.Required -> dev.kira.llm.core.ToolChoice.Required
        is ToolChoice.Specific -> dev.kira.llm.core.ToolChoice.Specific(c.name)
    },
    maxOutputTokens = maxOutputTokens,
    temperature = temperature,
    cachePlan = cachePlan.map {
        when (it) {
            CacheBreakpoint.SYSTEM -> dev.kira.llm.core.CacheBreakpoint.SYSTEM
            CacheBreakpoint.TOOLS -> dev.kira.llm.core.CacheBreakpoint.TOOLS
            CacheBreakpoint.HISTORY_PREFIX -> dev.kira.llm.core.CacheBreakpoint.HISTORY_PREFIX
        }
    }.toSet(),
    promptCacheKey = promptCacheKey,
    responseSchema = responseSchema?.let { dev.kira.llm.core.ResponseSchema(it.name, it.schema, it.strict) },
    enableWebSearch = enableWebSearch,
    options = options,
)

private fun dev.kira.llm.core.TokenUsage.toKira(): TokenUsage = TokenUsage(
    inputTokens = inputTokens,
    cachedInputTokens = cachedInputTokens,
    cacheWriteTokens = cacheWriteTokens,
    outputTokens = outputTokens,
    reasoningTokens = reasoningTokens,
    audioInputSeconds = audioInputSeconds,
    audioOutputSeconds = audioOutputSeconds,
    generatedImageCount = generatedImageCount,
)

private fun dev.kira.llm.core.StopReason.toKira(): StopReason = when (this) {
    dev.kira.llm.core.StopReason.END_TURN -> StopReason.END_TURN
    dev.kira.llm.core.StopReason.TOOL_USE -> StopReason.TOOL_USE
    dev.kira.llm.core.StopReason.MAX_TOKENS -> StopReason.MAX_TOKENS
    dev.kira.llm.core.StopReason.CONTENT_FILTER -> StopReason.CONTENT_FILTER
    dev.kira.llm.core.StopReason.STOP_SEQUENCE -> StopReason.STOP_SEQUENCE
    dev.kira.llm.core.StopReason.CANCELLED -> StopReason.CANCELLED
    dev.kira.llm.core.StopReason.OTHER -> StopReason.OTHER
}

private fun dev.kira.llm.core.InferenceEvent.toKira(): InferenceEvent = when (this) {
    is dev.kira.llm.core.InferenceEvent.TextDelta -> InferenceEvent.TextDelta(text)
    is dev.kira.llm.core.InferenceEvent.GeneratedImage -> InferenceEvent.GeneratedImage(mimeType, base64Data, altText)
    is dev.kira.llm.core.InferenceEvent.ReasoningSummaryDelta -> InferenceEvent.ReasoningSummaryDelta(text)
    is dev.kira.llm.core.InferenceEvent.ThinkingBlock -> InferenceEvent.ThinkingBlock(thinking, signature)
    is dev.kira.llm.core.InferenceEvent.OpaqueReasoning -> InferenceEvent.OpaqueReasoning(rawJson)
    is dev.kira.llm.core.InferenceEvent.ToolCallStart -> InferenceEvent.ToolCallStart(callId, name, thoughtSignature)
    is dev.kira.llm.core.InferenceEvent.ToolCallArgsDelta -> InferenceEvent.ToolCallArgsDelta(callId, argsDelta)
    is dev.kira.llm.core.InferenceEvent.ToolCallEnd -> InferenceEvent.ToolCallEnd(callId, thoughtSignature)
    is dev.kira.llm.core.InferenceEvent.Citation -> InferenceEvent.Citation(title, url, snippet)
    is dev.kira.llm.core.InferenceEvent.Usage -> InferenceEvent.Usage(usage.toKira())
    is dev.kira.llm.core.InferenceEvent.Completed -> InferenceEvent.Completed(stopReason.toKira())
    is dev.kira.llm.core.InferenceEvent.Failed -> InferenceEvent.Failed(error.toKiraError())
}

private fun dev.kira.llm.core.RemoteModel.toKira(): RemoteModel = RemoteModel(
    id = id,
    displayName = displayName,
    ownedBy = ownedBy,
    contextWindow = contextWindow,
    capabilities = capabilities?.toKira(),
    kind = when (kind) {
        dev.kira.llm.core.RemoteModelKind.CHAT -> RemoteModelKind.CHAT
        dev.kira.llm.core.RemoteModelKind.DECISION -> RemoteModelKind.DECISION
        dev.kira.llm.core.RemoteModelKind.EMBEDDING -> RemoteModelKind.EMBEDDING
        dev.kira.llm.core.RemoteModelKind.OTHER -> RemoteModelKind.OTHER
    },
    recommendedApi = recommendedApi,
    decisionBaseUrl = decisionBaseUrl,
    inputPriceMicrosPerMillion = inputPriceMicrosPerMillion,
)

private fun DecisionRequest.toKit(): dev.kira.llm.core.DecisionRequest = dev.kira.llm.core.DecisionRequest(
    account = account.toKit(),
    modelId = modelId,
    stateText = stateText,
    questions = questions.mapValues { (_, q) ->
        when (q) {
            is DecisionQuestion.Noul -> dev.kira.llm.core.DecisionQuestion.Noul(q.instructions, q.trueDescription, q.falseDescription)
            is DecisionQuestion.Choice -> dev.kira.llm.core.DecisionQuestion.Choice(q.instructions, q.criteria)
            is DecisionQuestion.Score -> dev.kira.llm.core.DecisionQuestion.Score(q.instructions, q.criteria)
        }
    },
    apiBaseUrl = apiBaseUrl,
)

private fun dev.kira.llm.core.DecisionResult.toKira(): DecisionResult = DecisionResult(
    modelId = modelId,
    answers = answers.mapValues { (_, a) ->
        when (a) {
            is dev.kira.llm.core.DecisionAnswer.Noul -> DecisionAnswer.Noul(a.probability)
            is dev.kira.llm.core.DecisionAnswer.Choice -> DecisionAnswer.Choice(a.choice, a.probabilities, a.confidence)
            is dev.kira.llm.core.DecisionAnswer.Score -> DecisionAnswer.Score(a.score, a.probabilities, a.confidence)
            is dev.kira.llm.core.DecisionAnswer.Refusal -> DecisionAnswer.Refusal(a.message)
        }
    },
    usage = usage?.toKira(),
    costMicrosOverride = costMicrosOverride,
    latencyMs = latencyMs,
)

private fun CredentialResolver.toKit(secrets: SecretStore): KitCredentialResolver =
    KitCredentialResolver(secrets.toLlmVault())

private open class KitInferencePortAdapter(
    private val kitPort: KitInferencePort,
    override val decisionProfile: DecisionProfile,
) : InferencePort {
    override val dialect: Dialect = kitPort.dialect.toKira()

    override suspend fun listModels(account: ProviderAccount): Outcome<List<RemoteModel>> =
        kitPort.listModels(account.toKit()).toOutcome().let { out ->
            when (out) {
                is Outcome.Success -> Outcome.Success(out.value.map { it.toKira() })
                is Outcome.Failure -> out
            }
        }

    override fun stream(request: InferenceRequest): Flow<InferenceEvent> =
        kitPort.stream(request.toKit()).map { it.toKira() }

    override suspend fun embed(request: EmbedRequest): Outcome<EmbedResult> =
        when (
            val res = kitPort.embed(
                dev.kira.llm.core.EmbedRequest(
                    route = request.route.toKit(),
                    account = request.account.toKit(),
                    texts = request.texts,
                    dimensions = request.dimensions,
                ),
            ).toOutcome()
        ) {
            is Outcome.Success -> Outcome.Success(EmbedResult(res.value.vectors, res.value.modelId, res.value.usage.toKira()))
            is Outcome.Failure -> res
        }

    override suspend fun decide(request: DecisionRequest): Outcome<DecisionResult> =
        when (val res = kitPort.decide(request.toKit()).toOutcome()) {
            is Outcome.Success -> Outcome.Success(res.value.toKira())
            is Outcome.Failure -> res
        }
}

/** Thin Kira wrapper over `kira-llm-kit`'s [KitOpenAiResponsesAdapter]. */
class OpenAiResponsesAdapter(
    broker: EgressBroker,
    credentials: CredentialResolver,
) : InferencePort by KitInferencePortAdapter(
    KitOpenAiResponsesAdapter(broker.toLlmHttpProvider(), KitCredentialResolver(credentials.secrets.toLlmVault())),
    DecisionProfiles.OPENAI_RESPONSES,
)

/** Thin Kira wrapper over `kira-llm-kit`'s [KitAnthropicMessagesAdapter]. */
class AnthropicMessagesAdapter(
    broker: EgressBroker,
    credentials: CredentialResolver,
) : InferencePort by KitInferencePortAdapter(
    KitAnthropicMessagesAdapter(broker.toLlmHttpProvider(), KitCredentialResolver(credentials.secrets.toLlmVault())),
    DecisionProfiles.ANTHROPIC_MESSAGES,
)

/** Thin Kira wrapper over `kira-llm-kit`'s [KitGeminiAdapter]. */
class GeminiAdapter(
    broker: EgressBroker,
    credentials: CredentialResolver,
) : InferencePort by KitInferencePortAdapter(
    KitGeminiAdapter(broker.toLlmHttpProvider(), KitCredentialResolver(credentials.secrets.toLlmVault()), KiraLlmLogger),
    DecisionProfiles.GEMINI,
) {
    companion object {
        const val THINKING_LEVEL: String = KitGeminiAdapter.THINKING_LEVEL
        const val THINKING_BUDGET: String = KitGeminiAdapter.THINKING_BUDGET
    }
}

/** Thin Kira wrapper over `kira-llm-kit`'s [KitOpenAiCompatAdapter]. */
class OpenAiCompatAdapter(
    broker: EgressBroker,
    credentials: CredentialResolver,
) : InferencePort by KitInferencePortAdapter(
    KitOpenAiCompatAdapter(broker.toLlmHttpProvider(), KitCredentialResolver(credentials.secrets.toLlmVault()), KiraLlmLogger),
    DecisionProfiles.OPENAI_CHAT_COMPAT,
)

/** Thin Kira wrapper over `kira-llm-kit`'s [KitOpenAiTranscription]. */
class OpenAiTranscription(
    broker: EgressBroker,
    credentials: CredentialResolver,
) {
    private val kit = KitOpenAiTranscription(broker.toLlmHttpProvider(), KitCredentialResolver(credentials.secrets.toLlmVault()))

    suspend fun transcribe(
        account: ProviderAccount,
        modelId: String,
        audioBytes: ByteArray,
        filename: String,
        mimeType: String,
        language: String? = null,
        vocabularyPrompt: String? = null,
    ): Outcome<String> = kit.transcribe(
        account = account.toKit(),
        modelId = modelId,
        audioBytes = audioBytes,
        filename = filename,
        mimeType = mimeType,
        language = language,
        vocabularyPrompt = vocabularyPrompt,
    ).toOutcome()
}

/** Thin Kira wrapper over `kira-llm-kit`'s [KitOpenAiRealtimeSecrets]. */
class OpenAiRealtimeSecrets(
    broker: EgressBroker,
    credentials: CredentialResolver,
) {
    private val kit = KitOpenAiRealtimeSecrets(broker.toLlmHttpProvider(), KitCredentialResolver(credentials.secrets.toLlmVault()))

    suspend fun mint(
        account: ProviderAccount,
        modelId: String,
        voice: String? = null,
    ): Outcome<RealtimeClientSecret> = kit.mint(account.toKit(), modelId, voice).toOutcome()
}

/** Thin Kira wrapper over `kira-llm-kit`'s [KitGeminiAudioTranscription]. */
class GeminiAudioTranscription(
    broker: EgressBroker,
    credentials: CredentialResolver,
) {
    private val kit = KitGeminiAudioTranscription(broker.toLlmHttpProvider(), KitCredentialResolver(credentials.secrets.toLlmVault()), KiraLlmLogger)

    suspend fun transcribe(
        account: ProviderAccount,
        modelId: String,
        audioBase64: String,
        mimeType: String,
        languageHint: String? = null,
        vocabularyPrompt: String? = null,
    ): Outcome<String> = kit.transcribe(
        account = account.toKit(),
        modelId = modelId,
        audioBase64 = audioBase64,
        mimeType = mimeType,
        languageHint = languageHint,
        vocabularyPrompt = vocabularyPrompt,
    ).toOutcome()
}
