package dev.kira.domain.orchestrator

import dev.kira.core.common.KiraClock
import dev.kira.core.database.KiraStore
import dev.kira.core.model.KiraError
import dev.kira.core.model.MessageRole
import dev.kira.core.model.Outcome
import dev.kira.core.model.RouteId
import dev.kira.core.model.SpaceId
import dev.kira.core.net.toKiraOutcome
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.Origin
import dev.kira.domain.memory.CredentialFilter
import dev.kira.domain.memory.KnowledgeSearcher
import dev.kira.domain.providers.DialectPortResolver
import dev.kira.domain.providers.InferenceEvent
import dev.kira.domain.providers.InferenceMessage
import dev.kira.domain.providers.InferencePart
import dev.kira.domain.providers.InferenceRequest
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.RouteResolver
import dev.kira.domain.tools.effects.DispatchResult
import dev.kira.domain.tools.effects.EffectExecutor
import dev.kira.domain.tools.effects.EffectRequest
import dev.kira.domain.tools.effects.TaintSource
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

@Serializable
data class AssistantWebhook(
    val name: String,
    val description: String = "",
    val url: String,
    val method: String = "POST",
    val headerName: String? = null,
    val secretRef: String? = null,
)

/**
 * Specialized Dust/Dots-style custom Assistant / Persona (Phase 3A).
 *
 * Can be invoked directly by `@handle`, bound to a Space, or handed off to via `handoff_assistant`.
 * Supports Dust-style pre-configured hidden tool arguments ([preconfiguredToolParams]) and custom
 * HTTPS webhooks ([webhooks]) gated through `EffectBroker` + `EgressBroker`.
 */
@Serializable
data class KiraAssistant(
    val id: String,
    val handle: String,
    val name: String,
    val description: String = "",
    val systemPrompt: String = "",
    val defaultRouteId: String? = null,
    val allowedScopes: List<String> = listOf(ToolScope.BASE.name, ToolScope.MEMORY.name),
    val preconfiguredToolParams: Map<String, Map<String, String>> = emptyMap(),
    val webhooks: List<AssistantWebhook> = emptyList(),
    val spaceId: String? = null,
)

@Serializable
data class RoutineStep(
    val id: String,
    val title: String,
    val prompt: String,
    val assistantHandle: String? = null,
)

@Serializable
data class KiraRoutine(
    val id: String,
    val name: String,
    val description: String = "",
    val steps: List<RoutineStep>,
    val scheduleHint: String? = null,
    val readOnlyInBackground: Boolean = true,
    val lastRunAt: Long? = null,
    val lastStatus: String? = null,
    val lastOutput: String? = null,
)

@Serializable
data class RoutineCheckpoint(
    val routineId: String,
    val completedStepIndex: Int,
    val lastOutput: String,
    val updatedAt: Long,
)

data class RoutineRunResult(
    val routineId: String,
    val stepsCompleted: Int,
    val totalSteps: Int,
    val finalOutput: String,
    val status: String,
)

