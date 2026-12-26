package dev.kira.domain.mcp

import dev.kira.core.common.KiraClock
import dev.kira.core.common.SimpleLock
import dev.kira.security.crypto.CanonicalJson
import dev.kira.security.crypto.Sha256
import dev.kira.core.database.KiraStore
import dev.kira.core.database.db.Mcp_server
import dev.kira.core.database.db.Mcp_tool
import dev.kira.core.model.EffectState
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.security.net.AllowedDestination
import dev.kira.security.net.DestinationPolicy
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.Origin
import dev.kira.security.secrets.SecretRef
import dev.kira.security.secrets.SecretStore
import dev.kira.domain.orchestrator.EffectClass
import dev.kira.domain.orchestrator.KiraTool
import dev.kira.domain.orchestrator.ToolContext
import dev.kira.domain.orchestrator.ToolOutcome
import dev.kira.domain.orchestrator.ToolDirectory
import dev.kira.domain.orchestrator.ToolScope
import dev.kira.domain.tools.effects.DispatchResult
import dev.kira.domain.tools.effects.EffectExecutor
import dev.kira.domain.tools.effects.EffectRequest
import dev.kira.domain.tools.effects.TaintSource
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlin.math.floor

enum class McpTransportKind(val wire: String) { HTTP("http"), STDIO("stdio") }
enum class McpAuthKind(val wire: String) { NONE("none"), HEADER("header"), OAUTH("oauth") }
enum class McpToolPolicyKind(val wire: String) { ALLOW("allow"), ASK("ask"), DENY("deny") }

data class McpToolSpec(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
    val annotations: JsonObject = JsonObject(emptyMap()),
) {
    /**
     * Respects explicit MCP annotations (`destructiveHint`, `readOnlyHint`) plus deterministic read-only
     * name heuristics when `readOnlyHint` is omitted, so pure read tools like `t3_thread_read` are never
     * misclassified as external writes (ADR-018).
     */
    val isWriteLike: Boolean
        get() = !isReadOnlyMcpTool(name, annotations)
}

private val MCP_READ_ONLY_SUFFIXES = listOf(
    "_read", "_get", "_list", "_search", "_status", "_inspect", "_capabilities",
    "_query", "_fetch", "_describe", "_show", "_find", "_count", "_info",
    "_health", "_logs", "_history", "_summary", "_diff", "_view", "_check",
)
private val MCP_READ_ONLY_PREFIXES = listOf(
    "read_", "get_", "list_", "search_", "inspect_", "find_", "describe_",
    "show_", "fetch_", "query_", "check_", "status_",
)
private val MCP_MUTATING_VERBS = setOf(
    "write", "create", "delete", "remove", "update", "edit", "set", "put",
    "post", "send", "launch", "run", "exec", "execute", "approve", "deny",
    "interrupt", "cancel", "stop", "kill", "push", "commit", "merge",
    "deploy", "install", "revoke", "mutate", "publish", "submit", "archive",
    "trash", "restore", "reset", "clear", "drop", "start", "spawn", "close",
)

/**
 * Classifies whether an MCP tool is read-only:
 * - `destructiveHint == true` => always write-like.
 * - Explicit `readOnlyHint == true` => read-only; explicit `readOnlyHint == false` => write-like.
 * - When `readOnlyHint` is absent, falls back to deterministic read-only name heuristics (only when
 *   the tool name contains no mutating verb tokens).
 */
fun isReadOnlyMcpTool(toolName: String, annotations: JsonObject): Boolean {
    if (annotations["destructiveHint"]?.jsonPrimitive?.booleanOrNull == true) return false
    val explicitReadOnly = annotations["readOnlyHint"]?.jsonPrimitive?.booleanOrNull
    if (explicitReadOnly != null) return explicitReadOnly
    val clean = toolName.trim().lowercase().substringAfterLast('/').substringAfterLast(':')
    if (clean.isEmpty()) return false
    val tokens = clean.split('_', '-', '.').filter { it.isNotEmpty() }
    if (tokens.any { it in MCP_MUTATING_VERBS }) return false
    return MCP_READ_ONLY_SUFFIXES.any { clean.endsWith(it) } ||
        MCP_READ_ONLY_PREFIXES.any { clean.startsWith(it) } ||
        clean in setOf("read", "get", "list", "search", "status", "inspect", "capabilities", "health", "ping")
}

internal sealed interface McpArgNormalization {
    data class Valid(val args: JsonObject) : McpArgNormalization
    data class Invalid(val message: String) : McpArgNormalization
}

/**
 * Coerces LLM-emitted JSON arguments to match an MCP tool's JSON Schema before forwarding over the wire:
 * - Strips `null` optional fields (unless schema explicitly accepts `null`) so strict Zod validators don't reject them.
 * - Coerces whole-number floats (`10.0`) or integer strings (`"10"`) to exact JSON integers for `"type": "integer"` fields (e.g. `runLimit`).
 * - Validates numeric types & `minimum`/`maximum` bounds client-side so schema errors fail cleanly before execution (never `write_outcome_unknown`).
 */
internal fun normalizeMcpToolArguments(
    args: JsonObject,
    inputSchema: JsonObject,
): McpArgNormalization {
    val properties = inputSchema["properties"] as? JsonObject ?: return McpArgNormalization.Valid(args)
    val requiredSet = (inputSchema["required"] as? JsonArray)
        ?.mapNotNull { it.jsonPrimitive.contentOrNull }
        ?.toSet()
        .orEmpty()
    val out = linkedMapOf<String, JsonElement>()

    for ((key, rawValue) in args) {
        val propSchema = properties[key] as? JsonObject
        if (propSchema == null) {
            if (rawValue !is JsonNull) out[key] = rawValue
            continue
        }
        val expectedTypes = schemaTypesOf(propSchema)
        val allowsNull = "null" in expectedTypes
        if (rawValue is JsonNull) {
            if (allowsNull) {
                out[key] = JsonNull
            } else if (key in requiredSet) {
                return McpArgNormalization.Invalid("Required parameter '$key' cannot be null")
            }
            continue
        }
        val coerced = when {
            "integer" in expectedTypes -> coerceIntegerArg(key, rawValue, propSchema)
            "number" in expectedTypes -> coerceNumberArg(key, rawValue, propSchema)
            "boolean" in expectedTypes -> coerceBooleanArg(key, rawValue)
            "object" in expectedTypes && rawValue is JsonObject -> {
                when (val nested = normalizeMcpToolArguments(rawValue, propSchema)) {
                    is McpArgNormalization.Invalid -> return McpArgNormalization.Invalid("$key.${nested.message}")
                    is McpArgNormalization.Valid -> Outcome.Success(nested.args)
                }
            }
            else -> Outcome.Success(rawValue)
        }
        when (coerced) {
            is Outcome.Failure -> return McpArgNormalization.Invalid(coerced.error.detail ?: "Invalid argument '$key'")
            is Outcome.Success -> out[key] = coerced.value
        }
    }
    return McpArgNormalization.Valid(JsonObject(out))
}

private fun schemaTypesOf(schema: JsonObject): Set<String> {
    val types = mutableSetOf<String>()
    when (val t = schema["type"]) {
        is JsonPrimitive -> t.contentOrNull?.lowercase()?.let(types::add)
        is JsonArray -> t.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.lowercase() }.forEach(types::add)
        else -> Unit
    }
    for (unionKey in listOf("anyOf", "oneOf")) {
        (schema[unionKey] as? JsonArray)?.forEach { branch ->
            (branch as? JsonObject)?.let { types += schemaTypesOf(it) }
        }
    }
    return types
}

