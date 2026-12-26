package dev.kira.testing.fixtures

import dev.kira.core.model.ChatId
import dev.kira.core.model.MessageRole
import dev.kira.core.model.Outcome
import dev.kira.core.model.ProviderAccountId
import dev.kira.core.model.RouteId
import dev.kira.core.model.SpaceId
import dev.kira.security.net.AllowedDestination
import dev.kira.security.net.DestinationPolicy
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.InMemoryEgressLog
import dev.kira.security.net.Origin
import dev.kira.security.secrets.SecretRef
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.orchestrator.ContextPlanner
import dev.kira.domain.providers.AuthKind
import dev.kira.domain.providers.CredentialResolver
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.InferenceEvent
import dev.kira.domain.providers.InferenceMessage
import dev.kira.domain.providers.InferencePart
import dev.kira.domain.providers.InferencePort
import dev.kira.domain.providers.InferenceRequest
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.ProviderAccount
import dev.kira.domain.providers.ProviderRoute
import dev.kira.domain.providers.StopReason
import dev.kira.domain.providers.ToolChoice
import dev.kira.domain.providers.ToolDefinition
import dev.kira.domain.voice.GeminiLiveTransport
import dev.kira.domain.voice.PcmFrame
import dev.kira.domain.voice.VoiceEvent
import dev.kira.domain.voice.VoiceSessionConfig
import dev.kira.domain.providers.AnthropicMessagesAdapter
import dev.kira.domain.providers.GeminiAdapter
import dev.kira.domain.providers.OpenAiCompatAdapter
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import kotlin.test.Test
import kotlin.test.fail

/**
 * Opt-in live smoke test for Anthropic, Google Gemini and OpenRouter through Kira's own adapters (AT-PROV-01/02).
 *
 * Runs only when `KIRA_LIVE_PROVIDER` and `KIRA_LIVE_KEY` are set, which only the dispatch-only `live-openai.yml` (suites anthropic, gemini, openrouter)
 * does, one provider per job, from that provider's repository secret. Elsewhere it returns at once and makes no
 * network call. It never prints the key. Spend is a few short generations on a cheap model with small output caps.
 */
class ProviderLiveSmokeTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test fun liveProviderSmoke() {
        val provider = System.getenv("KIRA_LIVE_PROVIDER")?.trim()?.lowercase().orEmpty()
        val key = System.getenv("KIRA_LIVE_KEY")?.trim().orEmpty()
        if (provider.isEmpty() || key.isEmpty()) return
        val spec = SPECS[provider] ?: fail("unknown provider $provider (expected one of ${SPECS.keys})")
        val requested = System.getenv("KIRA_LIVE_MODEL")?.trim().takeUnless { it.isNullOrEmpty() }
        val report = StringBuilder("## ${spec.label} live smoke\n\n")
        val failures = mutableListOf<String>()