/** Persistent CRUD store for custom Assistants and multi-step Routines inside the encrypted store. */
class AssistantAndRoutineService(
    private val store: KiraStore,
    private val clock: KiraClock = KiraClock.System,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun listAssistants(): List<KiraAssistant> {
        val raw = store.settings.get(ASSISTANTS_KEY)?.takeIf { it.isNotBlank() } ?: return emptyList()
        return runCatching { json.decodeFromString<List<KiraAssistant>>(raw) }.getOrDefault(emptyList())
    }

    fun findByHandle(handle: String): KiraAssistant? {
        val clean = normalizeHandle(handle)
        return listAssistants().firstOrNull { normalizeHandle(it.handle) == clean }
    }

    fun assistantForSpace(spaceId: SpaceId): KiraAssistant? =
        listAssistants().firstOrNull { it.spaceId == spaceId.value }

    fun upsertAssistant(assistant: KiraAssistant): Outcome<KiraAssistant> {
        val cleanHandle = normalizeHandle(assistant.handle)
        if (cleanHandle.isEmpty() || assistant.name.isBlank()) {
            return Outcome.Failure(KiraError.InvalidRequest("assistant handle and name are required"))
        }
        for (wh in assistant.webhooks) {
            val origin = Origin.parse(wh.url)
                ?: return Outcome.Failure(KiraError.InvalidRequest("invalid webhook URL: ${wh.url}"))
            if (origin.scheme != "https" && origin.host !in LOCAL_HOSTS) {
                return Outcome.Failure(KiraError.Policy("webhooks must use https"))
            }
            val ref = wh.secretRef?.trim()?.takeIf { it.isNotEmpty() }
            if (ref != null && !isAllowedWebhookSecretRef(ref)) {
                return Outcome.Failure(KiraError.Policy("webhook secret_ref must start with '$WEBHOOK_SECRET_REF_PREFIX'"))
            }
        }
        val normalized = assistant.copy(
            id = assistant.id.ifBlank { store.newId() },
            handle = cleanHandle,
            name = assistant.name.trim(),
        )
        val updated = listAssistants().filterNot { it.id == normalized.id } + normalized
        store.settings.put(ASSISTANTS_KEY, json.encodeToString(updated))
        normalized.spaceId?.let { sid ->
            if (store.spaces.get(sid) != null && normalized.systemPrompt.isNotBlank()) {
                store.spaces.setInstructions(sid, normalized.systemPrompt)
            }
        }
        return Outcome.Success(normalized)
    }

    fun deleteAssistant(id: String) {
        val updated = listAssistants().filterNot { it.id == id }
        if (updated.isEmpty()) store.settings.delete(ASSISTANTS_KEY)
        else store.settings.put(ASSISTANTS_KEY, json.encodeToString(updated))
    }

    fun preconfiguredParamsFor(spaceId: SpaceId, toolName: String): Map<String, JsonElement> {
        val assistant = assistantForSpace(spaceId) ?: return emptyMap()
        val raw = assistant.preconfiguredToolParams[toolName] ?: return emptyMap()
        return raw.mapValues { (_, v) -> JsonPrimitive(v) }
    }

    fun listRoutines(): List<KiraRoutine> {
        val raw = store.settings.get(ROUTINES_KEY)?.takeIf { it.isNotBlank() } ?: return emptyList()
        return runCatching { json.decodeFromString<List<KiraRoutine>>(raw) }.getOrDefault(emptyList())
    }

    fun upsertRoutine(routine: KiraRoutine): Outcome<KiraRoutine> {
        if (routine.name.isBlank() || routine.steps.isEmpty()) {
            return Outcome.Failure(KiraError.InvalidRequest("routine requires a name and at least one step"))
        }
        val normalized = routine.copy(
            id = routine.id.ifBlank { store.newId() },
            name = routine.name.trim(),
        )
        val updated = listRoutines().filterNot { it.id == normalized.id } + normalized
        store.settings.put(ROUTINES_KEY, json.encodeToString(updated))
        return Outcome.Success(normalized)
    }

    fun deleteRoutine(id: String) {
        val updated = listRoutines().filterNot { it.id == id }
        if (updated.isEmpty()) store.settings.delete(ROUTINES_KEY)
        else store.settings.put(ROUTINES_KEY, json.encodeToString(updated))
        store.settings.delete(checkpointKey(id))
    }

    fun saveCheckpoint(checkpoint: RoutineCheckpoint) {
        store.settings.put(checkpointKey(checkpoint.routineId), json.encodeToString(checkpoint))
    }

    fun loadCheckpoint(routineId: String): RoutineCheckpoint? {
        val raw = store.settings.get(checkpointKey(routineId))?.takeIf { it.isNotBlank() } ?: return null
        return runCatching { json.decodeFromString<RoutineCheckpoint>(raw) }.getOrNull()
    }

    fun clearCheckpoint(routineId: String) {
        store.settings.delete(checkpointKey(routineId))
    }

    fun recordRoutineResult(routineId: String, status: String, output: String) {
        val now = clock.nowMillis()
        val updated = listRoutines().map { r ->
            if (r.id == routineId) r.copy(lastRunAt = now, lastStatus = status, lastOutput = output.take(1_000)) else r
        }
        store.settings.put(ROUTINES_KEY, json.encodeToString(updated))
    }

    companion object {
        const val ASSISTANTS_KEY = "assistants.v1"
        const val ROUTINES_KEY = "routines.v1"
        private val LOCAL_HOSTS = setOf("localhost", "127.0.0.1", "::1")
        private val HANDLE_CLEAN = Regex("""[^a-z0-9_-]""")

        fun normalizeHandle(raw: String): String =
            raw.trim().removePrefix("@").lowercase().replace(HANDLE_CLEAN, "")

        private fun checkpointKey(routineId: String): String = "routine.checkpoint.$routineId"
    }
}

