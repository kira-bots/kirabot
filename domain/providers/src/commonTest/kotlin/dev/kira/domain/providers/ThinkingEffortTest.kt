package dev.kira.domain.providers

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ThinkingEffortTest {
    @Test fun modelAwareThinkingEffortMatchesExactModelCapabilities() {
        assertEquals(
            listOf("low", "high", "max"),
            ThinkingEffortSupport.supportedEffortsFor(
                Dialect.OPENAI_CHAT_COMPAT,
                "https://opencode.ai/inference/go/openai/v1",
                "deepseek-v4.1-flash",
            ),
        )
        assertEquals(
            listOf("none", "high"),
            ThinkingEffortSupport.supportedEffortsFor(
                Dialect.OPENAI_CHAT_COMPAT,
                "https://opencode.ai/inference/go/openai/v1",
                "hy4-flash",
            ),
        )
        assertEquals(
            listOf("minimal", "low", "medium", "high"),
            ThinkingEffortSupport.supportedEffortsFor(
                Dialect.GEMINI,
                "https://generativelanguage.googleapis.com",
                "gemini-3.8-flash",
            ),
        )
        assertEquals(
            listOf("low", "medium", "high"),
            ThinkingEffortSupport.supportedEffortsFor(
                Dialect.GEMINI,
                "https://generativelanguage.googleapis.com",
                "gemini-4-hydrogen",
            ),
        )
        assertEquals(
            listOf("none", "low", "medium", "high"),
            ThinkingEffortSupport.supportedEffortsFor(
                Dialect.OPENAI_RESPONSES,
                "https://api.openai.com/v1",
                "gpt-5.4-mini",
            ),
        )
        assertTrue(
            ThinkingEffortSupport.supportedEffortsFor(
                Dialect.OPENAI_RESPONSES,
                "https://api.openai.com/v1",
                "gpt-4o-mini",
            ).isEmpty(),
            "non-thinking models must return an empty effort list so UI hides the selector",
        )
    }

    @Test fun discoveredCapabilitiesOverrideHeuristicsAndCoercePreservesClosestLevel() {
        val caps = CapabilitySet(
            reasoningEfforts = listOf("low", "max", "high"),
        )
        assertEquals(
            listOf("low", "high", "max"),
            ThinkingEffortSupport.supportedEffortsFor(
                Dialect.OPENAI_CHAT_COMPAT,
                "https://opencode.ai/inference/go/openai/v1",
                "custom-model",
                caps,
            ),
        )
        assertEquals("max", ThinkingEffortSupport.coerceEffort("max", listOf("low", "high", "max")))
        assertEquals("low", ThinkingEffortSupport.coerceEffort("medium", listOf("low", "high", "max")))
        assertEquals("high", ThinkingEffortSupport.coerceEffort("xhigh", listOf("low", "high")))
        assertEquals("none", ThinkingEffortSupport.coerceEffort("minimal", listOf("none", "high")))
        assertNull(ThinkingEffortSupport.coerceEffort("high", emptyList()))
    }
}
