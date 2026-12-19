package dev.kira.domain.providers

/**
 * Resolves the exact thinking/reasoning effort levels supported by a specific model and snaps any saved
 * preference to a supported level so unsupported effort values are never shown in the UI or sent on the wire.
 */
object ThinkingEffortSupport {
    /** Canonical intensity ordering from lightest to heaviest reasoning. */
    val CANONICAL_ORDER: List<String> = listOf("none", "minimal", "low", "medium", "high", "xhigh", "max")
    val VALID_EFFORTS: Set<String> = CANONICAL_ORDER.toSet()

    fun normalize(raw: String?): String? = raw?.trim()?.lowercase()?.takeIf { it in VALID_EFFORTS }

    /**
     * Returns the ordered list of thinking effort levels supported by `(dialect, baseUrl, modelId, capabilities)`.
     * Returns an empty list when the model does not support configurable thinking effort.
     */
    fun supportedEffortsFor(
        dialect: Dialect,
        baseUrl: String,
        modelId: String,
        capabilities: CapabilitySet? = null,
    ): List<String> {
        val discovered = capabilities?.reasoningEfforts
            .orEmpty()
            .mapNotNull(::normalize)
            .distinct()
            .sortedBy { CANONICAL_ORDER.indexOf(it) }
        if (discovered.isNotEmpty()) return discovered

        val lower = modelId.substringAfter('/').lowercase()
        val isOpenCode = "opencode.ai" in baseUrl.lowercase()

        // Never offer thinking controls on realtime audio, transcription, or embedding models.
        if ("live" in lower || "realtime" in lower || "transcribe" in lower || "embed" in lower) {
            return emptyList()
        }

        return when (dialect) {
            Dialect.GEMINI -> when {
                lower.startsWith("gemini-3") || lower.startsWith("gemini-4") -> {
                    if ("pro" in lower || "hydrogen" in lower) listOf("low", "medium", "high")
                    else listOf("minimal", "low", "medium", "high")
                }
                lower.startsWith("gemini-2.5") -> {
                    if ("pro" in lower) listOf("low", "medium", "high")
                    else listOf("minimal", "low", "medium", "high")
                }
                else -> emptyList()
            }
            Dialect.OPENAI_RESPONSES -> when {
                Regex("^gpt-5\\.[1-9]").containsMatchIn(lower) || lower.startsWith("gpt-6") ->
                    listOf("none", "low", "medium", "high")
                lower.startsWith("gpt-5") ->
                    listOf("minimal", "low", "medium", "high")
                lower.startsWith("o1") || lower.startsWith("o3") || lower.startsWith("o4") ->
                    listOf("low", "medium", "high")
                else -> emptyList()
            }
            Dialect.ANTHROPIC_MESSAGES -> when {
                lower.startsWith("claude-sonnet-4") ||
                    lower.startsWith("claude-opus-4") ||
                    lower.startsWith("claude-haiku-4-5") ||
                    lower.startsWith("claude-3-7") ||
                    "-5-" in lower ->
                    listOf("low", "medium", "high", "max")
                else -> emptyList()
            }
            Dialect.OPENAI_CHAT_COMPAT -> when {
                lower.startsWith("deepseek-v4-pro") -> listOf("high", "max")
                lower.startsWith("deepseek-v4") -> listOf("low", "high", "max")
                lower.startsWith("hy4") -> listOf("none", "high")
                lower.startsWith("gpt-5.6") || lower.startsWith("gpt-6") ->
                    listOf("none", "low", "medium", "high", "xhigh", "max")
                Regex("^gpt-5\\.[1-9]").containsMatchIn(lower) ->
                    listOf("none", "low", "medium", "high")
                lower.startsWith("gpt-5") ->
                    listOf("minimal", "low", "medium", "high")
                lower.startsWith("o1") || lower.startsWith("o3") || lower.startsWith("o4") ->
                    listOf("low", "medium", "high")
                lower.startsWith("claude-haiku-5") || lower.startsWith("claude-sonnet-5") || lower.startsWith("claude-opus-5") ->
                    listOf("low", "medium", "high", "xhigh", "max")
                lower.startsWith("grok-4") || lower.startsWith("step-5") || lower.startsWith("minimax-m3.1") || lower.startsWith("minimax-m4") ->
                    listOf("low", "medium", "high", "xhigh")
                lower.startsWith("glm-5") -> listOf("low", "high", "max")
                lower.startsWith("gemini-4-argon") -> listOf("low", "medium", "high")
                lower.startsWith("kimi-k3.1") -> listOf("low", "high", "max")
                lower.startsWith("kimi-k3") -> listOf("max")
                lower.startsWith("qwen3.8") -> listOf("low", "medium", "xhigh")
                lower.startsWith("qwen4") -> listOf("low", "high", "xhigh")
                lower.startsWith("muse-ember") -> listOf("minimal", "low", "medium", "high", "xhigh", "max")
                lower.startsWith("deepseek-r1") || lower.startsWith("deepseek-reasoner") ->
                    if (isOpenCode) listOf("low", "high", "max") else emptyList()
                capabilities?.reasoning == true && isOpenCode -> listOf("low", "medium", "high")
                else -> emptyList()
            }
        }
    }

    fun supportedEffortsFor(route: ResolvedRoute): List<String> = supportedEffortsFor(
        dialect = route.account.dialect,
        baseUrl = route.account.baseUrl,
        modelId = route.route.modelId,
        capabilities = route.capabilities,
    )

    /**
     * Snaps [requested] to the closest effort in [supported] along [CANONICAL_ORDER],
     * preferring the nearest lower-or-equal level when equidistant so cost/latency never spikes unexpectedly.
     */
    fun coerceEffort(requested: String?, supported: List<String>): String? {
        if (supported.isEmpty()) return null
        val norm = normalize(requested) ?: "low"
        if (norm in supported) return norm
        val targetIdx = CANONICAL_ORDER.indexOf(norm).coerceAtLeast(0)
        return supported.minWith(
            compareBy<String> { kotlin.math.abs(CANONICAL_ORDER.indexOf(it) - targetIdx) }
                .thenBy { CANONICAL_ORDER.indexOf(it) },
        )
    }
}
