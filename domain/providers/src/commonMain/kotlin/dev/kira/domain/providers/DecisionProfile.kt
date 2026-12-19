package dev.kira.domain.providers

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Per-provider configuration for fast model-assisted decisions (T1 retrieval planning, query rewrite, and
 * future per-provider extraction).
 *
 * Moves provider-specific planner model substitution, hedging, reasoning control, structured-output support,
 * latency budget, slow-route pause, and measured within-budget evidence out of the orchestrator and into data
 * owned by each provider adapter. Unmeasured providers use [DEFAULT], which plans on the route's own model
 * with safe defaults.
 */
data class DecisionProfile(
    /** Model ID substituted when the Fast role falls back to another chat route; null uses the route's own model. */
    val plannerModel: String? = null,
    /** Default number of hedged identical planner calls when [modelHedges] has no entry for the model. */
    val defaultHedge: Int = DEFAULT_HEDGE,
    /** Per-model hedge count overrides (for models whose tail latency benefits from extra hedged calls). */
    val modelHedges: Map<String, Int> = emptyMap(),
    /** Maximum milliseconds T1 may add before falling back to T0 (AT-ORCH-06). */
    val budgetMillis: Long = DEFAULT_BUDGET_MILLIS,
    /** How reasoning models on this provider are asked to spend minimal thinking on fast planner calls. */
    val reasoningControl: PlannerReasoningControl = PlannerReasoningControl.ReasoningEffort(),
    /** Whether this provider accepts strict JSON-schema structured output for planner and rewrite calls. */
    val supportsStructuredOutput: Boolean = true,
    /** Pause policy after repeated planner timeouts on a route. */
    val slowRoutePolicy: SlowRoutePolicy = SlowRoutePolicy.DEFAULT,
    /**
     * Grace window (ms) after [budgetMillis] to keep one timed-out planner call alive in the background so a
     * valid plan arriving just past the budget populates the topic cache for follow-up turns without delaying
     * the current turn. Set to 0 to cancel every call immediately at the budget.
     */
    val lateCacheGraceMillis: Long = DEFAULT_LATE_CACHE_GRACE_MILLIS,
    /** Held-out fraction of planner calls that answered within [budgetMillis] (null until measured). */
    val measuredWithinBudgetRate: Double? = null,
    /** CI run ID or reference for [measuredWithinBudgetRate] (null until measured). */
    val measuredEvidenceRun: String? = null,
    /** Optional per-provider extraction model (adopted only where the extraction eval shows a gain on a fresh split). */
    val extractionModel: String? = null,
) {
    init {
        require(defaultHedge >= 1) { "defaultHedge must be at least 1" }
        require(modelHedges.values.all { it >= 1 }) { "every model hedge must be at least 1" }
        require(budgetMillis > 0) { "budgetMillis must be positive" }
        require(lateCacheGraceMillis >= 0) { "lateCacheGraceMillis must be non-negative" }
        require(measuredWithinBudgetRate == null || measuredWithinBudgetRate in 0.0..1.0) {
            "measuredWithinBudgetRate must be in 0.0..1.0"
        }
    }

    /** Number of hedged identical calls T1 sends to [modelId]. */
    fun hedgeFor(modelId: String): Int = modelHedges[modelId] ?: defaultHedge

    /** Request options asking a reasoning model on this provider to minimize thinking for a fast decision call. */
    fun reasoningOptionsFor(modelId: String): JsonObject = reasoningControl.optionsFor(modelId)

    companion object {
        /** AT-ORCH-06: T1 adds at most this much to a turn's time to first token. */
        const val DEFAULT_BUDGET_MILLIS: Long = 600

        /**
         * Background grace window after [DEFAULT_BUDGET_MILLIS] for caching a late plan in the topic cache.
         * Held-out late plans mostly land at 600–720 ms, so 400 ms catches them without holding sockets open.
         */
        const val DEFAULT_LATE_CACHE_GRACE_MILLIS: Long = 400

        /** Two hedged calls (planner-bench run 46794046103: 92% within budget against 67% for one call). */
        const val DEFAULT_HEDGE: Int = 2

        /** Request option the Gemini adapter reads as `thinkingConfig.thinkingLevel` (GeminiAdapter.THINKING_LEVEL). */
        const val GEMINI_THINKING_LEVEL_OPTION: String = "thinking_level"
        const val GEMINI_PLANNER_THINKING_LEVEL: String = "minimal"

        /** Baseline profile for unmeasured or custom providers: uses the route's own model and standard defaults. */
        val DEFAULT: DecisionProfile = DecisionProfile()
    }
}