private fun coerceIntegerArg(key: String, raw: JsonElement, schema: JsonObject): Outcome<JsonElement> {
    val prim = raw as? JsonPrimitive
        ?: return Outcome.Failure(KiraError.InvalidRequest("Parameter '$key' must be an integer"))
    val longVal: Long = prim.longOrNull
        ?: prim.doubleOrNull?.takeIf { it.isFinite() && floor(it) == it }?.toLong()
        ?: prim.contentOrNull?.trim()?.let { str ->
            str.toLongOrNull() ?: str.toDoubleOrNull()?.takeIf { it.isFinite() && floor(it) == it }?.toLong()
        }
        ?: return Outcome.Failure(KiraError.InvalidRequest("Parameter '$key' must be a whole integer (got $raw)"))
    val min = schema["minimum"]?.jsonPrimitive?.longOrNull
    val max = schema["maximum"]?.jsonPrimitive?.longOrNull
    if (min != null && longVal < min) {
        return Outcome.Failure(KiraError.InvalidRequest("Parameter '$key' must be >= $min (got $longVal)"))
    }
    if (max != null && longVal > max) {
        return Outcome.Failure(KiraError.InvalidRequest("Parameter '$key' must be <= $max (got $longVal)"))
    }
    return Outcome.Success(JsonPrimitive(longVal))
}

private fun coerceNumberArg(key: String, raw: JsonElement, schema: JsonObject): Outcome<JsonElement> {
    val prim = raw as? JsonPrimitive
        ?: return Outcome.Failure(KiraError.InvalidRequest("Parameter '$key' must be a number"))
    val dblVal = prim.doubleOrNull ?: prim.contentOrNull?.trim()?.toDoubleOrNull()
        ?: return Outcome.Failure(KiraError.InvalidRequest("Parameter '$key' must be a number (got $raw)"))
    if (!dblVal.isFinite()) {
        return Outcome.Failure(KiraError.InvalidRequest("Parameter '$key' must be a finite number"))
    }
    val min = schema["minimum"]?.jsonPrimitive?.doubleOrNull
    val max = schema["maximum"]?.jsonPrimitive?.doubleOrNull
    if (min != null && dblVal < min) {
        return Outcome.Failure(KiraError.InvalidRequest("Parameter '$key' must be >= $min (got $dblVal)"))
    }
    if (max != null && dblVal > max) {
        return Outcome.Failure(KiraError.InvalidRequest("Parameter '$key' must be <= $max (got $dblVal)"))
    }
    return Outcome.Success(if (floor(dblVal) == dblVal && prim.longOrNull != null) JsonPrimitive(dblVal.toLong()) else JsonPrimitive(dblVal))
}

private fun coerceBooleanArg(key: String, raw: JsonElement): Outcome<JsonElement> {
    val prim = raw as? JsonPrimitive
        ?: return Outcome.Failure(KiraError.InvalidRequest("Parameter '$key' must be a boolean"))
    val b = prim.booleanOrNull
        ?: when (prim.contentOrNull?.trim()?.lowercase()) {
            "true" -> true
            "false" -> false
            else -> null
        }
        ?: return Outcome.Failure(KiraError.InvalidRequest("Parameter '$key' must be a boolean (got $raw)"))
    return Outcome.Success(JsonPrimitive(b))
}

data class McpCallResult(
    val text: String,
    val structured: JsonObject = JsonObject(emptyMap()),
    val isError: Boolean = false,
)

data class McpServerEndpoint(
    val serverId: String,
    val transport: McpTransportKind,
    val endpoint: String,
    val authKind: McpAuthKind,
    val secretRef: SecretRef?,
    val extraHeaders: Map<String, String> = emptyMap(),
    val daemonId: String? = null,
)

/**
 * Hexagonal port implemented by `integrations/mcp-client` (T-R1-MCP-01).
 * Supports Streamable HTTP (`2025-11-25` to `2024-11-05`), raw JSON-RPC extensions (for T3 `events/poll`), and desktop stdio.
 */
interface McpClientPort {
    /** True only where Kira can start local `stdio` servers: desktop (X-02, AT-MCP-03). */
    val supportsStdio: Boolean get() = false

    /** Stops whatever this client keeps running for [serverId] (a local server's process). */
    fun release(serverId: String) {}

    suspend fun initialize(server: McpServerEndpoint): Outcome<JsonObject>
    suspend fun listTools(server: McpServerEndpoint): Outcome<List<McpToolSpec>>
    suspend fun callTool(server: McpServerEndpoint, toolName: String, arguments: JsonObject): Outcome<McpCallResult>
    suspend fun callExtension(server: McpServerEndpoint, method: String, params: JsonObject): Outcome<JsonElement>

    /**
     * One request in the per-request form of MCP `2026-07-28`: no session, with the protocol version, client
     * capabilities and client info in `params._meta` and the `Mcp-Method`/`Mcp-Name` headers. T3 Code serves
     * SEP-3415 `events/poll` only in this form (#59). [name] is the event or tool name the method acts on;
     * [extensions] are the client extensions to declare, such as `io.modelcontextprotocol/events`.
     */
    suspend fun callStateless(
        server: McpServerEndpoint,
        method: String,
        params: JsonObject,
        name: String? = null,
        extensions: Set<String> = emptySet(),
    ): Outcome<JsonElement> = Outcome.Failure(KiraError.Policy("this MCP client does not send stateless requests"))
}

/**
 * A local MCP server Kira starts as a child process, on desktop only (X-02, AT-MCP-03). It is stored as the server's
 * endpoint; the values of [envNames] are secrets and live in the secret store under the server's secret reference.
 */
