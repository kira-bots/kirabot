package dev.kira.domain.orchestrator

import dev.kira.core.model.ProviderAccountId
import dev.kira.core.model.RouteId
import dev.kira.security.secrets.SecretRef
import dev.kira.domain.providers.AuthKind
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.ProviderAccount
import dev.kira.domain.providers.ProviderRoute
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The T1 planner's request per provider: thinking is kept to a minimum on every reasoning Fast route (AT-ORCH-06). */
class PlannerRequestTest {
    private fun account(dialect: Dialect) = ProviderAccount(
        id = ProviderAccountId("acc-${dialect.wire}"),
        label = dialect.wire,
        dialect = dialect,
        authKind = AuthKind.API_KEY,
        baseUrl = "https://example.invalid",
        allowCleartext = false,
        secretRef = SecretRef.provider("k"),
        extraHeaders = emptyMap(),
        enabled = true,
        validatedAt = null,
        createdAt = 1L,
        updatedAt = 1L,
    )

    private fun route(account: ProviderAccount, model: String) = ProviderRoute(
        id = RouteId("r-$model"),
        accountId = account.id,
        modelId = model,
        displayName = model,
        role = ModelRole.FAST,
        priority = 0,
        enabled = true,
        createdAt = 1L,
        updatedAt = 1L,
    )

    @Test fun aReasoningGeminiPlannerAsksForMinimalThinkingAndNoOpenAiOptions() {
        val gemini = account(Dialect.GEMINI)
        val req = ContextPlanner.buildRequest(route(gemini, "gemini-3.5-flash-lite"), gemini, "what is my diet?", capabilitiesReasoning = true)
        assertEquals("minimal", req.options[ContextPlanner.GEMINI_THINKING_LEVEL_OPTION]?.jsonPrimitive?.content)
        assertNull(req.options["reasoning_effort"])
        assertEquals(ContextPlanner.REASONING_PLANNER_MAX_TOKENS, req.maxOutputTokens)
        assertTrue(req.tools.isEmpty())
    }

    @Test fun aNonReasoningGeminiPlannerSendsNoThinkingOptions() {
        val gemini = account(Dialect.GEMINI)
        val req = ContextPlanner.buildRequest(route(gemini, "gemini-flash-plain"), gemini, "what is my diet?", capabilitiesReasoning = false)
        assertTrue(req.options.isEmpty())
        assertEquals(ContextPlanner.STANDARD_PLANNER_MAX_TOKENS, req.maxOutputTokens)
        assertEquals(0.0, req.temperature)
    }

    @Test fun openAiReasoningPlannersKeepTheirEffortOptions() {
        val openai = account(Dialect.OPENAI_RESPONSES)
        val req = ContextPlanner.buildRequest(route(openai, "gpt-5-nano"), openai, "what is my diet?")
        assertEquals("minimal", req.options["reasoning_effort"]?.jsonPrimitive?.content)
        assertNull(req.options[ContextPlanner.GEMINI_THINKING_LEVEL_OPTION])
    }
}