/**
 * Pause policy when a route repeatedly misses its planner budget: after [timeouts] misses in the last
 * [window] calls, T1 skips the next [skips] eligible turns before trying the route again.
 */
data class SlowRoutePolicy(
    val timeouts: Int = DEFAULT_TIMEOUTS,
    val window: Int = DEFAULT_WINDOW,
    val skips: Int = DEFAULT_SKIPS,
) {
    init {
        require(timeouts >= 1) { "timeouts must be at least 1" }
        require(window >= timeouts) { "window ($window) must be at least timeouts ($timeouts)" }
        require(skips >= 0) { "skips must be non-negative" }
    }

    companion object {
        /**
         * Budget misses among a route's last [DEFAULT_WINDOW] calls after which its T1 calls are paused. A route
         * that always misses (gpt-4o-mini on the Main route: 4 of 4) is paused after four calls.
         */
        const val DEFAULT_TIMEOUTS: Int = 4

        /** How many of a route's most recent T1 calls [DEFAULT_TIMEOUTS] counts over. */
        const val DEFAULT_WINDOW: Int = 5

        /** Eligible turns that keep T0's plan without calling a paused route, before T1 is tried again. */
        const val DEFAULT_SKIPS: Int = 8

        val DEFAULT: SlowRoutePolicy = SlowRoutePolicy()

        /**
         * Policy for measured fast planner profiles (OpenAI `gpt-5.4-mini` 84% held-out, Gemini
         * `gemini-3.5-flash-lite` 77% held-out): requires 5 misses in 6 calls before pausing and probes again
         * after 3 skipped turns, limiting `SLOW_ROUTE` casualties during brief latency spikes while still
         * shedding load during sustained degradation.
         */
        val MEASURED_FAST: SlowRoutePolicy = SlowRoutePolicy(timeouts = 5, window = 6, skips = 3)
    }
}

/** How a provider asks a reasoning model to spend minimal thinking on a fast planner or rewrite call. */
sealed interface PlannerReasoningControl {
    /** Fixed provider-specific options (e.g. Gemini `thinking_level = "minimal"`). */
    data class FixedOptions(val options: JsonObject) : PlannerReasoningControl

    /**
     * OpenAI-style `reasoning_effort` selection: matches the lowercased model ID against [rules] in order,
     * falling back to [defaultEffort], and optionally sets `skip_reasoning_summary = true`.
     */
    data class ReasoningEffort(
        val rules: List<EffortRule> = DEFAULT_RULES,
        val defaultEffort: String = "low",
        val skipReasoningSummary: Boolean = true,
    ) : PlannerReasoningControl {
        data class EffortRule(val pattern: String, val effort: String) {
            private val regex: Regex = Regex(pattern)

            fun matches(lowercasedModelId: String): Boolean = regex.containsMatchIn(lowercasedModelId)
        }

        fun effortFor(modelId: String): String {
            val id = modelId.lowercase()
            return rules.firstOrNull { it.matches(id) }?.effort ?: defaultEffort
        }

        companion object {
            /**
             * Lowest effort each reasoning family accepts: GPT-5.1 and later take "none" (the bench's gpt-5.4 runs
             * used it), GPT-5 and its mini and nano take "minimal", other reasoning models take "low".
             */
            val DEFAULT_RULES: List<EffortRule> = listOf(
                EffortRule("^gpt-5\\.[1-9]", "none"),
                EffortRule("^gpt-6", "none"),
                EffortRule("^hy4", "none"),
                EffortRule("^gpt-5", "minimal"),
            )
        }
    }