        runBlocking {
            withTimeout(240_000) {
                val secrets = InMemorySecretStore().apply {
                    put(SecretRef.provider("live"), key.encodeToByteArray())
                    put(SecretRef.provider("bogus"), "kira-ci-invalid-key".encodeToByteArray())
                }
                val origin = Origin.parse(spec.baseUrl) ?: fail("bad base URL")
                val broker = EgressBroker(
                    DestinationPolicy(listOf(AllowedDestination(origin, setOf(EgressPurpose.PROVIDER, EgressPurpose.VOICE), label = spec.label))),
                    InMemoryEgressLog(),
                )
                try {
                    val credentials = CredentialResolver(secrets)
                    val adapter: InferencePort = when (spec.dialect) {
                        Dialect.ANTHROPIC_MESSAGES -> AnthropicMessagesAdapter(broker, credentials)
                        Dialect.GEMINI -> GeminiAdapter(broker, credentials)
                        else -> OpenAiCompatAdapter(broker, credentials)
                    }
                    fun account(secret: String) = ProviderAccount(
                        id = ProviderAccountId("live-$provider-$secret"),
                        label = "${spec.label} (live smoke)",
                        dialect = spec.dialect,
                        authKind = AuthKind.API_KEY,
                        baseUrl = spec.baseUrl,
                        allowCleartext = false,
                        secretRef = SecretRef.provider(secret),
                        extraHeaders = emptyMap(),
                        enabled = true,
                        validatedAt = null,
                        createdAt = 1L,
                        updatedAt = 1L,
                    )
                    val live = account("live")

                    // 1. Model discovery through the adapter.
                    var model = requested ?: spec.defaultModel
                    when (val listed = adapter.listModels(live)) {
                        is Outcome.Failure -> failures += "listModels failed: ${listed.error::class.simpleName}".also {
                            report.append("### 1. List models\n\nFAILED: `${listed.error::class.simpleName}`\n\n")
                        }
                        is Outcome.Success -> {
                            val ids = listed.value.map { it.id }
                            if (model !in ids) spec.fallback(ids)?.let { model = it }
                            report.append("### 1. List models\n\nOK: ${ids.size} models. Model used: `$model` (requested `${requested ?: spec.defaultModel}`).\n\n")
                        }
                    }
                    val route = ProviderRoute(
                        id = RouteId("live-route"),
                        accountId = live.id,
                        modelId = model,
                        displayName = model,
                        role = ModelRole.FAST,
                        priority = 0,
                        enabled = true,
                        createdAt = 1L,
                        updatedAt = 1L,
                    )
                    fun userText(text: String) = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text(text))))

                    // 2. Streamed text.
                    val text = adapter.stream(
                        InferenceRequest(
                            route = route,
                            account = live,
                            systemPrompt = "You are a test probe. Follow the instruction exactly.",
                            messages = userText("Reply with exactly the single word: pong"),
                            maxOutputTokens = spec.textCap,
                            temperature = 0.0,
                        ),
                    ).toList()
                    val textOut = text.filterIsInstance<InferenceEvent.TextDelta>().joinToString("") { it.text }
                    report.append("### 2. Streamed text\n\n- Output: `${textOut.take(80)}`\n- Events: ${summary(text)}\n\n")
                    if (text.any { it is InferenceEvent.Failed } || textOut.isBlank()) failures += "streamed text returned no text"
                    if (text.filterIsInstance<InferenceEvent.Usage>().none { it.usage.inputTokens > 0 }) failures += "streamed text reported no usage"

                    // 3. Forced tool call, as the orchestrator sends tools (including empty-object built-in tools for Gemini).
                    val schema = buildJsonObject {
                        put("type", "object")
                        put("additionalProperties", false)
                        put("properties", buildJsonObject { put("city", buildJsonObject { put("type", "string") }) })
                        put("required", buildJsonArray { add(JsonPrimitive("city")) })
                    }
                    val smokeTools = buildList {
                        add(ToolDefinition("get_weather", "Get the current weather for a city.", schema, strict = true))
                        if (spec.dialect == Dialect.GEMINI) {
                            add(
                                ToolDefinition(
                                    name = "note_list",
                                    description = "List all saved notes in the current space.",
                                    inputSchema = buildJsonObject {
                                        put("type", "object")
                                        put("properties", JsonObject(emptyMap()))
                                    },
                                ),
                            )
                            add(
                                ToolDefinition(
                                    name = "webhook_call",
                                    description = "Call a webhook endpoint.",
                                    inputSchema = buildJsonObject {
                                        put("type", "object")
                                        put(
                                            "properties",
                                            buildJsonObject {
                                                put("url", buildJsonObject { put("type", "string") })
                                                put("payload", buildJsonObject { put("type", "object") })
                                            },
                                        )
                                        put("required", buildJsonArray { add(JsonPrimitive("url")) })
                                    },
                                ),
                            )
                        }
                    }
                    val tool = adapter.stream(
                        InferenceRequest(
                            route = route,
                            account = live,
                            messages = userText("What is the weather in Cairo? Use get_weather."),
                            tools = smokeTools,
                            toolChoice = ToolChoice.Required,
                            maxOutputTokens = spec.toolCap,
                            temperature = 0.0,
                        ),
                    ).toList()
                    val start = tool.filterIsInstance<InferenceEvent.ToolCallStart>().firstOrNull()
                    val args = start?.let { s -> tool.filterIsInstance<InferenceEvent.ToolCallArgsDelta>().filter { it.callId == s.callId }.joinToString("") { it.argsDelta } }
                    val city = runCatching { json.parseToJsonElement(args.orEmpty()).jsonObject["city"]?.jsonPrimitive?.content }.getOrNull()
                    val stop = tool.filterIsInstance<InferenceEvent.Completed>().lastOrNull()?.stopReason
                    report.append("### 3. Tool call\n\n- Tool: `${start?.name}`, arguments: `${args?.take(80)}`, stop: `$stop`\n- Events: ${summary(tool)}\n\n")
                    if (start?.name != "get_weather") failures += "tool call: expected get_weather, got ${start?.name}"
                    if (city.isNullOrBlank()) failures += "tool call arguments did not parse to {city}"
                    if (stop != StopReason.TOOL_USE) failures += "tool call stop reason was $stop, not TOOL_USE"

