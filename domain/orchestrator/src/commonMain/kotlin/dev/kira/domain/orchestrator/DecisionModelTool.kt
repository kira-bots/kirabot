package dev.kira.domain.orchestrator

import dev.kira.core.common.SimpleLock
import dev.kira.core.database.KiraStore
import dev.kira.core.model.ChatId
import dev.kira.core.model.MessageId
import dev.kira.core.model.MessageRole
import dev.kira.core.model.Outcome
import dev.kira.core.model.ProviderAccountId
import dev.kira.core.model.RouteId
import dev.kira.domain.providers.AccountRepository
import dev.kira.domain.providers.AuthKind
import dev.kira.domain.providers.BackgroundCall
import dev.kira.domain.providers.BackgroundUsageSink
import dev.kira.domain.providers.CapabilitySet
import dev.kira.domain.providers.DecisionProfile
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.DialectPortResolver
import dev.kira.domain.providers.InferenceEvent
import dev.kira.domain.providers.InferenceMessage
import dev.kira.domain.providers.InferencePart
import dev.kira.domain.providers.InferenceRequest
import dev.kira.domain.providers.ModelCatalogLookup
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.ProviderAccount
import dev.kira.domain.providers.ProviderRoute
import dev.kira.domain.providers.ResolvedRoute
import dev.kira.domain.providers.RouteRepository
import dev.kira.domain.providers.ThinkingEffortSupport
import dev.kira.domain.providers.TokenUsage
import dev.kira.domain.providers.ToolChoice
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Resolves the user's configured Decision Model (`<accountId>::<modelId>` in `agent.decision_model`, gated by
 * `agent.decision_model.enabled`).
 * - [resolveDedicatedDecision] returns a [DedicatedDecisionTarget] for single-pass Decisions API routing
 *   (`gemini-decision-2`, `jev-1.16`, `gpt-6-luna-decision`).
 * - [resolve] returns a generative chat [ResolvedRoute] for `consult_decision_model` ONLY when enabled and
 *   configured to a generative chat model (never returning a non-generative `systemone`/`google-decisions` model).
 */
class DecisionModelConfigResolver(
    private val store: KiraStore,
    private val accounts: AccountRepository,
    private val routes: RouteRepository,
    private val catalog: ModelCatalogLookup,
    private val hasCredential: suspend (ProviderAccount) -> Boolean = { true },
    private val decisionBaseUrlLookup: (ProviderAccountId, String) -> String? = { _, _ -> null },
) {
    fun isEnabled(): Boolean {
        val flag = store.settings.get(DECISION_MODEL_ENABLED_SETTING)?.trim()
        if (flag == "0" || flag.equals("false", ignoreCase = true)) return false
        if (flag == "1" || flag.equals("true", ignoreCase = true)) return true
        // Legacy compatibility: if a model key was configured before the explicit switch existed, treat as enabled.
        return !store.settings.get(ConsultDecisionModelTool.DECISION_MODEL_SETTING).isNullOrBlank()
    }

    suspend fun resolveDedicatedDecision(): DedicatedDecisionTarget? {
        if (!isEnabled()) return null
        val (resolved, isDedicated) = resolveInternal() ?: return null
        if (!isDedicated) return null
        val apiBaseUrl = decisionBaseUrlLookup(resolved.account.id, resolved.route.modelId)
        return DedicatedDecisionTarget(route = resolved, apiBaseUrl = apiBaseUrl)
    }

    suspend fun resolve(): ResolvedRoute? {
        if (!isEnabled()) return null
        val (resolved, isDedicated) = resolveInternal() ?: return null
        // Never send /chat/completions or generateContent to non-generative decision classifier models.
        return if (isDedicated) null else resolved
    }

    private suspend fun resolveInternal(): Pair<ResolvedRoute, Boolean>? {
        val raw = store.settings.get(ConsultDecisionModelTool.DECISION_MODEL_SETTING)?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val sep = raw.indexOf("::")
        if (sep <= 0 || sep >= raw.length - 2) return null
        val accountId = ProviderAccountId(raw.substring(0, sep))
        val modelId = raw.substring(sep + 2).trim()
        if (modelId.isEmpty()) return null

        val account = accounts.getCached(accountId)?.takeIf { it.enabled } ?: return null
        if (account.authKind != AuthKind.LOCAL_NONE && !hasCredential(account)) return null

        val existing = routes.listCached().firstOrNull {
            it.enabled && it.accountId == account.id && it.modelId.equals(modelId, ignoreCase = true)
        }
        val entry = catalog.lookup(account.dialect, modelId)
        val isDedicated = entry?.capabilities?.decision == true || isDedicatedDecisionModelId(modelId)
        val route = existing ?: ProviderRoute(
            id = RouteId("decision:${account.id.value}:$modelId"),
            accountId = account.id,
            modelId = modelId,
            displayName = entry?.displayName ?: modelId,
            role = ModelRole.FAST,
            priority = 0,
            enabled = true,
            createdAt = 0L,
            updatedAt = 0L,
        )
        val capabilities = (entry?.capabilities ?: CapabilitySet(decision = isDedicated)).withOverrides(route.capabilityOverrides)
        return ResolvedRoute(
            account = account,
            route = route,
            capabilities = capabilities,
            pricing = entry?.pricing,
        ) to isDedicated
    }

    companion object {
        const val DECISION_MODEL_ENABLED_SETTING = "agent.decision_model.enabled"

        fun isDedicatedDecisionModelId(modelId: String): Boolean {
            val id = modelId.trim().lowercase()
            return id.startsWith("gemini-decision") ||
                id.startsWith("jev-") ||
                id.endsWith("-decision") ||
                id.contains("/gemini-decision")
        }
    }
}

