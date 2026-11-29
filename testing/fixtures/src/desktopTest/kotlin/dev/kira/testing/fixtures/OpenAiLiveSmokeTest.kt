package dev.kira.testing.fixtures

import dev.kira.core.model.MessageRole
import dev.kira.core.model.Outcome
import dev.kira.core.model.ProviderAccountId
import dev.kira.core.model.RouteId
import dev.kira.core.net.AllowedDestination
import dev.kira.core.net.DestinationPolicy
import dev.kira.core.net.EgressBroker
import dev.kira.core.net.EgressPurpose
import dev.kira.core.net.InMemoryEgressLog
import dev.kira.core.net.Origin
import dev.kira.core.secrets.SecretRef
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.orchestrator.ContextPlanner
import dev.kira.domain.providers.AuthKind
import dev.kira.domain.providers.CredentialResolver
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.InferenceEvent
import dev.kira.domain.providers.InferenceMessage
import dev.kira.domain.providers.InferencePart
import dev.kira.domain.providers.InferenceRequest
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.ProviderAccount
import dev.kira.domain.providers.ProviderRoute
import dev.kira.domain.providers.ResponseSchema
import dev.kira.domain.providers.StopReason
import dev.kira.domain.providers.ToolChoice
import dev.kira.domain.providers.ToolDefinition
import dev.kira.providers.openai.OpenAiResponsesAdapter
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import kotlin.test.Test
import kotlin.test.fail

/**
 * Opt-in live smoke test against the real OpenAI Responses API.
 *
 * It runs only when `KIRA_LIVE_OPENAI_KEY` is set, which only the dispatch-only `live-openai.yml` workflow does.
 * In every other run (PR, push, local) it returns at once and makes no network call.
 *
 * To keep spend tiny it makes one free `/models` call and three short generations on a cheap model
 * (`KIRA_LIVE_OPENAI_MODEL`, default `gpt-4.1-nano`) with small `max_output_tokens`. It never prints the key.
 * It writes a Markdown report (model output, stop reasons, token usage) to `KIRA_LIVE_REPORT` when that is set.
 */
class OpenAiLiveSmokeTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test fun liveOpenAiSmoke() {
        val key = System.getenv("KIRA_LIVE_OPENAI_KEY")?.trim().orEmpty()
        if (key.isEmpty()) return
        val requested = System.getenv("KIRA_LIVE_OPENAI_MODEL")?.trim().takeUnless { it.isNullOrEmpty() } ?: "gpt-4.1-nano"
        val report = StringBuilder("## OpenAI live smoke\n\n- Requested model: `$requested`\n\n")
        val failures = mutableListOf<String>()

        runBlocking {
            withTimeout(180_000) {
                val secrets = InMemorySecretStore().apply { put(SecretRef.provider("live-openai"), key.encodeToByteArray()) }
                val policy = DestinationPolicy(
                    listOf(AllowedDestination(Origin("https", "api.openai.com", 443), setOf(EgressPurpose.PROVIDER), label = "OpenAI")),
                )
                val broker = EgressBroker(policy, InMemoryEgressLog())
                try {
                    val adapter = OpenAiResponsesAdapter(broker, CredentialResolver(secrets))
                    val account = ProviderAccount(
                        id = ProviderAccountId("live-openai"),
                        label = "OpenAI (live smoke)",
                        dialect = Dialect.OPENAI_RESPONSES,
                        authKind = AuthKind.API_KEY,
                        baseUrl = "https://api.openai.com/v1",
                        allowCleartext = false,
                        secretRef = SecretRef.provider("live-openai"),
                        extraHeaders = emptyMap(),
                        enabled = true,
                        validatedAt = null,
                        createdAt = 1L,
                        updatedAt = 1L,
                    )
                    fun userText(text: String) = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text(text))))

                    // 1. Key check through the app's adapter (free call). If the requested model is not available to
                    // this key, fall back to the cheapest-looking listed model (a "nano", then a "mini" text model).
                    var model = requested
                    when (val models = adapter.listModels(account)) {
                        is Outcome.Failure -> failures += "listModels failed: ${models.error::class.simpleName}".also {
                            report.append("### 1. List models\n\nFAILED: `${models.error::class.simpleName}`\n\n")
                        }
                        is Outcome.Success -> {
                            val ids = models.value.map { it.id }
                            val textOnly = ids.filterNot { id -> NON_TEXT.any { it in id } }
                            val cheap = textOnly.filter { "nano" in it }.sortedBy { it.length } +
                                textOnly.filter { "mini" in it }.sortedBy { it.length }
                            if (requested !in ids) cheap.firstOrNull()?.let { model = it }
                            report.append(
                                "### 1. List models\n\nOK: ${ids.size} models. Requested model listed: ${requested in ids}. " +
                                    "Cheap candidates: ${cheap.take(12).joinToString { "`$it`" }}\n\n- Model used: `$model`\n\n",
                            )
                        }
                    }
                    val route = ProviderRoute(
                        id = RouteId("live-route"),
                        accountId = account.id,
                        modelId = model,
                        displayName = model,
                        role = ModelRole.FAST,
                        priority = 0,
                        enabled = true,
                        createdAt = 1L,
                        updatedAt = 1L,
                    )
                    // Reasoning models spend output tokens on thinking first; give the text and tool probes room and
                    // low effort. The planner probe below keeps the app's own settings on purpose.
                    val reasoning = model.startsWith("gpt-5") || model.startsWith("o")
                    val probeOptions = if (reasoning) buildJsonObject { put("reasoning_effort", "low") } else JsonObject(emptyMap())
                    val textCap = if (reasoning) 400 else 16
                    val toolCap = if (reasoning) 400 else 64