                    // 4. The app's real context-planner request (structured JSON output).
                    val plan = adapter.stream(
                        ContextPlanner.buildRequest(route = route, account = live, userMessage = "What did I tell you about my sister's birthday last week?", capabilitiesReasoning = false),
                    ).toList()
                    val planOut = plan.filterIsInstance<InferenceEvent.TextDelta>().joinToString("") { it.text }.trim()
                    val planObj = runCatching { json.parseToJsonElement(planOut) as JsonObject }.getOrNull()
                    val expected = ContextPlanner.PLANNER_SCHEMA["properties"]!!.jsonObject.keys
                    report.append("### 4. Planner structured output\n\n- Keys: ${planObj?.keys}\n\n")
                    if (planObj == null) failures += "planner output was not a JSON object" else if (!planObj.keys.containsAll(expected)) failures += "planner output missing ${expected - planObj.keys}"

                    // 5. A bad key is an authentication failure, never a reply (free: the provider refuses it).
                    val bogus = adapter.stream(InferenceRequest(route = route.copy(accountId = account("bogus").id), account = account("bogus"), messages = userText("hi"), maxOutputTokens = 8)).toList()
                    val failed = bogus.filterIsInstance<InferenceEvent.Failed>().firstOrNull()
                    report.append("### 5. Invalid key\n\n- Result: ${failed?.error?.let { it::class.simpleName } ?: "no failure event"}\n\n")
                    if (failed == null || bogus.any { it is InferenceEvent.TextDelta }) failures += "an invalid key did not fail cleanly"