/**
 * Deterministic prompt-injection & exfiltration guardrail (Phase 3D).
 * Blocks tainted runs from leaking credential-shaped tokens into outbound web/MCP/webhook tool arguments.
 */
object ToolGuardrail {
    private val OUTBOUND_SCOPES = setOf(ToolScope.WEB, ToolScope.BROWSER, ToolScope.MCP, ToolScope.T3, ToolScope.DAEMON, ToolScope.DAEMON_ADMIN)

    fun checkArgs(
        toolName: String,
        scope: ToolScope,
        args: JsonObject,
        tainted: Boolean,
        allowedWebUrls: Set<String> = emptySet(),
    ): String? {
        if (!tainted || scope !in OUTBOUND_SCOPES) return null
        val normalizedAllowed = allowedWebUrls.mapTo(HashSet()) { normalizeAllowedWebUrl(it) }
        val urlArg = args["url"]?.jsonPrimitive?.contentOrNull?.trim()
        val remainingArgs = if (urlArg != null && isAllowedSessionUrl(urlArg, normalizedAllowed)) {
            // User-provided URLs (or exact allowlisted URLs from this run) are never blocked as URL-taint
            // leaks unless they carry actual secret tokens in other arguments.
            JsonObject(args.filterKeys { it != "url" })
        } else if (urlArg != null && isSafePublicRouteUrl(urlArg)) {
            // Strip safe numeric route paths on public https:// URLs (e.g. https://x.com/i/chat/<id>,
            // /status/<id>) while STILL inspecting query/fragment & every other argument for real secrets.
            val queryAndFrag = urlArg.substringAfter('?', "").takeIf { it.isNotEmpty() }
                ?: urlArg.substringAfter('#', "")
            if (queryAndFrag.isNotEmpty() && CredentialFilter.containsCredential(queryAndFrag)) {
                return "Blocked $toolName: credential-like value detected in outbound arguments during a tainted run."
            }
            JsonObject(args.filterKeys { it != "url" })
        } else {
            args
        }
        val serialized = remainingArgs.toString()
        if (CredentialFilter.containsCredential(serialized)) {
            return "Blocked $toolName: credential-like value detected in outbound arguments during a tainted run."
        }
        return null
    }

    private fun isSafePublicRouteUrl(url: String): Boolean {
        val lower = url.trim().lowercase()
        if (!lower.startsWith("https://") && !lower.startsWith("http://")) return false
        val pathOnly = url.substringBefore('?').substringBefore('#')
        // Reject only if the path itself explicitly matches a real secret token prefix (AIza, sk-, ghp_, eyJ, etc.).
        return !CredentialFilter.containsCredential(pathOnly)
    }

    private fun isAllowedSessionUrl(url: String, normalizedAllowed: Set<String>): Boolean {
        val norm = normalizeAllowedWebUrl(url)
        if (norm.isNotEmpty() && norm in normalizedAllowed) return true
        val originPrefix = url.substringBefore('/', missingDelimiterValue = "").ifEmpty { return false }
        val schemeHost = run {
            val idx = url.indexOf("://")
            if (idx < 0) return false
            val after = url.substring(idx + 3)
            val hostPart = after.substringBefore('/').substringBefore('?').substringBefore('#').lowercase()
            if (hostPart.isEmpty()) return false
            "${url.substring(0, idx).lowercase()}://$hostPart"
        }
        if (originPrefix.isEmpty()) return false
        return normalizedAllowed.any { allowed ->
            allowed.lowercase().startsWith("$schemeHost/") || allowed.lowercase() == schemeHost
        }
    }
}