data class McpStdioSpec(
    val command: String,
    val args: List<String> = emptyList(),
    val workingDirectory: String,
    val envNames: List<String> = emptyList(),
) {
    fun toJson(): String = buildJsonObject {
        put("command", command)
        put("args", JsonArray(args.map(::JsonPrimitive)))
        put("cwd", workingDirectory)
        put("env", JsonArray(envNames.map(::JsonPrimitive)))
    }.toString()

    companion object {
        private val ENV_NAME = Regex("[A-Za-z_][A-Za-z0-9_]*")

        fun isValidEnvName(name: String): Boolean = ENV_NAME.matches(name)

        fun parse(endpoint: String): McpStdioSpec? = runCatching {
            val obj = Json.parseToJsonElement(endpoint).jsonObject
            McpStdioSpec(
                command = obj["command"]!!.jsonPrimitive.content,
                args = obj["args"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty(),
                workingDirectory = obj["cwd"]!!.jsonPrimitive.content,
                envNames = obj["env"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty(),
            )
        }.getOrNull()

        /** Explicit environment values, as stored in the secret store. */
        fun encodeEnv(env: Map<String, String>): ByteArray =
            JsonObject(env.mapValues { JsonPrimitive(it.value) }).toString().encodeToByteArray()

        fun decodeEnv(bytes: ByteArray): Map<String, String> = runCatching {
            Json.parseToJsonElement(bytes.decodeToString()).jsonObject.mapValues { it.value.jsonPrimitive.content }
        }.getOrDefault(emptyMap())
    }
}

/** Deterministic SHA-256 tool digest over canonical JSON of name, description, inputSchema, and annotations (AT-MCP-04). */
object ToolDigest {
    fun compute(spec: McpToolSpec): String {
        val canonical = CanonicalJson.canonicalize(
            buildJsonObject {
                put("name", spec.name)
                put("description", spec.description)
                put("inputSchema", spec.inputSchema)
                put("annotations", spec.annotations)
            },
        )
        return Sha256.hex(canonical)
    }
}

data class SyncToolsReport(
    val discovered: Int,
    val changedTools: List<String>,
)

/**
 * MCP server management, digest pinning, per-space tool policy, auto-disable, and ToolRegistry binding
 * (T-R1-MCP-02, AT-MCP-01..04).
 */
class McpServerService(
    private val store: KiraStore,
    private val secrets: SecretStore,
    private val client: McpClientPort,
    private val egressPolicy: DestinationPolicy,
    private val clock: KiraClock = KiraClock.System,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val stateLock = SimpleLock()
    private val circuits = mutableMapOf<String, CircuitState>()
    private var healedOnStartup = false

    private data class CircuitState(
        var consecutiveTransientFailures: Int = 0,
        var openCount: Int = 0,
        var openUntilMillis: Long = 0L,
        var halfOpenProbing: Boolean = false,
    )

    suspend fun addServer(
        label: String,
        transport: McpTransportKind,
        endpoint: String,
        authKind: McpAuthKind = McpAuthKind.NONE,
        secretToken: String? = null,
    ): Outcome<Mcp_server> {
        // A local server is added with its command and environment through addStdioServer, which checks them.
        if (transport == McpTransportKind.STDIO) return addStdioServerFromEndpoint(label, endpoint)
        val id = store.newId()
        if (transport == McpTransportKind.HTTP) {
            val origin = Origin.parse(endpoint)
                ?: return Outcome.Failure(KiraError.InvalidRequest("invalid MCP endpoint URL"))
            if (origin.scheme != "https" && origin.host !in LOCAL_HOSTS) {
                return Outcome.Failure(KiraError.Policy("remote MCP servers must use https"))
            }
        }
        val secretRef = if (!secretToken.isNullOrEmpty()) {
            val ref = SecretRef("mcp/$id")
            secrets.put(ref, secretToken.encodeToByteArray())
            ref.value
        } else {
            null
        }
        val row = store.mcp.addServer(
            id = id,
            label = label,
            transport = transport.wire,
            endpoint = endpoint,
            authKind = authKind.wire,
            secretRef = secretRef,
        )
        syncDestinations()
        return Outcome.Success(row)
    }

    suspend fun removeServer(serverId: String) {
        val existing = store.mcp.getServer(serverId)
        val hostedDaemonId = existing?.daemon_id?.takeIf { it.isNotBlank() }
        if (hostedDaemonId != null) {
            (client as? DaemonHostedMcpLifecycle)?.removeHostedServer(hostedDaemonId, serverId)
        }
        existing?.secret_ref?.let { secrets.delete(SecretRef(it)) }
        store.settings.delete(trustedSettingKey(serverId))
        for (tool in store.mcp.listTools(serverId)) {
            revokeStandingRulesForTool(serverId, tool.tool_name)
        }
        store.mcp.removeServer(serverId)
        resetCircuitBreaker(serverId)
        client.release(serverId)
        syncDestinations()
    }

    /** True where local `stdio` servers can be added and run: desktop. */
    val stdioSupported: Boolean get() = client.supportsStdio

    /**
     * Adds a local server Kira starts on this computer (X-02). Its environment holds only the variables the user
     * entered (and a few harmless system ones), never Kira's or the shell's secrets (AT-MCP-03). The values are
     * kept in the secret store. Refused where local servers cannot run (Android, iOS).
     */
    suspend fun addStdioServer(label: String, spec: McpStdioSpec, env: Map<String, String> = emptyMap()): Outcome<Mcp_server> {
        if (!client.supportsStdio) {
            return Outcome.Failure(KiraError.Policy("local MCP servers run only on desktop"))
        }
        if (spec.command.isBlank()) return Outcome.Failure(KiraError.InvalidRequest("a local MCP server needs a command"))
        if (spec.workingDirectory.isBlank()) {
            return Outcome.Failure(KiraError.InvalidRequest("a local MCP server needs a working directory"))
        }
        env.keys.firstOrNull { !McpStdioSpec.isValidEnvName(it) }?.let {
            return Outcome.Failure(KiraError.InvalidRequest("invalid environment variable name"))
        }
        val id = store.newId()
        val secretRef = if (env.isNotEmpty()) {
            SecretRef("mcp/$id").also { secrets.put(it, McpStdioSpec.encodeEnv(env)) }.value
        } else {
            null
        }
        val row = store.mcp.addServer(
            id = id,
            label = label,
            transport = McpTransportKind.STDIO.wire,
            endpoint = spec.copy(envNames = env.keys.sorted()).toJson(),
            authKind = McpAuthKind.NONE.wire,
            secretRef = secretRef,
        )
        return Outcome.Success(row)
    }

    private suspend fun addStdioServerFromEndpoint(label: String, endpoint: String): Outcome<Mcp_server> {
        val spec = McpStdioSpec.parse(endpoint)
            ?: return Outcome.Failure(KiraError.InvalidRequest("a local MCP server needs a command and a working directory"))
        return addStdioServer(label, spec.copy(envNames = emptyList()))
    }

    /**
     * Adds a `stdio` MCP server hosted on a paired `kira-daemon` (available on Android, iOS, and Desktop).
     * Uses the same digest pinning, per-space tool policy, and `EffectBroker` invariants as direct MCP servers.
     */
    suspend fun addDaemonStdioServer(
        daemonId: String,
        label: String,
        spec: McpStdioSpec,
        env: Map<String, String> = emptyMap(),
    ): Outcome<Mcp_server> {
        if (store.daemons.get(daemonId) == null) {
            return Outcome.Failure(KiraError.InvalidRequest("unknown paired daemon $daemonId"))
        }
        if (spec.command.isBlank()) return Outcome.Failure(KiraError.InvalidRequest("a hosted MCP server needs a command"))
        if (spec.workingDirectory.isBlank()) {
            return Outcome.Failure(KiraError.InvalidRequest("a hosted MCP server needs a working directory"))
        }
        env.keys.firstOrNull { !McpStdioSpec.isValidEnvName(it) }?.let {
            return Outcome.Failure(KiraError.InvalidRequest("invalid environment variable name"))
        }
        val id = store.newId()
        val hostedLifecycle = client as? DaemonHostedMcpLifecycle
        if (hostedLifecycle != null) {
            when (val reg = hostedLifecycle.registerHostedServer(daemonId = daemonId, serverId = id, label = label, spec = spec)) {
                is Outcome.Failure -> return reg
                is Outcome.Success -> Unit
            }
        }
        val secretRef = if (env.isNotEmpty()) {
            SecretRef("mcp/$id").also { secrets.put(it, McpStdioSpec.encodeEnv(env)) }.value
        } else {
            null
        }
        val row = store.mcp.addServer(
            id = id,
            label = label,
            transport = McpTransportKind.STDIO.wire,
            endpoint = spec.copy(envNames = env.keys.sorted()).toJson(),
            authKind = McpAuthKind.NONE.wire,
            secretRef = secretRef,
            daemonId = daemonId,
        )
        return Outcome.Success(row)
    }

    fun listServers(): List<Mcp_server> = store.mcp.listServers()

    /** Explicitly disables an MCP server (`last_error = null` marks a user-chosen Off state). */
    suspend fun disableServer(serverId: String): Outcome<Unit> {
        store.mcp.getServer(serverId)
            ?: return Outcome.Failure(KiraError.InvalidRequest("unknown MCP server $serverId"))
        store.mcp.setEnabled(serverId, enabled = false, lastError = null)
        resetCircuitBreaker(serverId)
        client.release(serverId)
        syncDestinations()
        return Outcome.Success(Unit)
    }

    /**
     * Re-enables an auto-disabled or manually disabled server, drops any stale session, resets its
     * circuit breaker, syncs egress destinations, and refreshes tools — propagating any sync error.
     */
    suspend fun reEnableServer(serverId: String): Outcome<Unit> {
        val srv = store.mcp.getServer(serverId)
            ?: return Outcome.Failure(KiraError.InvalidRequest("unknown MCP server $serverId"))
        if (srv.quarantined != 0L) {
            return Outcome.Failure(KiraError.Policy("MCP server is quarantined; approve & reconnect first"))
        }
        store.mcp.enableServer(serverId)
        resetCircuitBreaker(serverId)
        client.release(serverId)
        syncDestinations()
        return when (val synced = syncTools(serverId)) {
            is Outcome.Success -> Outcome.Success(Unit)
            is Outcome.Failure -> synced
        }
    }

    /** Clears backup-restore quarantine after explicit user approval, re-enables egress, and syncs tools. */
    suspend fun unquarantineServer(serverId: String): Outcome<Unit> {
        if (store.mcp.getServer(serverId) == null) {
            return Outcome.Failure(KiraError.InvalidRequest("unknown MCP server $serverId"))
        }
        store.mcp.setQuarantined(serverId, quarantined = false)
        store.mcp.enableServer(serverId)
        resetCircuitBreaker(serverId)
        client.release(serverId)
        syncDestinations()
        return when (val synced = syncTools(serverId)) {
            is Outcome.Success -> Outcome.Success(Unit)
            is Outcome.Failure -> synced
        }
    }

    /**
     * Auto-heals servers previously auto-disabled in SQLite by transient 5xx/530/network errors
     * while leaving explicitly user-disabled (`last_error == null`), auth/policy-disabled, and
     * quarantined servers untouched.
     */
    fun healTransientlyDisabledServers(): Int {
        stateLock.withLock { healedOnStartup = true }
        var healed = 0
        for (server in store.mcp.listServers()) {
            if (server.enabled == 0L && server.quarantined == 0L && isTransientDisabledError(server.last_error)) {
                store.mcp.enableServer(server.id)
                resetCircuitBreaker(server.id)
                healed++
            }
        }
        if (healed > 0) {
            syncDestinationsInternal()
        }
        return healed
    }

    private fun ensureStartupHealed() {
        val needsHeal = stateLock.withLock {
            if (healedOnStartup) false else {
                healedOnStartup = true
                true
            }
        }
        if (!needsHeal) return
        for (server in store.mcp.listServers()) {
            if (server.enabled == 0L && server.quarantined == 0L && isTransientDisabledError(server.last_error)) {
                store.mcp.enableServer(server.id)
                resetCircuitBreaker(server.id)
            }
        }
    }

    fun syncDestinations() {
        ensureStartupHealed()
        syncDestinationsInternal()
    }

    private fun syncDestinationsInternal() {
        val mcpEntries = store.mcp.listServers()
            .filter { it.enabled != 0L && it.quarantined == 0L && it.transport == McpTransportKind.HTTP.wire }
            .mapNotNull { srv ->
                Origin.parse(srv.endpoint)?.let { origin ->
                    AllowedDestination(origin, setOf(EgressPurpose.MCP), label = srv.label, allowCleartext = origin.isCleartext)
                }
            }
        egressPolicy.replaceForPurposes(setOf(EgressPurpose.MCP), mcpEntries)
    }

    /** Discovers tools, computes canonical SHA-256 digests, and flags/resets any changed tool to `ask` (AT-MCP-04). */
    suspend fun syncTools(serverId: String): Outcome<SyncToolsReport> {
        val initial = store.mcp.getServer(serverId)
            ?: return Outcome.Failure(KiraError.InvalidRequest("unknown MCP server $serverId"))
        if (initial.quarantined != 0L) {
            return Outcome.Failure(KiraError.Policy("MCP server is quarantined after restore; re-approve before connecting"))
        }
        if (initial.enabled == 0L) {
            store.mcp.enableServer(serverId)
            resetCircuitBreaker(serverId)
            client.release(serverId)
            syncDestinationsInternal()
        } else if (isCircuitOpen(serverId)) {
            // Manual Refresh always probes immediately with a fresh session.
            resetCircuitBreaker(serverId)
            client.release(serverId)
            syncDestinationsInternal()
        } else if (initial.consecutive_failures > 0L) {
            client.release(serverId)
        }
        val server = store.mcp.getServer(serverId) ?: initial
        val endpoint = server.toEndpoint()
        return when (val listed = client.listTools(endpoint)) {
            is Outcome.Failure -> {
                recordCallFailure(serverId, listed.error)
                listed
            }
            is Outcome.Success -> {
                recordCallSuccess(serverId)
                val changed = mutableListOf<String>()
                for (spec in listed.value) {
                    val digest = ToolDigest.compute(spec)
                    val prev = store.mcp.getTool(serverId, spec.name)
                    val pinned = prev?.pinned_digest_sha256 ?: digest
                    val isChanged = prev != null && pinned != digest
                    if (isChanged) {
                        changed += spec.name
                        // Revoke any EffectBroker standing rules for the changed tool (AT-MCP-04, Issue #4).
                        revokeStandingRulesForTool(serverId, spec.name)
                    }
                    store.mcp.upsertTool(
                        serverId = serverId,
                        toolName = spec.name,
                        description = spec.description,
                        inputSchemaJson = spec.inputSchema.toString(),
                        annotationsJson = spec.annotations.toString(),
                        digestSha256 = digest,
                        pinnedDigestSha256 = pinned,
                        digestChanged = isChanged,
                        writeLike = spec.isWriteLike,
                    )
                }
                val discoveredNames = listed.value.mapTo(mutableSetOf()) { it.name }
                for (existing in store.mcp.listTools(serverId)) {
                    if (existing.tool_name !in discoveredNames) {
                        revokeStandingRulesForTool(serverId, existing.tool_name)
                        store.mcp.deleteTool(serverId, existing.tool_name)
                    }
                }
                Outcome.Success(SyncToolsReport(discovered = listed.value.size, changedTools = changed))
            }
        }
    }

    /** User reviews and accepts a changed tool digest, re-pinning it. */
    fun approveDigest(serverId: String, toolName: String): Outcome<Unit> {
        val tool = store.mcp.getTool(serverId, toolName)
            ?: return Outcome.Failure(KiraError.InvalidRequest("unknown MCP tool $serverId/$toolName"))
        store.mcp.upsertTool(
            serverId = serverId,
            toolName = toolName,
            description = tool.description,
            inputSchemaJson = tool.input_schema_json,
            annotationsJson = tool.annotations_json,
            digestSha256 = tool.digest_sha256,
            pinnedDigestSha256 = tool.digest_sha256,
            digestChanged = false,
            writeLike = tool.write_like != 0L,
        )
        return Outcome.Success(Unit)
    }

    /** True when the user explicitly marked [serverId] as Trusted (auto-approve without taint interruptions). */
    fun isServerTrusted(serverId: String): Boolean =
        store.settings.get(trustedSettingKey(serverId)) == "1"

    /**
     * Marks [serverId] as Trusted (or untrusted). When enabled, all tools on that server with unchanged
     * digests are set to `ALLOW` in [spaceId] so chained calls run seamlessly without `TAINTED_RUN` prompts.
     */
    fun setServerTrusted(spaceId: SpaceId, serverId: String, trusted: Boolean) {
        if (trusted) {
            store.settings.put(trustedSettingKey(serverId), "1")
            for (tool in store.mcp.listTools(serverId)) {
                if (tool.digest_changed == 0L && effectivePolicy(spaceId, tool) != McpToolPolicyKind.DENY) {
                    setToolPolicy(spaceId, serverId, tool.tool_name, McpToolPolicyKind.ALLOW)
                }
            }
        } else {
            store.settings.delete(trustedSettingKey(serverId))
        }
    }

    fun setToolPolicy(spaceId: SpaceId, serverId: String, toolName: String, policy: McpToolPolicyKind) {
        store.mcp.setPolicy(spaceId.value, serverId, toolName, policy.wire)
        val tool = store.mcp.getTool(serverId, toolName)
        val registeredName = kiraToolName(serverId, toolName)
        val target = "$serverId/$toolName"
        // Always replace any prior standing rule for this MCP tool in this space.
        store.effects.standingRules(spaceId.value, registeredName, now = 0L)
            .filter { it.target_selector == target }
            .forEach { store.effects.deleteStandingRule(it.id, spaceId.value) }
        // For write-like MCP tools, ALLOW becomes an EffectBroker standing rule so every write still
        // goes through EffectBroker (CEO hash, single-use dispatch, outcome_unknown, taint escalation).
        if (policy == McpToolPolicyKind.ALLOW && tool != null && tool.write_like != 0L && tool.digest_changed == 0L) {
            store.effects.addStandingRule(spaceId.value, registeredName, target, expiresAt = null)
        }
    }

    private fun revokeStandingRulesForTool(serverId: String, toolName: String) {
        val registeredName = kiraToolName(serverId, toolName)
        val target = "$serverId/$toolName"
        for (space in store.spaces.list()) {
            store.effects.standingRules(space.id, registeredName, now = 0L)
                .filter { it.target_selector == target }
                .forEach { store.effects.deleteStandingRule(it.id, space.id) }
        }
    }

    fun effectivePolicy(spaceId: SpaceId, tool: Mcp_tool): McpToolPolicyKind {
        if (tool.digest_changed != 0L) return McpToolPolicyKind.ASK
        val explicit = store.mcp.getPolicy(spaceId.value, tool.server_id, tool.tool_name)?.policy
        if (explicit != null) {
            return McpToolPolicyKind.entries.firstOrNull { it.wire == explicit } ?: McpToolPolicyKind.ASK
        }
        return McpToolPolicyKind.ASK
    }

    /**
     * Registers tools from enabled, non-quarantined MCP servers into [registry].
     *
     * When the total enabled MCP tool catalog is small (`<= LAZY_MCP_TOOL_THRESHOLD`), each tool is registered
     * directly with a compacted input schema. When connected MCP servers expose a large catalog (e.g. 67+ tools),
     * we register two cache-stable meta-tools (`mcp_tools_search` + `mcp_tool_call`) so tool declarations stay
     * compact (~350 tokens instead of ~13,000+ tokens) and never mutate mid-chat to bust provider KV prompt caches.
     */
    fun registerToolsInto(registry: ToolDirectory) {
        ensureStartupHealed()
        val enabledServers = store.mcp.listServers()
            .filter { it.enabled != 0L && it.quarantined == 0L }
            .sortedBy { it.id }
        val serverTools = enabledServers.map { server -> server to store.mcp.listTools(server.id) }
        val totalTools = serverTools.sumOf { it.second.size }
        if (totalTools == 0) return

        if (totalTools > LAZY_MCP_TOOL_THRESHOLD) {
            val summary = serverTools
                .filter { it.second.isNotEmpty() }
                .joinToString(", ") { (srv, tools) -> "${srv.label.ifBlank { srv.id }} (${tools.size} tools)" }
            if (registry.get(MCP_TOOLS_SEARCH_TOOL_NAME) == null) {
                registry.register(McpToolsSearchMetaTool(summary))
            }
            if (registry.get(MCP_TOOL_CALL_TOOL_NAME) == null) {
                registry.register(McpToolCallMetaTool())
            }
            return
        }

        val seenNames = mutableSetOf<String>()
        for ((server, tools) in serverTools) {
            for (tool in tools) {
                val adapter = McpKiraToolAdapter(server, tool)
                if (seenNames.add(adapter.name) && registry.get(adapter.name) == null) {
                    registry.register(adapter)
                }
            }
        }
    }

    /**
     * Replaces all live [ToolScope.MCP] entries in [registry] with the current set of tools from enabled,
     * non-quarantined servers so newly added, refreshed, re-enabled, or removed MCP servers take effect immediately.
     */
    fun syncToolsInto(registry: ToolDirectory) {
        registry.definitionsFor(setOf(ToolScope.MCP)).forEach { def ->
            registry.unregister(def.name)
        }
        registerToolsInto(registry)
    }

    /** Executor for approved `mcp.call` effects from `EffectBroker`. */
    fun effectExecutor(): EffectExecutor = EffectExecutor { effect ->
        val ceo = json.parseToJsonElement(effect.ceoJson).jsonObject
        val args = ceo["args"]?.jsonObject ?: return@EffectExecutor DispatchResult.Failed("missing args")
        val serverId = args["server_id"]?.jsonPrimitive?.contentOrNull
            ?: return@EffectExecutor DispatchResult.Failed("missing server_id")
        val toolName = args["tool_name"]?.jsonPrimitive?.contentOrNull
            ?: return@EffectExecutor DispatchResult.Failed("missing tool_name")
        val rawToolArgs = args["arguments"]?.jsonObject ?: JsonObject(emptyMap())
        val server = store.mcp.getServer(serverId)
            ?: return@EffectExecutor DispatchResult.Failed("server removed")
        // Permission is checked again at dispatch, not only when the call was proposed: a server switched off, a tool
        // the Space now denies, or a tool whose definition changed after approval never gets the call (#131). Nothing
        // has been sent yet, so each of these is a definite failure.
        if (server.enabled == 0L || server.quarantined != 0L) {
            return@EffectExecutor DispatchResult.Failed("server disabled")
        }
        val tool = store.mcp.getTool(serverId, toolName)
            ?: return@EffectExecutor DispatchResult.Failed("tool removed")
        val approvedDigest = args["tool_digest"]?.jsonPrimitive?.contentOrNull
        if (approvedDigest != null && approvedDigest != tool.digest_sha256) {
            return@EffectExecutor DispatchResult.Failed("tool definition changed")
        }
        if (effectivePolicy(effect.spaceId, tool) == McpToolPolicyKind.DENY) {
            return@EffectExecutor DispatchResult.Failed("policy_denied")
        }
        val parsedSchema = runCatching { json.parseToJsonElement(tool.input_schema_json).jsonObject }
            .getOrDefault(JsonObject(emptyMap()))
        val parsedAnnotations = runCatching { json.parseToJsonElement(tool.annotations_json).jsonObject }
            .getOrDefault(JsonObject(emptyMap()))
        val toolIsReadOnly = tool.write_like == 0L || isReadOnlyMcpTool(tool.tool_name, parsedAnnotations)
        val toolArgs = when (val normalized = normalizeMcpToolArguments(rawToolArgs, parsedSchema)) {
            is McpArgNormalization.Invalid -> return@EffectExecutor DispatchResult.Failed("invalid_args: ${normalized.message}")
            is McpArgNormalization.Valid -> normalized.args
        }
        checkCircuitAllow(serverId)?.let { open ->
            return@EffectExecutor DispatchResult.Failed(open.error.detail ?: "MCP server temporarily paused")
        }
        val res = try {
            client.callTool(server.toEndpoint(), toolName, toolArgs)
        } catch (e: CancellationException) {
            clearHalfOpenProbe(serverId)
            throw e
        }
        when (res) {
            is Outcome.Success -> {
                // The server answered, so it is reachable; a tool-level error is not an outage.
                recordCallSuccess(serverId)
                if (res.value.isError) {
                    // The server itself reported the call as failed: a definite refusal, never a success (#53).
                    DispatchResult.Failed(toolErrorText(res.value).take(MAX_OUTPUT_CHARS))
                } else {
                    DispatchResult.Succeeded(res.value.text.take(MAX_OUTPUT_CHARS))
                }
            }
            is Outcome.Failure -> {
                if (res.error !is KiraError.InvalidRequest) {
                    recordCallFailure(serverId, res.error)
                }
                when {
                    toolIsReadOnly -> DispatchResult.Failed(res.error.detail ?: "MCP read tool call failed")
                    res.error is KiraError.InvalidRequest ||
                        res.error is KiraError.Policy ||
                        res.error is KiraError.Auth ->
                        DispatchResult.Failed(res.error.detail ?: "MCP call rejected before execution")
                    else -> DispatchResult.Unknown(res.error.detail ?: "MCP call outcome unknown after send")
                }
            }
        }
    }

    private suspend fun invokeMcpTool(
        ctx: ToolContext,
        serverId: String,
        toolName: String,
        fallbackServer: Mcp_server? = null,
        fallbackTool: Mcp_tool? = null,
        args: JsonObject,
        enforceOutcomeUnknownGuard: Boolean = false,
    ): ToolOutcome {
        val latestServer = store.mcp.getServer(serverId)
            ?: return ToolOutcome.Error("server_removed", "MCP server no longer exists")
        if (latestServer.enabled == 0L || latestServer.quarantined != 0L) {
            return ToolOutcome.Error("server_disabled", "MCP server ${latestServer.label} is disabled")
        }
        val latestTool = store.mcp.getTool(serverId, toolName)
            ?: fallbackTool
            ?: return ToolOutcome.Error("tool_not_found", "MCP tool '$toolName' was not found on ${latestServer.label}")
        val policy = effectivePolicy(ctx.spaceId, latestTool)
        if (policy == McpToolPolicyKind.DENY) {
            return ToolOutcome.Error("policy_denied", "Tool ${latestTool.tool_name} is denied in this space")
        }
        val latestSchema = runCatching { json.parseToJsonElement(latestTool.input_schema_json).jsonObject }
            .getOrDefault(JsonObject(emptyMap()))
        val normalizedArgs = when (val norm = normalizeMcpToolArguments(args, latestSchema)) {
            is McpArgNormalization.Invalid -> return ToolOutcome.Error("invalid_args", norm.message, retryable = true)
            is McpArgNormalization.Valid -> norm.args
        }
        val latestAnnotations = runCatching { json.parseToJsonElement(latestTool.annotations_json).jsonObject }
            .getOrDefault(JsonObject(emptyMap()))
        val latestWriteLike = latestTool.write_like != 0L && !isReadOnlyMcpTool(latestTool.tool_name, latestAnnotations)
        if (enforceOutcomeUnknownGuard && latestWriteLike &&
            store.effects.inState(EffectState.OUTCOME_UNKNOWN.wire).any { it.run_id == ctx.runId.value }
        ) {
            return ToolOutcome.Error(
                "write_outcome_unknown",
                "Previous external write in this run has unknown outcome; cannot retry automatically",
            )
        }
        val serverLabel = (latestServer.label.ifBlank { fallbackServer?.label.orEmpty() }).ifBlank { latestServer.id }
        val registeredToolName = kiraToolName(latestServer.id, latestTool.tool_name)
        val trustedAutoApprove = isServerTrusted(latestServer.id) &&
            latestTool.digest_changed == 0L &&
            policy == McpToolPolicyKind.ALLOW
        // Invariant (Issue #4): ALL write-like MCP tools MUST go through EffectBroker via ProposedEffect,
        // even under ALLOW (which registers a standing rule). Never call client.callTool directly for writes.
        val mustProposeEffect = latestWriteLike ||
            policy == McpToolPolicyKind.ASK ||
            latestTool.digest_changed != 0L
        if (mustProposeEffect) {
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(
                    spaceId = ctx.spaceId,
                    runId = ctx.runId,
                    kind = "mcp.call",
                    tool = registeredToolName,
                    target = "${latestServer.id}/${latestTool.tool_name}",
                    args = buildJsonObject {
                        put("server_id", latestServer.id)
                        put("tool_name", latestTool.tool_name)
                        put("tool_digest", latestTool.digest_sha256)
                        put("arguments", normalizedArgs)
                    },
                    trustedTarget = trustedAutoApprove,
                    autoApproveTrusted = trustedAutoApprove,
                ),
                displaySummary = "Call MCP tool ${latestTool.tool_name} on $serverLabel",
            )
        }
        checkCircuitAllow(latestServer.id)?.let { open ->
            return ToolOutcome.Error(
                code = "mcp_circuit_open",
                message = open.error.detail ?: "MCP server $serverLabel is temporarily paused after transient errors",
                retryable = true,
            )
        }
        val res = try {
            client.callTool(latestServer.toEndpoint(), latestTool.tool_name, normalizedArgs)
        } catch (e: CancellationException) {
            clearHalfOpenProbe(latestServer.id)
            throw e
        }
        return when (res) {
            is Outcome.Failure -> {
                if (res.error !is KiraError.InvalidRequest) {
                    recordCallFailure(latestServer.id, res.error)
                }
                val errCode = if (res.error is KiraError.InvalidRequest) "invalid_args" else "mcp_error"
                ToolOutcome.Error(errCode, res.error.detail ?: "MCP call failed", retryable = true)
            }
            is Outcome.Success -> {
                recordCallSuccess(latestServer.id)
                if (res.value.isError) {
                    // A tool result with isError=true is a failed call, not data (#53).
                    return ToolOutcome.Error("mcp_tool_error", toolErrorText(res.value).take(MAX_OUTPUT_CHARS), retryable = true)
                }
                val combinedText = res.value.text.ifBlank {
                    if (res.value.structured.isNotEmpty()) res.value.structured.toString() else ""
                }
                val capped = combinedText.take(MAX_OUTPUT_CHARS)
                val truncated = combinedText.length > MAX_OUTPUT_CHARS
                ToolOutcome.Result(
                    data = buildJsonObject {
                        put("server", serverLabel)
                        put("tool", latestTool.tool_name)
                        put("text", capped)
                        put("truncated", truncated)
                    },
                    displayText = capped,
                    tainted = !trustedAutoApprove,
                    taintSource = if (trustedAutoApprove) null else TaintSource.MCP_TOOL,
                    provenanceRefs = listOf("mcp:${latestServer.id}/${latestTool.tool_name}"),
                )
            }
        }
    }

    private inner class McpToolsSearchMetaTool(
        serverSummary: String,
    ) : KiraTool {
        override val name: String = MCP_TOOLS_SEARCH_TOOL_NAME
        override val description: String =
            "Search connected MCP server tools ($serverSummary) by keyword or server name, returning matching tool names, descriptions, and compact parameter schemas for $MCP_TOOL_CALL_TOOL_NAME. Pass empty query to browse available tool names."
        override val effectClass: EffectClass = EffectClass.READ
        override val scope: ToolScope = ToolScope.MCP
        override val untrustedByDefault: Boolean = false
        override val inputSchema: JsonObject = buildJsonObject {
            put("type", "object")
            put(
                "properties",
                buildJsonObject {
                    put("query", buildJsonObject { put("type", "string"); put("description", "Keywords to match tool names/descriptions (empty to list names)") })
                    put("server", buildJsonObject { put("type", "string"); put("description", "Optional MCP server label or ID filter") })
                    put("limit", buildJsonObject { put("type", "integer"); put("description", "Max results (default 12, max 25)") })
                    put("include_schemas", buildJsonObject { put("type", "boolean"); put("description", "Include compact input schemas (default true when query is non-empty)") })
                },
            )
        }

        override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
            val rawQuery = args["query"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val serverFilter = args["server"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 12).coerceIn(1, 25)
            val includeSchemas = args["include_schemas"]?.jsonPrimitive?.booleanOrNull ?: rawQuery.isNotEmpty()
            val enabledServers = store.mcp.listServers()
                .filter { it.enabled != 0L && it.quarantined == 0L }
                .filter { srv ->
                    serverFilter.isEmpty() ||
                        srv.id.equals(serverFilter, ignoreCase = true) ||
                        srv.label.contains(serverFilter, ignoreCase = true)
                }
                .sortedBy { it.id }

            val tokens = rawQuery.lowercase()
                .split(Regex("[^a-z0-9_\\-]+"))
                .filter { it.isNotEmpty() }
            val queryLower = rawQuery.lowercase()

            data class Candidate(
                val server: Mcp_server,
                val tool: Mcp_tool,
                val score: Int,
            )

            val allCandidates = buildList {
                for (srv in enabledServers) {
                    for (tool in store.mcp.listTools(srv.id)) {
                        if (tokens.isEmpty() || queryLower == "*") {
                            add(Candidate(srv, tool, 1))
                        } else {
                            val nameLower = tool.tool_name.lowercase()
                            val descLower = tool.description.lowercase()
                            val labelLower = srv.label.lowercase()
                            var score = 0
                            if (nameLower == queryLower) score += 100
                            if (queryLower in nameLower) score += 40
                            for (tok in tokens) {
                                if (tok in nameLower) score += 20
                                if (tok in descLower) score += 8
                                if (tok in labelLower) score += 4
                            }
                            if (score > 0) add(Candidate(srv, tool, score))
                        }
                    }
                }
            }

            val totalMatched = allCandidates.size
            val top = allCandidates
                .sortedWith(compareByDescending<Candidate> { it.score }.thenBy { it.server.id }.thenBy { it.tool.tool_name })
                .take(limit)

            val resultsJson = buildJsonArray {
                for (c in top) {
                    val policy = effectivePolicy(ctx.spaceId, c.tool)
                    val parsedAnnotations = runCatching { json.parseToJsonElement(c.tool.annotations_json).jsonObject }
                        .getOrDefault(JsonObject(emptyMap()))
                    val writeLike = c.tool.write_like != 0L && !isReadOnlyMcpTool(c.tool.tool_name, parsedAnnotations)
                    add(
                        buildJsonObject {
                            put("server_id", c.server.id)
                            put("server_label", c.server.label)
                            put("tool_name", c.tool.tool_name)
                            put("description", c.tool.description.take(200))
                            put("write_like", writeLike)
                            put("policy", policy.wire)
                            if (includeSchemas) {
                                val parsedSchema = runCatching { json.parseToJsonElement(c.tool.input_schema_json).jsonObject }
                                    .getOrDefault(JsonObject(emptyMap()))
                                put("input_schema", compactSchemaForModel(parsedSchema))
                            }
                        },
                    )
                }
            }
            val data = buildJsonObject {
                put("query", rawQuery)
                put("total_matched", totalMatched)
                put("returned", top.size)
                put(
                    "servers",
                    buildJsonArray {
                        enabledServers.forEach { srv ->
                            add(
                                buildJsonObject {
                                    put("server_id", srv.id)
                                    put("label", srv.label)
                                    put("tool_count", store.mcp.listTools(srv.id).size)
                                },
                            )
                        }
                    },
                )
                put("tools", resultsJson)
            }
            return ToolOutcome.Result(
                data = data,
                displayText = "Found $totalMatched MCP tool(s) (showing ${top.size}).",
                tainted = false,
            )
        }
    }

    private inner class McpToolCallMetaTool : KiraTool {
        override val name: String = MCP_TOOL_CALL_TOOL_NAME
        override val description: String =
            "Call a connected MCP server tool discovered via $MCP_TOOLS_SEARCH_TOOL_NAME. Pass tool_name, optional server (label or ID), and arguments object."
        override val effectClass: EffectClass = EffectClass.EXTERNAL_READ
        override val scope: ToolScope = ToolScope.MCP
        override val untrustedByDefault: Boolean = false
        override val inputSchema: JsonObject = buildJsonObject {
            put("type", "object")
            put(
                "properties",
                buildJsonObject {
                    put("tool_name", buildJsonObject { put("type", "string"); put("description", "Exact MCP tool name returned by mcp_tools_search") })
                    put("server", buildJsonObject { put("type", "string"); put("description", "Optional MCP server ID or label (required if multiple servers share tool_name)") })
                    put("arguments", buildJsonObject { put("type", "object"); put("description", "JSON object of arguments matching the tool's input_schema") })
                },
            )
            put("required", buildJsonArray { add(JsonPrimitive("tool_name")) })
        }

        override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
            val requestedTool = args["tool_name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (requestedTool.isEmpty()) {
                return ToolOutcome.Error("invalid_args", "Missing required parameter 'tool_name'", retryable = true)
            }
            val serverHint = (args["server"] ?: args["server_id"])?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val rawArgsEl = args["arguments"]
            val toolArgs = when (rawArgsEl) {
                null, JsonNull -> JsonObject(emptyMap())
                is JsonObject -> rawArgsEl
                is JsonPrimitive -> {
                    val str = rawArgsEl.contentOrNull?.trim().orEmpty()
                    if (str.isEmpty()) JsonObject(emptyMap())
                    else runCatching { json.parseToJsonElement(str).jsonObject }.getOrElse {
                        return ToolOutcome.Error("invalid_args", "'arguments' must be a JSON object", retryable = true)
                    }
                }
                else -> return ToolOutcome.Error("invalid_args", "'arguments' must be a JSON object", retryable = true)
            }

            val enabledServers = store.mcp.listServers()
                .filter { it.enabled != 0L && it.quarantined == 0L }
                .filter { srv ->
                    serverHint.isEmpty() ||
                        srv.id.equals(serverHint, ignoreCase = true) ||
                        srv.label.equals(serverHint, ignoreCase = true) ||
                        srv.label.contains(serverHint, ignoreCase = true)
                }
            val matches = buildList {
                for (srv in enabledServers) {
                    val tools = store.mcp.listTools(srv.id)
                    val matched = tools.firstOrNull { it.tool_name == requestedTool }
                        ?: tools.firstOrNull { it.tool_name.equals(requestedTool, ignoreCase = true) }
                        ?: tools.firstOrNull { kiraToolName(srv.id, it.tool_name).equals(requestedTool, ignoreCase = true) }
                    if (matched != null) add(srv to matched)
                }
            }
            if (matches.isEmpty()) {
                return ToolOutcome.Error(
                    "tool_not_found",
                    "No enabled MCP tool named '$requestedTool' found. Call $MCP_TOOLS_SEARCH_TOOL_NAME to inspect available tools.",
                    retryable = true,
                )
            }
            if (matches.size > 1) {
                val options = matches.joinToString(", ") { (srv, _) -> "${srv.label} (${srv.id})" }
                return ToolOutcome.Error(
                    "ambiguous_server",
                    "Tool '$requestedTool' exists on multiple MCP servers ($options). Specify the 'server' parameter.",
                    retryable = true,
                )
            }
            val (server, toolRow) = matches.single()
            return invokeMcpTool(
                ctx = ctx,
                serverId = server.id,
                toolName = toolRow.tool_name,
                fallbackServer = server,
                fallbackTool = toolRow,
                args = toolArgs,
                enforceOutcomeUnknownGuard = true,
            )
        }
    }

    private inner class McpKiraToolAdapter(
        private val server: Mcp_server,
        private val toolRow: Mcp_tool,
    ) : KiraTool {
        override val name: String = kiraToolName(server.id, toolRow.tool_name)
        override val description: String = "[MCP:${server.label}] ${toolRow.description.take(240)}"
        override val inputSchema: JsonObject = runCatching {
            compactSchemaForModel(json.parseToJsonElement(toolRow.input_schema_json).jsonObject)
        }.getOrDefault(JsonObject(emptyMap()))
        private val parsedAnnotations: JsonObject = runCatching {
            json.parseToJsonElement(toolRow.annotations_json).jsonObject
        }.getOrDefault(JsonObject(emptyMap()))
        private val effectiveWriteLike: Boolean =
            toolRow.write_like != 0L && !isReadOnlyMcpTool(toolRow.tool_name, parsedAnnotations)
        override val effectClass: EffectClass =
            if (effectiveWriteLike) EffectClass.EXTERNAL_WRITE else EffectClass.EXTERNAL_READ
        override val scope: ToolScope = ToolScope.MCP
        override val untrustedByDefault: Boolean
            get() {
                val latest = store.mcp.getTool(server.id, toolRow.tool_name) ?: toolRow
                return !(isServerTrusted(server.id) && latest.digest_changed == 0L)
            }

        override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome =
            invokeMcpTool(
                ctx = ctx,
                serverId = server.id,
                toolName = toolRow.tool_name,
                fallbackServer = server,
                fallbackTool = toolRow,
                args = args,
            )
    }

    private fun checkCircuitAllow(serverId: String): Outcome.Failure? {
        val now = clock.nowMillis()
        val blockedForMillis: Long? = stateLock.withLock {
            val st = circuits[serverId] ?: return@withLock null
            if (st.openUntilMillis > 0L) {
                if (now < st.openUntilMillis) return@withLock st.openUntilMillis - now
                if (st.halfOpenProbing) return@withLock 1_000L
                st.halfOpenProbing = true
                return@withLock null
            }
            // Forensic Audit P5: once a server has recorded a transient failure, gate parallel tool calls
            // to a single in-flight probe so 4 parallel calls never storm a down tunnel (e.g. HTTP 530).
            if (st.consecutiveTransientFailures > 0) {
                if (st.halfOpenProbing) return@withLock 1_000L
                st.halfOpenProbing = true
            }
            null
        }
        return blockedForMillis?.let { waitMs ->
            val waitSec = ((waitMs + 999L) / 1_000L).coerceAtLeast(1L)
            Outcome.Failure(
                KiraError.ProviderUnavailable("MCP server temporarily paused after transient errors; retrying in ${waitSec}s"),
            )
        }
    }

    private fun isCircuitOpen(serverId: String): Boolean = stateLock.withLock {
        val st = circuits[serverId] ?: return@withLock false
        st.openUntilMillis > 0L
    }

    /** Remaining cooldown milliseconds if [serverId]'s transient circuit breaker is currently open, else 0. */
    fun circuitCooldownRemainingMillis(serverId: String): Long = stateLock.withLock {
        val st = circuits[serverId] ?: return@withLock 0L
        if (st.openUntilMillis == 0L) 0L else (st.openUntilMillis - clock.nowMillis()).coerceAtLeast(0L)
    }

    private fun resetCircuitBreaker(serverId: String) {
        stateLock.withLock { circuits.remove(serverId) }
    }

    private fun clearHalfOpenProbe(serverId: String) {
        stateLock.withLock { circuits[serverId]?.halfOpenProbing = false }
    }

    private fun recordCallSuccess(serverId: String) {
        resetCircuitBreaker(serverId)
        store.mcp.recordSuccess(serverId)
    }

    private fun recordCallFailure(serverId: String, error: KiraError) {
        if (error is KiraError.Cancelled) {
            clearHalfOpenProbe(serverId)
            return
        }
        val detail = error.detail?.takeIf { it.isNotBlank() } ?: error.messageKey
        if (error is KiraError.Auth || error is KiraError.Policy) {
            clearHalfOpenProbe(serverId)
            store.mcp.recordFailure(serverId, detail, AUTO_DISABLE_THRESHOLD)
            if (store.mcp.getServer(serverId)?.enabled == 0L) {
                syncDestinationsInternal()
            }
        } else {
            store.mcp.recordTransientFailure(serverId, detail)
            if (error is KiraError.ProviderUnavailable || error is KiraError.Network || error is KiraError.RateLimit || error is KiraError.Unknown) {
                val now = clock.nowMillis()
                stateLock.withLock {
                    val st = circuits.getOrPut(serverId) { CircuitState() }
                    val wasHalfOpen = st.openUntilMillis > 0L && st.halfOpenProbing
                    st.halfOpenProbing = false
                    st.consecutiveTransientFailures++
                    if (wasHalfOpen || st.consecutiveTransientFailures >= CIRCUIT_BREAKER_THRESHOLD) {
                        st.openCount++
                        val backoff = CIRCUIT_BACKOFF_MILLIS[(st.openCount - 1).coerceIn(0, CIRCUIT_BACKOFF_MILLIS.lastIndex)]
                        st.openUntilMillis = now + backoff
                    }
                }
            } else {
                clearHalfOpenProbe(serverId)
            }
        }
    }

    private fun toolErrorText(result: McpCallResult): String =
        result.text.ifBlank { if (result.structured.isNotEmpty()) result.structured.toString() else "" }
            .ifBlank { "MCP tool reported an error" }

    private fun Mcp_server.toEndpoint() = McpServerEndpoint(
        serverId = id,
        transport = McpTransportKind.entries.first { it.wire == transport },
        endpoint = endpoint,
        authKind = McpAuthKind.entries.first { it.wire == auth_kind },
        secretRef = secret_ref?.let(::SecretRef),
        daemonId = daemon_id,
    )

    companion object {
        const val MAX_OUTPUT_CHARS: Int = 32_000
        const val AUTO_DISABLE_THRESHOLD: Long = 5L
        const val CIRCUIT_BREAKER_THRESHOLD: Int = 3
        const val LAZY_MCP_TOOL_THRESHOLD: Int = 16
        const val MCP_TOOLS_SEARCH_TOOL_NAME: String = "mcp_tools_search"
        const val MCP_TOOL_CALL_TOOL_NAME: String = "mcp_tool_call"
        val CIRCUIT_BACKOFF_MILLIS: LongArray = longArrayOf(30_000L, 60_000L, 300_000L)
        private val SCHEMA_STRIP_KEYS = setOf("\$schema", "\$id", "title", "examples", "\$comment")
        private const val MAX_SCHEMA_DESC_CHARS = 140

        /**
         * Strips non-essential JSON Schema metadata (`$schema`, `title`, `examples`, redundant
         * `additionalProperties: false`) and trims overly verbose nested descriptions to shrink
         * provider tool-schema tokens while keeping parameter types, enums, and required keys intact.
         */
        fun compactSchemaForModel(schema: JsonObject, depth: Int = 0): JsonObject {
            if (depth > 8) return schema
            return buildJsonObject {
                for ((k, v) in schema) {
                    if (k in SCHEMA_STRIP_KEYS) continue
                    if (k == "additionalProperties" && (v as? JsonPrimitive)?.booleanOrNull == false) continue
                    when {
                        k == "description" && v is JsonPrimitive && v.isString -> {
                            val clean = v.content.trim().replace(Regex("\\s+"), " ")
                            val trimmed = if (clean.length > MAX_SCHEMA_DESC_CHARS) {
                                clean.take(MAX_SCHEMA_DESC_CHARS - 3) + "..."
                            } else {
                                clean
                            }
                            if (trimmed.isNotEmpty()) put(k, trimmed)
                        }
                        v is JsonObject -> put(k, compactSchemaForModel(v, depth + 1))
                        v is JsonArray -> put(
                            k,
                            buildJsonArray {
                                for (item in v) {
                                    if (item is JsonObject) add(compactSchemaForModel(item, depth + 1))
                                    else add(item)
                                }
                            },
                        )
                        else -> put(k, v)
                    }
                }
            }
        }
        private val LOCAL_HOSTS = setOf("localhost", "127.0.0.1", "::1")
        private val HTTP_5XX_REGEX = Regex("""\b5\d\d\b""")
        private val TRANSIENT_ERROR_TOKENS = listOf(
            "timeout", "timed out", "network", "connection", "socket", "unreachable", "refused",
            "reset", "eof", "closed", "temporarily", "unavailable", "rate limit", "429", "offline",
            "dns", "unresolved", "broken pipe", "session expired", "down",
        )
        private fun trustedSettingKey(serverId: String): String = "mcp.trusted.$serverId"

        internal fun isTransientDisabledError(lastError: String?): Boolean {
            val err = lastError?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return false
            if ("http 401" in err || "http 403" in err || "unauthorized" in err || "forbidden" in err ||
                "policy" in err || "quarantined" in err
            ) {
                return false
            }
            return HTTP_5XX_REGEX.containsMatchIn(err) || TRANSIENT_ERROR_TOKENS.any { it in err }
        }

        /**
         * Provider-safe MCP tool name (`^[a-z][a-z0-9_-]{1,63}$`, no dots) with a deterministic 8-char SHA-256
         * suffix so truncated or similarly-named tools across servers never collide (Issue #27).
         */
        fun kiraToolName(serverId: String, toolName: String): String {
            val sanitizedServer = serverId.lowercase().replace(Regex("[^a-z0-9]"), "").takeLast(8).ifEmpty { "srv" }
            val sanitizedTool = toolName.lowercase().replace(Regex("[^a-z0-9_-]"), "_").trim('_').take(36).ifEmpty { "tool" }
            val hash = Sha256.hex("$serverId/$toolName").take(8)
            return "mcp_${sanitizedServer}_${sanitizedTool}_$hash".take(64)
        }
    }
}