                    // 6. Gemini Live voice WebSocket setup + audio frame + clean close (key-only, no OpenAI dependency).
                    if (spec.dialect == Dialect.GEMINI) {
                        val liveRoute = route.copy(id = RouteId("live-voice-route"), modelId = "gemini-3.8-live", displayName = "gemini-3.8-live", role = ModelRole.VOICE_LIVE)
                        val liveConfig = VoiceSessionConfig(
                            spaceId = SpaceId("smoke"),
                            chatId = ChatId("smoke"),
                            route = liveRoute,
                            account = live,
                            ephemeralSecret = key,
                            instructions = "You are a concise voice assistant.",
                            tools = smokeTools,
                        )
                        val transport = GeminiLiveTransport(broker, maxReconnectAttempts = 0)
                        val liveEvents = java.util.Collections.synchronizedList(mutableListOf<VoiceEvent>())
                        val liveJob = async {
                            withTimeoutOrNull(30_000) {
                                transport.connect(liveConfig).takeWhile { ev ->
                                    liveEvents += ev
                                    ev !is VoiceEvent.Failed && ev !is VoiceEvent.Ended
                                }.collect {}
                            }
                        }
                        withTimeoutOrNull(20_000) {
                            while (liveEvents.none { it is VoiceEvent.Connected || it is VoiceEvent.Failed || it is VoiceEvent.Ended }) delay(50)
                        }
                        val connected = liveEvents.any { it is VoiceEvent.Connected }
                        if (connected) {
                            transport.sendAudio(PcmFrame(24_000, 1, ByteArray(24_000 * 2 / 10)))
                            delay(250)
                        }
                        transport.close()
                        liveJob.await()
                        val liveFailure = liveEvents.filterIsInstance<VoiceEvent.Failed>().firstOrNull()
                        report.append("### 6. Gemini Live WebSocket (`gemini-3.8-live`)\n\n- Connected: `$connected`, failure: `${liveFailure?.error ?: "none"}`\n\n")
                        if (!connected || liveFailure != null) {
                            failures += "Gemini Live WebSocket failed: ${liveFailure?.error ?: "did not reach setupComplete"}"
                        }

                        // 7. Real chat turn on gemini-4-hydrogen with empty-schema built-in tools (matches real iPhone flow).
                        val hydrogenRoute = route.copy(id = RouteId("live-hydrogen-route"), modelId = "gemini-4-hydrogen", displayName = "Gemini 4 Hydrogen")
                        val hydrogen = adapter.stream(
                            InferenceRequest(
                                route = hydrogenRoute,
                                account = live,
                                systemPrompt = "You are Kira, a helpful assistant. Reply briefly in Arabic.",
                                messages = userText("اهلا هايدروجين، قل مرحبا"),
                                tools = smokeTools,
                                toolChoice = ToolChoice.Auto,
                                maxOutputTokens = 256,
                            ),
                        ).toList()
                        val hydrogenOut = hydrogen.filterIsInstance<InferenceEvent.TextDelta>().joinToString("") { it.text }
                        report.append("### 7. Gemini 4 Hydrogen Arabic chat with built-in tools\n\n- Output: `${hydrogenOut.take(80)}`\n- Events: ${summary(hydrogen)}\n\n")
                        if (hydrogen.any { it is InferenceEvent.Failed } || hydrogenOut.isBlank()) {
                            failures += "gemini-4-hydrogen chat with built-in tools failed: ${summary(hydrogen)}"
                        }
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

    private fun summary(events: List<InferenceEvent>): String =
        events.groupingBy { it::class.simpleName ?: "?" }.eachCount().entries.joinToString { "${it.key}×${it.value}" } +
            // The provider's own error, already redacted by ProviderHttp, so a failed check says why.
            events.filterIsInstance<InferenceEvent.Failed>().joinToString("") { " (${it.error::class.simpleName}: ${it.error.detail})" }

    private class Spec(
        val label: String,
        val dialect: Dialect,
        val baseUrl: String,
        val defaultModel: String,
        val textCap: Int = 32,
        val toolCap: Int = 128,
        val fallback: (List<String>) -> String?,
    )

    private companion object {
        val SPECS = mapOf(
            "anthropic" to Spec("Anthropic", Dialect.ANTHROPIC_MESSAGES, "https://api.anthropic.com/v1", "claude-haiku-5-5") { ids ->
                ids.filter { "haiku" in it }.maxOrNull()
            },
            "gemini" to Spec("Google Gemini", Dialect.GEMINI, "https://generativelanguage.googleapis.com", "gemini-3.5-flash-lite", textCap = 64, toolCap = 256) { ids ->
                ids.filter { "flash-lite" in it && "preview" !in it }.maxOrNull() ?: ids.filter { "flash" in it && "preview" !in it }.maxOrNull()
            },
            "openrouter" to Spec("OpenRouter", Dialect.OPENAI_CHAT_COMPAT, "https://openrouter.ai/api/v1", "openai/gpt-4o-mini") { ids ->
                ids.firstOrNull { it == "openai/gpt-4.1-nano" } ?: ids.firstOrNull { it.startsWith("openai/") && "mini" in it }
            },
        )
    }
}
