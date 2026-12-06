package dev.kira.domain.providers

import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Contract tests for [DecisionProfile], [DecisionProfiles], [SlowRoutePolicy] and [PlannerReasoningControl]. */
class DecisionProfileContractTest {
    @Test fun openAiAndGeminiProfilesMatchMeasuredSettings() {
        val openai = DecisionProfiles.defaultFor(Dialect.OPENAI_RESPONSES)
        assertEquals("gpt-5.4-mini", openai.plannerModel)
        assertEquals(3, openai.hedgeFor("gpt-5.4-mini"))
        assertEquals(2, openai.hedgeFor("gpt-4o-mini"))
        assertEquals(600L, openai.budgetMillis)
        assertEquals(SlowRoutePolicy.MEASURED_FAST, openai.slowRoutePolicy)
        assertTrue(openai.supportsStructuredOutput)
        assertEquals(0.84, openai.measuredWithinBudgetRate)
        assertEquals("46802847658", openai.measuredEvidenceRun)
        assertNull(openai.extractionModel)

        val openaiOpts = openai.reasoningOptionsFor("gpt-5.4-mini")
        assertEquals("none", openaiOpts["reasoning_effort"]?.jsonPrimitive?.content)
        assertEquals(true, openaiOpts["skip_reasoning_summary"]?.jsonPrimitive?.booleanOrNull)

        val gemini = DecisionProfiles.defaultFor(Dialect.GEMINI)
        assertEquals("gemini-3.5-flash-lite", gemini.plannerModel)
        assertEquals(2, gemini.hedgeFor("gemini-3.5-flash-lite"))
        assertEquals(600L, gemini.budgetMillis)
        assertEquals(SlowRoutePolicy.MEASURED_FAST, gemini.slowRoutePolicy)
        assertTrue(gemini.supportsStructuredOutput)
        assertEquals(0.77, gemini.measuredWithinBudgetRate)
        assertEquals("46802847658", gemini.measuredEvidenceRun)
        assertNull(gemini.extractionModel)

        val geminiOpts = gemini.reasoningOptionsFor("gemini-3.5-flash-lite")
        assertEquals("minimal", geminiOpts[DecisionProfile.GEMINI_THINKING_LEVEL_OPTION]?.jsonPrimitive?.content)
        assertNull(geminiOpts["reasoning_effort"])
    }

    @Test fun unmeasuredDialectsUseSafeDefaultsAndNoPlannerSubstitution() {
        listOf(Dialect.ANTHROPIC_MESSAGES, Dialect.OPENAI_CHAT_COMPAT).forEach { dialect ->
            val profile = DecisionProfiles.defaultFor(dialect)
            assertEquals(DecisionProfile.DEFAULT, profile)
            assertNull(profile.plannerModel)
            assertEquals(DecisionProfile.DEFAULT_HEDGE, profile.defaultHedge)
            assertEquals(DecisionProfile.DEFAULT_BUDGET_MILLIS, profile.budgetMillis)
            assertEquals(SlowRoutePolicy.DEFAULT, profile.slowRoutePolicy)
            assertTrue(profile.supportsStructuredOutput)
            assertNull(profile.measuredWithinBudgetRate)
            assertNull(profile.measuredEvidenceRun)
            assertNull(profile.extractionModel)
        }
    }

    @Test fun reasoningControlSupportsFixedOptionsCustomRulesAndNone() {
        val fixed = PlannerReasoningControl.FixedOptions(buildJsonObject { put("thinking_budget_tokens", 0) })
        assertEquals("0", fixed.optionsFor("claude-haiku-4-5")["thinking_budget_tokens"]?.jsonPrimitive?.content)

        val custom = PlannerReasoningControl.ReasoningEffort(
            rules = listOf(PlannerReasoningControl.ReasoningEffort.EffortRule("^custom-fast", "none")),
            defaultEffort = "minimal",
            skipReasoningSummary = false,
        )
        assertEquals("none", custom.optionsFor("custom-fast-1")["reasoning_effort"]?.jsonPrimitive?.content)
        assertNull(custom.optionsFor("custom-fast-1")["skip_reasoning_summary"])
        assertEquals("minimal", custom.optionsFor("other-model")["reasoning_effort"]?.jsonPrimitive?.content)

        assertTrue(PlannerReasoningControl.None.optionsFor("anything").isEmpty())
    }

    @Test fun profileAndSlowRouteValidationRejectsInvalidParameters() {
        assertFailsWith<IllegalArgumentException> { DecisionProfile(defaultHedge = 0) }
        assertFailsWith<IllegalArgumentException> { DecisionProfile(modelHedges = mapOf("m" to 0)) }
        assertFailsWith<IllegalArgumentException> { DecisionProfile(budgetMillis = 0) }
        assertFailsWith<IllegalArgumentException> { DecisionProfile(measuredWithinBudgetRate = 1.5) }
        assertFailsWith<IllegalArgumentException> { DecisionProfile(measuredWithinBudgetRate = -0.1) }
        assertFailsWith<IllegalArgumentException> { SlowRoutePolicy(timeouts = 0) }
        assertFailsWith<IllegalArgumentException> { SlowRoutePolicy(timeouts = 4, window = 3) }
        assertFailsWith<IllegalArgumentException> { SlowRoutePolicy(skips = -1) }
    }
}
