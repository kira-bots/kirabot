package dev.kira.testing.fixtures

import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.model.MessageRole
import dev.kira.core.model.Outcome
import dev.kira.core.model.ProviderAccountId
import dev.kira.core.model.RouteId
import dev.kira.security.net.AllowedDestination
import dev.kira.security.net.DestinationPolicy
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.InMemoryEgressLog
import dev.kira.security.net.Origin
import dev.kira.security.secrets.SecretRef
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.orchestrator.ContextPlanner
import dev.kira.domain.providers.AccountRepository
import dev.kira.domain.providers.AuthKind
import dev.kira.domain.providers.CatalogService
import dev.kira.domain.providers.DialectRegistry
import dev.kira.domain.providers.ModelPickerService
import dev.kira.domain.providers.ModelSelection
import dev.kira.domain.providers.ModelSelectionStore
import dev.kira.domain.providers.ProviderFamily
import dev.kira.domain.providers.RouteRepository
import dev.kira.domain.providers.RouteSelector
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
import dev.kira.domain.providers.OpenAiResponsesAdapter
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
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.fail

/**
 * Opt-in live smoke test against the real OpenAI Responses API.
 *
 * It runs only when `KIRA_LIVE_OPENAI_KEY` is set, which only the dispatch-only `live-openai.yml` workflow does.
 * In every other run (PR, push, local) it returns at once and makes no network call.
 *
 * To keep spend tiny it makes two free `/models` calls and four short generations on a cheap model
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

                    // 4. The app's real context-planner request (Issues #19 & #34).
                    val plan = adapter.stream(
                        ContextPlanner.buildRequest(
                            route = route,
                            account = account,
                            userMessage = "What did I tell you about my sister's birthday last week?",
                            capabilitiesReasoning = reasoning,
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

                    // 5. The in-chat model picker against the live account (Issue #40): discovery lists the model,
                    // a manual choice persists in the encrypted store, the selector resolves exactly that route
                    // (not the Auto route) and a real request is answered by it. Disabling it fails, never reroutes.
                    pickerProbe(key, broker, model, report, failures, probeOptions, textCap)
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

    private suspend fun pickerProbe(
        key: String,
        broker: EgressBroker,
        model: String,
        report: StringBuilder,
        failures: MutableList<String>,
        probeOptions: JsonObject,
        textCap: Int,
    ) {
        report.append("### 5. In-chat model picker (manual choice, live)\n\n")
        val dir = Files.createTempDirectory("kira-live-picker").toFile()
        val secrets = InMemorySecretStore()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "0.1.0-live")
        fun fail5(why: String) {
            failures += "picker: $why"
            report.append("- FAILED: $why\n")
        }
        try {
            val store = (opener.open() as? StoreOpenResult.Opened)?.store ?: return fail5("encrypted store did not open")
            val adapter = OpenAiResponsesAdapter(broker, CredentialResolver(secrets))
            val accounts = AccountRepository(store, secrets)
            val routes = RouteRepository(store)
            val catalog = CatalogService(pinnedPublicKey = null)
            val selector = RouteSelector(accounts, routes, catalog)
            val picker = ModelPickerService(accounts, routes, catalog, selector, DialectRegistry(listOf(adapter)))
            val account = (accounts.addAccount("OpenAI", Dialect.OPENAI_RESPONSES, AuthKind.API_KEY, "https://api.openai.com/v1", key) as? Outcome.Success)?.value
                ?: return fail5("account was not added")
            // An Auto (MAIN) route on another model, so a silent fallback would be visible.
            val autoModel = if (model == "gpt-4o-mini") "gpt-4.1-nano" else "gpt-4o-mini"
            val autoRoute = (routes.addRoute(account.id, autoModel, autoModel, ModelRole.MAIN) as? Outcome.Success)?.value
                ?: return fail5("auto route was not added")

            val discovered = picker.refreshDiscovery(ProviderFamily.OPENAI)[account.id]
            val count = (discovered as? Outcome.Success)?.value
            report.append("- Discovery: ${count?.let { "$it chat models listed" } ?: "FAILED"}\n")
            if (count == null || count == 0) return fail5("discovery listed no models")
            val section = picker.sections().single { it.family == ProviderFamily.OPENAI }
            val listed = section.models.firstOrNull { it.modelId == model } ?: return fail5("$model not in the OpenAI section")
            report.append("- Picker row: `${listed.modelId}`, source ${listed.source}, availability ${listed.availability}, price tier ${listed.priceTier}\n")
            val routeId = (picker.ensureRoute(listed) as? Outcome.Success)?.value ?: return fail5("ensureRoute failed")
            val selections = ModelSelectionStore(store)
            selections.set("live-chat", ModelSelection.Manual(routeId))
            store.close()

            // Reopen the encrypted store: the manual choice must survive a restart.
            val reopened = (opener.open() as? StoreOpenResult.Opened)?.store ?: return fail5("store did not reopen")
            try {
                val accounts2 = AccountRepository(reopened, secrets)
                val routes2 = RouteRepository(reopened)
                val selector2 = RouteSelector(accounts2, routes2, catalog)
                val picker2 = ModelPickerService(accounts2, routes2, catalog, selector2, DialectRegistry(listOf(adapter)))
                val persisted = ModelSelectionStore(reopened).forChat("live-chat")
                report.append("- Selection after reopening the store: `$persisted`\n")
                if (persisted != ModelSelection.Manual(routeId)) return fail5("manual selection did not persist")
                val autoPick = picker2.autoPick(null)?.route?.route?.modelId
                report.append("- Auto would pick: `$autoPick`\n")
                if (autoPick != autoModel) fail5("auto pick was $autoPick, expected $autoModel")
                val resolved = (selector2.select(ModelRole.MAIN, explicitRouteId = routeId) as? Outcome.Success)?.value
                    ?: return fail5("selector did not resolve the manual route")
                report.append("- Selector resolved manual choice to: `${resolved.route.modelId}`\n")
                if (resolved.route.modelId != model) return fail5("selector resolved ${resolved.route.modelId}, expected $model")
                val answer = adapter.stream(
                    InferenceRequest(
                        route = resolved.route,
                        account = resolved.account,
                        systemPrompt = "You are a test probe. Follow the instruction exactly.",
                        messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("Reply with exactly the single word: picked")))),
                        maxOutputTokens = textCap,
                        temperature = 0.0,
                        options = probeOptions,
                    ),
                ).toList()
                report.section("5a. Request through the manual route", answer)
                val out = answer.filterIsInstance<InferenceEvent.TextDelta>().joinToString("") { it.text }
                if (answer.any { it is InferenceEvent.Failed } || out.isBlank()) fail5("manual route returned no text")

                routes2.setEnabled(routeId, false)
                val strict = selector2.select(ModelRole.MAIN, explicitRouteId = routeId)
                val strictOk = strict is Outcome.Failure && RouteSelector.isSelectedRouteUnavailable(strict.error)
                report.append("- Manual route disabled: ${if (strictOk) "selector refused (`selected_route_unavailable`), no fallback to `$autoModel`" else "UNEXPECTED `$strict`"}\n\n")
                if (!strictOk) fail5("disabled manual route was not refused")
            } finally {
                reopened.close()
            }
        } finally {
            dir.deleteRecursively()
        }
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
