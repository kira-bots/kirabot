package dev.kira.domain.mcp

import dev.kira.core.database.KiraStore
import dev.kira.core.model.Outcome
import dev.kira.domain.tools.daemon.DaemonBridgePort
import dev.kira.mcp.core.McpCallResult
import dev.kira.mcp.core.McpClientPort
import dev.kira.mcp.core.McpError
import dev.kira.mcp.core.McpOutcome
import dev.kira.mcp.core.McpServerEndpoint
import dev.kira.mcp.core.McpStdioSpec
import dev.kira.mcp.core.McpToolSpec
import dev.kira.mcp.core.McpTransportKind
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Lifecycle hook for registering and removing daemon-hosted MCP servers. */
interface DaemonHostedMcpLifecycle {
    suspend fun registerHostedServer(
        daemonId: String,
        serverId: String,
        label: String,
        spec: McpStdioSpec,
        envGrantId: String? = null,
    ): Outcome<JsonObject>

    suspend fun removeHostedServer(daemonId: String, serverId: String): Outcome<Unit>
}

/**
 * [McpClientPort] adapter that proxies MCP operations (`initialize`, `listTools`, `callTool`, `callExtension`)
 * over [DaemonBridgePort] to a paired `kira-daemon` host.
 */
class DaemonMcpClient(
    private val daemonBridge: DaemonBridgePort,
    private val store: KiraStore,
) : McpClientPort, DaemonHostedMcpLifecycle {

    override val supportsStdio: Boolean get() = daemonBridge.supported

    private fun resolveDaemonId(server: McpServerEndpoint): String? =
        server.daemonId?.takeIf { it.isNotBlank() }
            ?: store.mcp.getServer(server.serverId)?.daemon_id?.takeIf { it.isNotBlank() }

    override suspend fun initialize(server: McpServerEndpoint): McpOutcome<JsonObject> {
        val daemonId = resolveDaemonId(server)
            ?: return McpOutcome.Failure(McpError.InvalidRequest("MCP server ${server.serverId} is not bound to a daemon"))
        val params = buildJsonObject { put("server_id", server.serverId) }
        return daemonBridge.callRpc(daemonId, "mcp.initialize", params).toMcpOutcome()
    }

    override suspend fun listTools(server: McpServerEndpoint): McpOutcome<List<McpToolSpec>> {
        val daemonId = resolveDaemonId(server)
            ?: return McpOutcome.Failure(McpError.InvalidRequest("MCP server ${server.serverId} is not bound to a daemon"))
        val params = buildJsonObject { put("server_id", server.serverId) }
        return when (val res = daemonBridge.callRpc(daemonId, "mcp.list_tools", params)) {
            is Outcome.Failure -> McpOutcome.Failure(res.error.toMcpError())
            is Outcome.Success -> {
                val toolsArr = res.value["tools"]?.jsonArray ?: JsonArray(emptyList())
                val specs = toolsArr.mapNotNull { el ->
                    val obj = el as? JsonObject ?: return@mapNotNull null
                    val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val desc = obj["description"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val inputSchema = (obj["input_schema"] ?: obj["inputSchema"]) as? JsonObject
                        ?: JsonObject(emptyMap())
                    val annotations = obj["annotations"] as? JsonObject ?: JsonObject(emptyMap())
                    McpToolSpec(
                        name = name,
                        description = desc,
                        inputSchema = inputSchema,
                        annotations = annotations,
                    )
                }
                McpOutcome.Success(specs)
            }
        }
    }

    override suspend fun callTool(
        server: McpServerEndpoint,
        toolName: String,
        arguments: JsonObject,
    ): McpOutcome<McpCallResult> {
        val daemonId = resolveDaemonId(server)
            ?: return McpOutcome.Failure(McpError.InvalidRequest("MCP server ${server.serverId} is not bound to a daemon"))
        // Enforce TOCTOU digest pinning on the daemon side as well as client side.
        val pinnedDigest = store.mcp.getTool(server.serverId, toolName)?.digest_sha256
        val params = buildJsonObject {
            put("server_id", server.serverId)
            put("tool_name", toolName)
            put("arguments", arguments)
            if (!pinnedDigest.isNullOrBlank()) {
                put("expected_tool_digest", pinnedDigest)
            }
        }
        return when (val res = daemonBridge.callRpc(daemonId, "mcp.call_tool", params)) {
            is Outcome.Failure -> McpOutcome.Failure(res.error.toMcpError())
            is Outcome.Success -> {
                val obj = res.value
                val text = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val structured = obj["structured"] as? JsonObject ?: JsonObject(emptyMap())
                val isError = (obj["isError"] ?: obj["is_error"])?.jsonPrimitive?.booleanOrNull == true
                McpOutcome.Success(McpCallResult(text = text, structured = structured, isError = isError))
            }
        }
    }

    override suspend fun callExtension(
        server: McpServerEndpoint,
        method: String,
        params: JsonObject,
    ): McpOutcome<JsonElement> {
        val daemonId = resolveDaemonId(server)
            ?: return McpOutcome.Failure(McpError.InvalidRequest("MCP server ${server.serverId} is not bound to a daemon"))
        val payload = buildJsonObject {
            put("server_id", server.serverId)
            put("method", method)
            put("params", params)
        }
        return daemonBridge.callRpc(daemonId, "mcp.extension", payload).toMcpOutcome()
    }

    /** Registers or updates a hosted `stdio` MCP server specification on the paired daemon. */
    override suspend fun registerHostedServer(
        daemonId: String,
        serverId: String,
        label: String,
        spec: McpStdioSpec,
        envGrantId: String?,
    ): Outcome<JsonObject> {
        val params = buildJsonObject {
            put("server_id", serverId)
            put("label", label)
            put("transport", McpTransportKind.STDIO.wire)
            put("command", spec.command)
            put("args", JsonArray(spec.args.map(::JsonPrimitive)))
            put("cwd", spec.workingDirectory)
            if (!envGrantId.isNullOrBlank()) put("env_grant_id", envGrantId)
            put("enabled", true)
        }
        return daemonBridge.callRpc(daemonId, "mcp.upsert_server", params)
    }

    override suspend fun removeHostedServer(daemonId: String, serverId: String): Outcome<Unit> {
        val params = buildJsonObject { put("server_id", serverId) }
        return when (val res = daemonBridge.callRpc(daemonId, "mcp.remove_server", params)) {
            is Outcome.Failure -> res
            is Outcome.Success -> Outcome.Success(Unit)
        }
    }
}

/**
 * Routes MCP requests bound to a `kira-daemon` (`daemonId != null`) to [daemonClient], and all direct
 * HTTP or local desktop `stdio` servers to [directClient].
 */
class RoutingMcpClient(
    private val directClient: McpClientPort,
    private val daemonClient: DaemonMcpClient,
    private val store: KiraStore,
) : McpClientPort, DaemonHostedMcpLifecycle by daemonClient {
    override val supportsStdio: Boolean get() = directClient.supportsStdio

    private fun isDaemonBound(server: McpServerEndpoint): Boolean =
        !server.daemonId.isNullOrBlank() || !store.mcp.getServer(server.serverId)?.daemon_id.isNullOrBlank()

    override fun release(serverId: String) {
        directClient.release(serverId)
    }

    override suspend fun initialize(server: McpServerEndpoint): McpOutcome<JsonObject> =
        if (isDaemonBound(server)) daemonClient.initialize(server) else directClient.initialize(server)

    override suspend fun listTools(server: McpServerEndpoint): McpOutcome<List<McpToolSpec>> =
        if (isDaemonBound(server)) daemonClient.listTools(server) else directClient.listTools(server)

    override suspend fun callTool(
        server: McpServerEndpoint,
        toolName: String,
        arguments: JsonObject,
    ): McpOutcome<McpCallResult> =
        if (isDaemonBound(server)) daemonClient.callTool(server, toolName, arguments)
        else directClient.callTool(server, toolName, arguments)

    override suspend fun callExtension(
        server: McpServerEndpoint,
        method: String,
        params: JsonObject,
    ): McpOutcome<JsonElement> =
        if (isDaemonBound(server)) daemonClient.callExtension(server, method, params)
        else directClient.callExtension(server, method, params)

    override suspend fun callStateless(
        server: McpServerEndpoint,
        method: String,
        params: JsonObject,
        name: String?,
        extensions: Set<String>,
    ): McpOutcome<JsonElement> =
        if (isDaemonBound(server)) daemonClient.callExtension(server, method, params)
        else directClient.callStateless(server, method, params, name, extensions)
}