/**
 * Built-in pure-reasoning escalation tool (`consult_decision_model`) backed by the user's existing
 * provider API key and selected Decision Model.
 *
 * Guardrails:
 * 1. Auto-hidden unless [resolveRoute] returns a configured, ready route.
 * 2. Pure reasoning only (`tools = emptyList()`, `ToolChoice.None`) — cannot recurse or trigger side effects.
 * 3. Focused payload (`question`, concise `context_summary`, optional `options`) — never forwards full chat history.
 * 4. Maximum 1 invocation per turn (`ctx.runId`).
 * 5. Strict wall-clock timeout + graceful non-fatal fallback when offline or failing.
 */
class ConsultDecisionModelTool(
    private val resolveRoute: suspend () -> ResolvedRoute?,
    private val dialects: DialectPortResolver,
    private val usageSink: BackgroundUsageSink? = null,
    private val isOnline: () -> Boolean = { true },
    private val timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
) : KiraTool {
    override val name = TOOL_NAME
    override val description = "Consult the user's configured Decision Model for a pure-reasoning second opinion ONLY on high-stakes decisions, ambiguous trade-offs/conflicts, or complex multi-constraint reasoning. Never use for greetings, simple questions, or routine tool steps. Max 1 call per turn; pass only a concise context_summary (never full chat history)."
    override val effectClass = EffectClass.READ
    override val scope = ToolScope.BASE
    override val untrustedByDefault = false
    override val inputSchema = buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject {
            put("question", buildJsonObject {
                put("type", "string")
                put("description", "The specific decision, dilemma, or complex reasoning question to evaluate.")
            })
            put("context_summary", buildJsonObject {
                put("type", "string")
                put("description", "Concise summary of ONLY the relevant facts and constraints (max 3000 chars; never paste full chat history).")
            })
            put("options", buildJsonObject {
                put("type", "array")
                put("items", buildJsonObject { put("type", "string") })
                put("description", "Optional candidate choices or approaches to compare.")
            })
        })
        put("required", JsonArray(listOf(JsonPrimitive("question"), JsonPrimitive("context_summary"))))
    }

    private val lock = SimpleLock()
    private val usedRuns = ArrayDeque<String>()

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val question = args["question"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val summary = args["context_summary"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (question.isEmpty() || summary.isEmpty()) {
            return ToolOutcome.Error("invalid_args", "Both question and context_summary are required.", retryable = false)
        }
        val options = runCatching {
            args["options"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
        }.getOrNull().orEmpty().take(MAX_OPTIONS)

        // Guardrail: max 1 consultation per turn (runId).
        val alreadyCalled = lock.withLock {
            val id = ctx.runId.value
            if (id in usedRuns) {
                true
            } else {
                usedRuns.addLast(id)
                while (usedRuns.size > MAX_TRACKED_RUNS) usedRuns.removeFirst()
                false
            }
        }
        if (alreadyCalled) {
            return ToolOutcome.Error(
                code = "turn_limit_reached",
                message = "consult_decision_model can only be called once per turn. Proceed with your own judgment using the first consultation.",
                retryable = false,
            )
        }

        if (!isOnline()) {
            return unavailableFallback(ctx, "offline", "Device is currently offline.")
        }
        val resolved = resolveRoute()
            ?: return unavailableFallback(ctx, "unconfigured", "No Decision Model is currently configured.")
        val port = when (val p = dialects.requirePort(resolved.account.dialect)) {
            is Outcome.Success -> p.value
            is Outcome.Failure -> return unavailableFallback(ctx, "dialect_unavailable", p.error.detail ?: p.error.messageKey)
        }

        val focusedPrompt = buildString {
            appendLine("## Question")
            appendLine(question.take(MAX_QUESTION_CHARS))
            appendLine()
            appendLine("## Context Summary")
            appendLine(summary.take(MAX_SUMMARY_CHARS))
            if (options.isNotEmpty()) {
                appendLine()
                appendLine("## Candidate Options")
                options.forEachIndexed { idx, opt -> appendLine("${idx + 1}. ${opt.take(400)}") }
            }
        }.trimEnd()

        val request = InferenceRequest(
            route = resolved.route,
            account = resolved.account,
            systemPrompt = DECISION_SYSTEM_PROMPT,
            messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text(focusedPrompt)))),
            tools = emptyList(),
            toolChoice = ToolChoice.None,
            maxOutputTokens = MAX_OUTPUT_TOKENS,
            options = decisionReasoningOptions(resolved),
            enableWebSearch = false,
            promptCacheKey = "kira-decision:${resolved.account.id.value}:${resolved.route.modelId}",
        )

        var reply = ""
        var usage: TokenUsage? = null
        var failureReason: String? = null
        val started = kotlin.time.TimeSource.Monotonic.markNow()
        val completed = withTimeoutOrNull(timeoutMillis) {
            try {
                val sb = StringBuilder()
                port.stream(request).collect { event ->
                    when (event) {
                        is InferenceEvent.TextDelta -> sb.append(event.text)
                        is InferenceEvent.Usage -> usage = event.usage
                        is InferenceEvent.Failed -> failureReason = event.error.detail ?: event.error.messageKey
                        else -> Unit
                    }
                }
                reply = sb.toString().trim()
                true
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                failureReason = t::class.simpleName ?: "error"
                true
            }
        }
        val latencyMs = started.elapsedNow().inWholeMilliseconds

        if (usage != null) {
            runCatching {
                usageSink?.record(
                    BackgroundCall(
                        purpose = "decision_model",
                        route = resolved,
                        usage = usage,
                        chatId = ctx.chatId,
                        spaceId = ctx.spaceId,
                        triggerMessageId = ctx.userMessageId?.let(::MessageId),
                        latencyMs = latencyMs,
                    ),
                )
            }
        }

        if (completed == null) {
            return unavailableFallback(ctx, "timeout", "Decision model timed out after ${timeoutMillis / 1000}s.")
        }
        if (failureReason != null || reply.isEmpty()) {
            return unavailableFallback(ctx, "provider_error", failureReason ?: "Empty response from decision model.")
        }

        val cappedReply = reply.take(MAX_REPLY_CHARS)
        return ToolOutcome.Result(
            data = buildJsonObject {
                put("status", "ok")
                put("model", resolved.route.displayName)
                put("model_id", resolved.route.modelId)
                put("analysis", cappedReply)
            },
            displayText = "Decision model (${resolved.route.displayName}):\n$cappedReply",
            tainted = ctx.isTainted,
        )
    }

    private fun unavailableFallback(ctx: ToolContext, code: String, reason: String): ToolOutcome.Result =
        ToolOutcome.Result(
            data = buildJsonObject {
                put("status", "unavailable")
                put("fallback", true)
                put("code", code)
                put("reason", reason)
                put("instruction", "Decision model is unavailable right now. Continue seamlessly and answer the user directly using your own best judgment.")
            },
            displayText = "Decision model unavailable ($reason). Proceeding with primary model reasoning.",
            tainted = ctx.isTainted,
        )

    private fun decisionReasoningOptions(route: ResolvedRoute): JsonObject {
        val supported = ThinkingEffortSupport.supportedEffortsFor(route)
        if (supported.isEmpty()) return JsonObject(emptyMap())
        val effort = ThinkingEffortSupport.coerceEffort("medium", supported) ?: return JsonObject(emptyMap())
        val lower = route.route.modelId.lowercase()
        return when (route.account.dialect) {
            Dialect.GEMINI -> buildJsonObject {
                when {
                    lower.startsWith("gemini-3") || lower.startsWith("gemini-4") ->
                        put(DecisionProfile.GEMINI_THINKING_LEVEL_OPTION, effort)
                    lower.startsWith("gemini-2.5") -> put("thinking_budget", 2048)
                }
            }
            Dialect.OPENAI_RESPONSES, Dialect.OPENAI_CHAT_COMPAT -> buildJsonObject { put("reasoning_effort", effort) }
            Dialect.ANTHROPIC_MESSAGES -> buildJsonObject { put("thinking_budget_tokens", 4096) }
        }
    }

    companion object {
        const val TOOL_NAME = "consult_decision_model"
        const val DECISION_MODEL_SETTING = "agent.decision_model"
        const val DEFAULT_TIMEOUT_MILLIS = 35_000L
        private const val MAX_OUTPUT_TOKENS = 4_096
        private const val MAX_QUESTION_CHARS = 1_000
        private const val MAX_SUMMARY_CHARS = 3_000
        private const val MAX_REPLY_CHARS = 3_200
        private const val MAX_OPTIONS = 8
        private const val MAX_TRACKED_RUNS = 200

        private const val DECISION_SYSTEM_PROMPT =
            "You are a pure-reasoning Decision Advisor consulted by a primary assistant. " +
                "You have no tools. Analyze the focused question, constraints, and options carefully, " +
                "identify hidden trade-offs or risks, and return a clear, concise, decisive recommendation (under 250 words). " +
                "Match the language of the question."

        const val GUIDANCE_NOTE =
            "## Decision Escalation Guidance\n" +
                "- `consult_decision_model` is available for pure-reasoning second opinions.\n" +
                "- Use it ONLY for high-stakes decisions, ambiguous trade-offs/conflicts, or complex multi-constraint reasoning.\n" +
                "- NEVER use it for greetings, simple lookups, casual chat, or straightforward tool actions.\n" +
                "- Limit: at most 1 call per turn, passing only a focused `context_summary` (never full chat history).\n" +
                "- If it returns `status: unavailable`, continue seamlessly with your own reasoning."
    }
}