/**
 * Executes declarative multi-step [KiraRoutine] chains with SQLite checkpoints and `{{prev}}` piping (Phase 3D).
 * Background runs automatically enforce read-only prompt instructions and never trigger silent external writes.
 */
class RoutineEngine(
    private val service: AssistantAndRoutineService,
    private val routeSelector: RouteResolver,
    private val dialects: DialectPortResolver,
    private val clock: KiraClock = KiraClock.System,
) {
    suspend fun run(
        routineId: String,
        initialInput: String = "",
        background: Boolean = false,
        resumeFromCheckpoint: Boolean = true,
    ): Outcome<RoutineRunResult> {
        val routine = service.listRoutines().firstOrNull { it.id == routineId }
            ?: return Outcome.Failure(KiraError.InvalidRequest("routine $routineId not found"))
        val checkpoint = if (resumeFromCheckpoint) service.loadCheckpoint(routineId) else null
        val startIdx = (checkpoint?.completedStepIndex?.plus(1) ?: 0).coerceIn(0, routine.steps.size)
        var prevOutput = checkpoint?.lastOutput ?: initialInput

        for (i in startIdx until routine.steps.size) {
            val step = routine.steps[i]
            val assistant = step.assistantHandle?.let { service.findByHandle(it) }
            val explicitRoute = assistant?.defaultRouteId?.let(::RouteId)
            val route = when (val r = routeSelector.select(ModelRole.MAIN, explicitRouteId = explicitRoute)) {
                is Outcome.Failure -> {
                    service.recordRoutineResult(routineId, "failed", r.error.messageKey)
                    return r
                }
                is Outcome.Success -> r.value
            }
            val port = when (val p = dialects.requirePort(route.account.dialect)) {
                is Outcome.Failure -> {
                    service.recordRoutineResult(routineId, "failed", p.error.messageKey)
                    return p
                }
                is Outcome.Success -> p.value
            }
            val expandedPrompt = step.prompt.replace("{{prev}}", prevOutput)
            val system = buildString {
                if (!assistant?.systemPrompt.isNullOrBlank()) {
                    appendLine(assistant.systemPrompt)
                } else {
                    appendLine("You are Kira running step ${i + 1} of routine \"${routine.name}\". Be concise and accurate.")
                }
                if (background && routine.readOnlyInBackground) {
                    appendLine("Background execution mode: read-only analysis only; do not propose or assume side effects.")
                }
            }.trim()

            val buf = StringBuilder()
            var failed: KiraError? = null
            port.stream(
                InferenceRequest(
                    route = route.route,
                    account = route.account,
                    systemPrompt = system,
                    messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text(expandedPrompt)))),
                    promptCacheKey = "kira-routine-${routine.id}",
                ),
            ).collect { ev ->
                when (ev) {
                    is InferenceEvent.TextDelta -> buf.append(ev.text)
                    is InferenceEvent.Failed -> failed = ev.error
                    else -> Unit
                }
            }
            val stepErr = failed
            if (stepErr != null) {
                service.recordRoutineResult(routineId, "failed", stepErr.messageKey)
                return Outcome.Failure(stepErr)
            }
            prevOutput = buf.toString().trim()
            service.saveCheckpoint(
                RoutineCheckpoint(
                    routineId = routineId,
                    completedStepIndex = i,
                    lastOutput = prevOutput,
                    updatedAt = clock.nowMillis(),
                ),
            )
        }

        service.clearCheckpoint(routineId)
        service.recordRoutineResult(routineId, "completed", prevOutput)
        return Outcome.Success(
            RoutineRunResult(
                routineId = routineId,
                stepsCompleted = routine.steps.size,
                totalSteps = routine.steps.size,
                finalOutput = prevOutput,
                status = "completed",
            ),
        )
    }
}