                    // 2. Plain streamed text.
                    val text = adapter.stream(
                        InferenceRequest(
                            route = route,
                            account = account,
                            systemPrompt = "You are a test probe. Follow the instruction exactly.",
                            messages = userText("Reply with exactly the single word: pong"),
                            maxOutputTokens = textCap,
                            temperature = 0.0,
                            options = probeOptions,
                        ),
                    ).toList()
                    report.section("2. Streamed text", text)
                    val textOut = text.filterIsInstance<InferenceEvent.TextDelta>().joinToString("") { it.text }
                    if (text.any { it is InferenceEvent.Failed } || textOut.isBlank()) failures += "streamed text returned no text"
                    if (text.filterIsInstance<InferenceEvent.Usage>().none { it.usage.inputTokens > 0 }) failures += "streamed text reported no usage"

                    // 3. Strict function tool call, as the orchestrator sends tools.
                    val toolSchema = buildJsonObject {
                        put("type", "object")
                        put("additionalProperties", false)
                        put("properties", buildJsonObject { put("city", buildJsonObject { put("type", "string") }) })
                        put("required", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("city")) })
                    }
                    val tool = adapter.stream(
                        InferenceRequest(
                            route = route,
                            account = account,
                            messages = userText("What is the weather in Cairo? Use the tool."),
                            tools = listOf(ToolDefinition("get_weather", "Get the current weather for a city.", toolSchema, strict = true)),
                            toolChoice = ToolChoice.Required,
                            maxOutputTokens = toolCap,
                            temperature = 0.0,
                            options = probeOptions,
                        ),
                    ).toList()
                    report.section("3. Strict tool call", tool)
                    val start = tool.filterIsInstance<InferenceEvent.ToolCallStart>().firstOrNull()
                    if (start?.name != "get_weather") {
                        failures += "tool call: expected get_weather, got ${start?.name}"
                    } else {
                        val args = tool.filterIsInstance<InferenceEvent.ToolCallArgsDelta>()
                            .filter { it.callId == start.callId }.joinToString("") { it.argsDelta }
                        val city = runCatching { json.parseToJsonElement(args).jsonObject["city"]?.jsonPrimitive?.content }.getOrNull()
                        if (city.isNullOrBlank()) failures += "tool call arguments did not parse to {city}"
                        if (tool.filterIsInstance<InferenceEvent.Completed>().lastOrNull()?.stopReason != StopReason.TOOL_USE) {
                            failures += "tool call stop reason was not TOOL_USE"
                        }
                    }

                    // 4. The app's real context-planner schema (Issue #19), with the planner's own limits
                    // (ContextPlanner: 300 output tokens, temperature 0 unless the route is a reasoning model).
                    val plan = adapter.stream(
                        InferenceRequest(
                            route = route,
                            account = account,
                            systemPrompt = "Decide what context is needed to answer the user message. Return JSON matching the schema only.",
                            messages = userText("What did I tell you about my sister's birthday last week?"),
                            maxOutputTokens = 300,
                            temperature = if (reasoning) null else 0.0,
                            responseSchema = ResponseSchema(name = "retrieval_plan", schema = ContextPlanner.PLANNER_SCHEMA, strict = true),
                        ),
                    ).toList()
                    report.section("4. Planner structured output", plan)
                    val planOut = plan.filterIsInstance<InferenceEvent.TextDelta>().joinToString("") { it.text }
                    val planObj = runCatching { json.parseToJsonElement(planOut.trim()) as JsonObject }.getOrNull()
                    val expected = ContextPlanner.PLANNER_SCHEMA["properties"]!!.jsonObject.keys
                    if (planObj == null) {
                        failures += "planner output was not a JSON object"
                    } else if (!planObj.keys.containsAll(expected)) {
                        failures += "planner output missing keys: ${expected - planObj.keys}"
                    }
                } finally {
                    broker.close()
                }
            }
        }

        report.append(if (failures.isEmpty()) "**Result: all checks passed.**\n" else "**Result: FAILED**\n\n${failures.joinToString("\n") { "- $it" }}\n")
        System.getenv("KIRA_LIVE_REPORT")?.takeIf { it.isNotBlank() }?.let { File(it).apply { parentFile?.mkdirs() }.writeText(report.toString()) }
        println(report)
        if (failures.isNotEmpty()) fail(failures.joinToString("; "))
    }

    private companion object {
        val NON_TEXT = listOf("audio", "realtime", "tts", "transcribe", "search", "image", "embedding", "moderation", "codex", "computer")
    }

    /** Provider error bodies can echo a masked key prefix; strip anything key-shaped before it reaches a log. */
    private fun redact(text: String): String = Regex("sk-[A-Za-z0-9_*\\-]+").replace(text, "sk-[redacted]")

    private fun StringBuilder.section(title: String, events: List<InferenceEvent>) {
        append("### $title\n\n")
        val text = events.filterIsInstance<InferenceEvent.TextDelta>().joinToString("") { it.text }
        if (text.isNotEmpty()) append("- Output: `${text.take(400).replace("`", "'").replace("\n", " ")}`\n")
        events.filterIsInstance<InferenceEvent.ToolCallStart>().forEach { append("- Tool call: `${it.name}`\n") }
        events.filterIsInstance<InferenceEvent.Usage>().forEach {
            append("- Usage: input ${it.usage.inputTokens}, cached ${it.usage.cachedInputTokens}, output ${it.usage.outputTokens}\n")
        }
        events.filterIsInstance<InferenceEvent.Completed>().forEach { append("- Stop reason: ${it.stopReason}\n") }
        events.filterIsInstance<InferenceEvent.Failed>().forEach { append("- FAILED: `${it.error::class.simpleName}`: ${redact(it.error.toString()).take(300)}\n") }
        append("\n")
    }
}