    /** Send no extra reasoning options on planner calls. */
    data object None : PlannerReasoningControl

    fun optionsFor(modelId: String): JsonObject = when (this) {
        is FixedOptions -> options
        is ReasoningEffort -> buildJsonObject {
            put("reasoning_effort", effortFor(modelId))
            if (skipReasoningSummary) put("skip_reasoning_summary", true)
        }
        None -> JsonObject(emptyMap())
    }
}

/** Bundled per-dialect decision profiles backed by live benchmark measurements. */
object DecisionProfiles {
    /**
     * OpenAI Responses profile. `gpt-5.4-mini` with 3 hedged calls: 92% within 600 ms on dev (planner-bench
     * run 46801388844), 84% within 600 ms on held-out (planner-heldout run 46802847658, 2026-12-02).
     */
    val OPENAI_RESPONSES: DecisionProfile = DecisionProfile(
        plannerModel = "gpt-5.4-mini",
        defaultHedge = DecisionProfile.DEFAULT_HEDGE,
        modelHedges = mapOf("gpt-5.4-mini" to 3),
        budgetMillis = DecisionProfile.DEFAULT_BUDGET_MILLIS,
        reasoningControl = PlannerReasoningControl.ReasoningEffort(),
        supportsStructuredOutput = true,
        slowRoutePolicy = SlowRoutePolicy.MEASURED_FAST,
        measuredWithinBudgetRate = 0.84,
        measuredEvidenceRun = "46802847658",
    )

    /**
     * Gemini profile. `gemini-3.5-flash-lite` with 2 hedged calls and `thinking_level = "minimal"`:
     * 96% within 600 ms on dev (planner-bench run 46801388844), 77% within 600 ms on held-out
     * (planner-heldout run 46802847658, 2026-12-02).
     */
    val GEMINI: DecisionProfile = DecisionProfile(
        plannerModel = "gemini-3.5-flash-lite",
        defaultHedge = DecisionProfile.DEFAULT_HEDGE,
        modelHedges = emptyMap(),
        budgetMillis = DecisionProfile.DEFAULT_BUDGET_MILLIS,
        reasoningControl = PlannerReasoningControl.FixedOptions(
            buildJsonObject {
                put(DecisionProfile.GEMINI_THINKING_LEVEL_OPTION, DecisionProfile.GEMINI_PLANNER_THINKING_LEVEL)
            },
        ),
        supportsStructuredOutput = true,
        slowRoutePolicy = SlowRoutePolicy.MEASURED_FAST,
        measuredWithinBudgetRate = 0.77,
        measuredEvidenceRun = "46802847658",
    )

    /** Anthropic Messages: unmeasured (no repo API key), so uses the route's own model and safe defaults. */
    val ANTHROPIC_MESSAGES: DecisionProfile = DecisionProfile.DEFAULT

    /** OpenAI-compatible (OpenRouter, Ollama, local): unmeasured, uses the route's own model and safe defaults. */
    val OPENAI_CHAT_COMPAT: DecisionProfile = DecisionProfile.DEFAULT

    fun defaultFor(dialect: Dialect): DecisionProfile = when (dialect) {
        Dialect.OPENAI_RESPONSES -> OPENAI_RESPONSES
        Dialect.GEMINI -> GEMINI
        Dialect.ANTHROPIC_MESSAGES -> ANTHROPIC_MESSAGES
        Dialect.OPENAI_CHAT_COMPAT -> OPENAI_CHAT_COMPAT
    }

    /** Hedge count declared by any bundled profile for [modelId], or [DecisionProfile.DEFAULT_HEDGE]. */
    fun hedgeFor(modelId: String): Int =
        Dialect.entries.firstNotNullOfOrNull { defaultFor(it).modelHedges[modelId] }
            ?: DecisionProfile.DEFAULT_HEDGE
}