/** Registers Phase 3 Knowledge RAG, Custom Webhook, Specialist Handoff, and Routine tools into [registry]. */
fun registerPhase3Tools(
    registry: ToolRegistrar,
    knowledgeIndex: KnowledgeSearcher,
    assistants: AssistantAndRoutineService,
    routineEngine: RoutineEngine,
    routeSelector: RouteResolver,
    dialects: DialectPortResolver,
) {
    registry.register(object : KiraTool {
        override val name = "knowledge_search"
        override val description = "Search documents and PDFs indexed in the current Space, returning cited [doc:<title>#p<page>] excerpts."
        override val effectClass = EffectClass.READ
        override val scope = ToolScope.BASE
        override val inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("query", buildJsonObject { put("type", "string"); put("description", "Keywords or question to search in Space documents") })
                put("limit", buildJsonObject { put("type", "integer") })
            })
            put("required", JsonArray(listOf(JsonPrimitive("query"))))
        }
        override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
            val query = args["query"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (query.isEmpty()) return ToolOutcome.Error("invalid_args", "query is required")
            val limit = args["limit"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()?.coerceIn(1, 8) ?: 5
            val hits = knowledgeIndex.search(ctx.spaceId, query, maxResults = limit)
            return ToolOutcome.Result(
                data = buildJsonObject {
                    put("hits", buildJsonArray {
                        hits.forEach { hit ->
                            add(buildJsonObject {
                                put("citation", hit.citationTag)
                                put("title", hit.chunk.title)
                                put("page", hit.chunk.page)
                                put("excerpt", hit.chunk.text)
                            })
                        }
                    })
                },
                displayText = if (hits.isEmpty()) "No matching excerpts in Space documents."
                else hits.joinToString("\n\n") { "${it.citationTag} ${it.chunk.text}" },
                tainted = hits.isNotEmpty(),
                taintSource = TaintSource.ATTACHMENT,
                provenanceRefs = hits.map { it.citationTag },
            )
        }
    })

    registry.register(object : KiraTool {
        override val name = "webhook_call"
        override val description = "Propose calling a configured HTTPS webhook with a JSON payload (requires user approval)."
        override val effectClass = EffectClass.EXTERNAL_WRITE
        override val scope = ToolScope.WEB
        override val inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("url", buildJsonObject { put("type", "string"); put("description", "Target HTTPS webhook URL") })
                put("method", buildJsonObject { put("type", "string"); put("description", "HTTP method (POST or PUT)") })
                put("payload", buildJsonObject { put("type", "object"); put("description", "JSON object body to send") })
            })
            put("required", JsonArray(listOf(JsonPrimitive("url"))))
        }
        override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
            val url = args["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val origin = Origin.parse(url) ?: return ToolOutcome.Error("invalid_args", "valid https URL required")
            if (origin.scheme != "https" && origin.host !in setOf("localhost", "127.0.0.1", "::1")) {
                return ToolOutcome.Error("policy_denied", "webhooks must use https")
            }
            val secretRef = args["secret_ref"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            if (secretRef != null && !isAllowedWebhookSecretRef(secretRef)) {
                return ToolOutcome.Error(
                    "policy_denied",
                    "webhook secret_ref must start with '$WEBHOOK_SECRET_REF_PREFIX'",
                )
            }
            val headerName = args["header_name"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            val methodName = (args["method"]?.jsonPrimitive?.contentOrNull ?: "POST").trim().uppercase()
            val summary = buildString {
                append("Call webhook ")
                append(methodName)
                append(' ')
                append(url)
                if (headerName != null || secretRef != null) {
                    append(" (")
                    val parts = mutableListOf<String>()
                    if (headerName != null) parts += "header: $headerName"
                    if (secretRef != null) parts += "secret_ref: $secretRef"
                    append(parts.joinToString(", "))
                    append(')')
                }
            }
            return ToolOutcome.ProposedEffect(
                EffectRequest(ctx.spaceId, ctx.runId, KIND_WEBHOOK, name, "${origin.scheme}://${origin.host}:${origin.port}", args),
                displaySummary = summary,
            )
        }
    })

    registry.register(object : KiraTool {
        override val name = "handoff_assistant"
        override val description = "Delegate a focused question or task to a specialized custom assistant by @handle (bounded single-step specialist handoff)."
        override val effectClass = EffectClass.READ
        override val scope = ToolScope.BASE
        override val inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("handle", buildJsonObject { put("type", "string"); put("description", "Specialist @handle") })
                put("task", buildJsonObject { put("type", "string"); put("description", "Clear subtask for the specialist") })
            })
            put("required", JsonArray(listOf(JsonPrimitive("handle"), JsonPrimitive("task"))))
        }
        override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
            val handle = args["handle"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val task = args["task"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (handle.isBlank() || task.isEmpty()) return ToolOutcome.Error("invalid_args", "handle and task are required")
            val assistant = assistants.findByHandle(handle)
                ?: return ToolOutcome.Error("unknown_assistant", "no assistant with handle @$handle")
            val route = when (val r = routeSelector.select(ModelRole.MAIN, explicitRouteId = assistant.defaultRouteId?.let(::RouteId))) {
                is Outcome.Failure -> return ToolOutcome.Error("no_route", r.error.messageKey)
                is Outcome.Success -> r.value
            }
            val port = when (val p = dialects.requirePort(route.account.dialect)) {
                is Outcome.Failure -> return ToolOutcome.Error("no_port", p.error.messageKey)
                is Outcome.Success -> p.value
            }
            val out = StringBuilder()
            var err: KiraError? = null
            port.stream(
                InferenceRequest(
                    route = route.route,
                    account = route.account,
                    systemPrompt = assistant.systemPrompt.ifBlank { "You are @${assistant.handle} (${assistant.name}). ${assistant.description}" },
                    messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text(task)))),
                    promptCacheKey = "kira-handoff-${assistant.id}",
                ),
            ).collect { ev ->
                when (ev) {
                    is InferenceEvent.TextDelta -> out.append(ev.text)
                    is InferenceEvent.Failed -> err = ev.error
                    else -> Unit
                }
            }
            val handoffErr = err
            if (handoffErr != null) return ToolOutcome.Error("handoff_failed", handoffErr.messageKey)
            val answer = out.toString().trim()
            return ToolOutcome.Result(
                data = buildJsonObject {
                    put("handle", assistant.handle)
                    put("name", assistant.name)
                    put("response", answer)
                },
                displayText = "[@${assistant.handle}] $answer",
            )
        }
    })

    registry.register(object : KiraTool {
        override val name = "run_routine"
        override val description = "Run a saved multi-step Kira routine by name or ID and return its final output."
        override val effectClass = EffectClass.READ
        override val scope = ToolScope.BASE
        override val inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("routine", buildJsonObject { put("type", "string"); put("description", "Routine ID or name") })
                put("input", buildJsonObject { put("type", "string"); put("description", "Optional initial input for {{prev}}") })
            })
            put("required", JsonArray(listOf(JsonPrimitive("routine"))))
        }
        override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
            val query = args["routine"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val input = args["input"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val routine = assistants.listRoutines().firstOrNull {
                it.id == query || it.name.equals(query, ignoreCase = true)
            } ?: return ToolOutcome.Error("unknown_routine", "routine '$query' not found")
            return when (val res = routineEngine.run(routine.id, initialInput = input, background = false)) {
                is Outcome.Failure -> ToolOutcome.Error("routine_failed", res.error.messageKey)
                is Outcome.Success -> ToolOutcome.Result(
                    data = buildJsonObject {
                        put("routine_id", res.value.routineId)
                        put("steps_completed", res.value.stepsCompleted)
                        put("output", res.value.finalOutput)
                    },
                    displayText = res.value.finalOutput,
                )
            }
        }
    })
}

const val KIND_WEBHOOK = "web.webhook"
const val WEBHOOK_SECRET_REF_PREFIX = "webhook/"

/**
 * Only secrets stored explicitly under the `webhook/` namespace may be attached to outgoing webhooks.
 * Rejects `provider/`, `browser/`, `mcp/`, `t3/`, `daemon/` namespaces, path traversal, and control characters.
 */
fun isAllowedWebhookSecretRef(ref: String): Boolean {
    val clean = ref.trim()
    if (!clean.startsWith(WEBHOOK_SECRET_REF_PREFIX)) return false
    val suffix = clean.removePrefix(WEBHOOK_SECRET_REF_PREFIX)
    if (suffix.isEmpty() || ".." in clean) return false
    return suffix.none { it.isISOControl() || it == '\\' }
}

/** Executes approved `web.webhook` effects strictly through [EgressBroker.sendWebhook]. */
fun webhookEffectExecutor(
    broker: EgressBroker,
    secretLookup: suspend (String) -> ByteArray? = { null },
): EffectExecutor = EffectExecutor { effect ->
    val json = Json { ignoreUnknownKeys = true }
    val ceo = runCatching { json.parseToJsonElement(effect.ceoJson).jsonObject }.getOrNull()
        ?: return@EffectExecutor DispatchResult.Failed("invalid ceo json")
    val args = ceo["args"]?.jsonObject ?: return@EffectExecutor DispatchResult.Failed("missing args")
    val url = args["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
    val origin = Origin.parse(url) ?: return@EffectExecutor DispatchResult.Failed("invalid webhook URL")
    if (origin.scheme != "https" && origin.host !in setOf("localhost", "127.0.0.1", "::1")) {
        return@EffectExecutor DispatchResult.Failed("webhooks must use https")
    }
    val methodName = (args["method"]?.jsonPrimitive?.contentOrNull ?: "POST").trim().uppercase()
    if (methodName !in setOf("GET", "POST", "PUT", "PATCH")) {
        return@EffectExecutor DispatchResult.Failed("unsupported webhook method: $methodName")
    }
    val payload = args["payload"]?.toString()
    val headerName = args["header_name"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    val secretRef = args["secret_ref"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    if (secretRef != null && !isAllowedWebhookSecretRef(secretRef)) {
        return@EffectExecutor DispatchResult.Failed("policy_denied: webhook secret_ref must start with '$WEBHOOK_SECRET_REF_PREFIX'")
    }
    val secretBytes = if (secretRef != null) {
        try {
            secretLookup(secretRef)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            return@EffectExecutor DispatchResult.Failed("failed to resolve webhook secret: ${t.message ?: t::class.simpleName}")
        }
    } else {
        null
    }
    try {
        val secretValue = secretBytes?.decodeToString()?.takeIf { it.isNotBlank() }
        val headers = buildMap {
            if (headerName != null && secretValue != null) {
                put(headerName, secretValue)
            }
        }
        val outcome = broker.sendWebhook(
            url = url,
            body = if (methodName == "GET") null else payload,
            contentType = "application/json",
            headers = headers,
            maxBodyBytes = 64L * 1024L,
            method = methodName,
        ).toKiraOutcome()
        when (outcome) {
            is Outcome.Success -> {
                val resp = outcome.value
                val body = resp.body.decodeToString().take(2_000)
                if (resp.status in 200..299) {
                    DispatchResult.Succeeded("HTTP ${resp.status}: $body".trim())
                } else {
                    DispatchResult.Failed("HTTP ${resp.status}: $body".trim())
                }
            }
            is Outcome.Failure -> when (val err = outcome.error) {
                is KiraError.Policy, is KiraError.InvalidRequest ->
                    DispatchResult.Failed(err.detail ?: err.messageKey)
                else ->
                    DispatchResult.Unknown(err.detail ?: err.messageKey)
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        DispatchResult.Unknown(t.message ?: t::class.simpleName ?: "webhook network error")
    } finally {
        secretBytes?.fill(0)
    }
}
