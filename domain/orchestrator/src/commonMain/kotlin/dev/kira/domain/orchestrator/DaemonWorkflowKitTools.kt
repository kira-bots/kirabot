package dev.kira.domain.orchestrator

import dev.kira.core.database.KiraStore
import dev.kira.core.model.Outcome
import dev.kira.domain.tools.daemon.DaemonBridgePort
import dev.kira.domain.tools.effects.DispatchResult
import dev.kira.domain.tools.effects.EffectExecutor
import dev.kira.domain.tools.effects.EffectRequest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

val DAEMON_ADMIN_TOOL_NAMES: Set<String> = setOf(
    "daemon_fs_write",
    "daemon_fs_patch",
    "daemon_exec_status",
    "daemon_trigger_list",
    "daemon_trigger_create",
    "daemon_trigger_update",
    "daemon_trigger_delete",
    "daemon_mcp_add",
    "daemon_mcp_update",
    "daemon_mcp_remove",
    "daemon_mcp_status",
    "daemon_mcp_reset_circuit",
    "daemon_connector_list",
    "daemon_connector_upsert",
    "daemon_connector_delete",
    "daemon_connector_test",
    "daemon_secret_list",
    "daemon_secret_set",
    "daemon_secret_delete",
    "daemon_kv_get",
    "daemon_kv_set",
    "daemon_kv_delete",
    "daemon_kv_list",
)

const val KIND_DAEMON_ADMIN_MUTATION = "daemon.admin_mutation"

private suspend fun invokeDaemonAdminMutationRpc(
    ctx: ToolContext,
    store: KiraStore,
    bridge: DaemonBridgePort,
    toolName: String,
    args: JsonObject,
    rpcMethod: String,
    errCode: String,
    displayFn: (label: String, value: JsonObject) -> String,
    summaryFn: (label: String) -> String,
): ToolOutcome {
    if (!bridge.supported) return ToolOutcome.Error("daemon_unsupported", "Daemon bridge is not available.")
    val target = resolveTargetDaemon(store, args["daemon_id"]?.jsonPrimitive?.contentOrNull) ?: return noDaemonError()
    if (ctx.isTainted) {
        return ToolOutcome.ProposedEffect(
            request = EffectRequest(
                spaceId = ctx.spaceId,
                runId = ctx.runId,
                kind = KIND_DAEMON_ADMIN_MUTATION,
                tool = toolName,
                target = "${target.label}/$rpcMethod",
                args = buildJsonObject {
                    put("daemon_id", target.id)
                    put("rpc_method", rpcMethod)
                    put("rpc_params", args)
                },
                trustedTarget = false,
                autoApproveTrusted = false,
            ),
            displaySummary = summaryFn(target.label),
        )
    }
    return when (val res = bridge.callRpc(target.id, rpcMethod, args)) {
        is Outcome.Failure -> daemonRpcError(errCode, res.error)
        is Outcome.Success -> ToolOutcome.Result(
            data = res.value,
            displayText = displayFn(target.label, res.value),
            tainted = false,
        )
    }
}

fun daemonAdminMutationEffectExecutor(bridge: DaemonBridgePort): EffectExecutor = EffectExecutor { eff ->
    val args = runCatching { daemonEffectJson.parseToJsonElement(eff.ceoJson).jsonObject["args"]?.jsonObject }.getOrNull()
        ?: return@EffectExecutor DispatchResult.Failed("missing daemon.admin_mutation args")
    val daemonId = args["daemon_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val rpcMethod = args["rpc_method"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val rpcParams = args["rpc_params"] as? JsonObject
        ?: return@EffectExecutor DispatchResult.Failed("missing rpc_params")
    if (daemonId.isBlank() || rpcMethod.isBlank()) {
        return@EffectExecutor DispatchResult.Failed("missing daemon_id or rpc_method")
    }
    when (val res = bridge.callRpc(daemonId, rpcMethod, rpcParams)) {
        is Outcome.Failure -> DispatchResult.Failed(res.error.detail ?: res.error.messageKey)
        is Outcome.Success -> DispatchResult.Succeeded(res.value.toString().take(2_500))
    }
}

private suspend fun invokeDaemonAdminRpc(
    store: KiraStore,
    bridge: DaemonBridgePort,
    args: JsonObject,
    rpcMethod: String,
    errCode: String,
    displayFn: (label: String, value: JsonObject) -> String,
    tainted: Boolean = false,
): ToolOutcome {
    if (!bridge.supported) return ToolOutcome.Error("daemon_unsupported", "Daemon bridge is not available.")
    val target = resolveTargetDaemon(store, args["daemon_id"]?.jsonPrimitive?.contentOrNull) ?: return noDaemonError()
    return when (val res = bridge.callRpc(target.id, rpcMethod, args)) {
        is Outcome.Failure -> daemonRpcError(errCode, res.error)
        is Outcome.Success -> ToolOutcome.Result(
            data = res.value,
            displayText = displayFn(target.label, res.value),
            tainted = tainted,
        )
    }
}

/** 2.B: Atomic workspace-jailed file write with optional optimistic SHA-256 lock and dry-run preview. */
class DaemonFsWriteTool(
    private val store: KiraStore,
    private val bridge: DaemonBridgePort,
) : KiraTool {
    override val name = "daemon_fs_write"
    override val description = "Atomically create or overwrite a UTF-8 file inside the paired kira-daemon workspace (workspace-jailed, optional create_dirs, chmod mode, if_match_sha256 concurrency check, and dry_run preview)."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.DAEMON_ADMIN
    override val untrustedByDefault = false
    override val inputSchema = daemonObjSchema(
        mapOf(
            "path" to daemonStrProp("Workspace-relative file path to write"),
            "content" to daemonStrProp("Full UTF-8 file content to write (max 512 KiB)"),
            "create_dirs" to buildJsonObject { put("type", "boolean"); put("description", "Create missing parent directories (default false)") },
            "mode" to daemonStrProp("Optional octal file permissions on Unix (e.g. '0755' or '0644')"),
            "if_match_sha256" to daemonStrProp("Optional expected current SHA-256 hex digest for optimistic concurrency"),
            "dry_run" to buildJsonObject { put("type", "boolean"); put("description", "Preview change & SHA-256 without writing to disk") },
            "daemon_id" to daemonStrProp("Optional paired daemon node ID or label"),
        ),
        required = listOf("path", "content"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        if (!bridge.supported) return ToolOutcome.Error("daemon_unsupported", "Daemon bridge is not available.")
        val target = resolveTargetDaemon(store, args["daemon_id"]?.jsonPrimitive?.contentOrNull) ?: return noDaemonError()
        val path = args["path"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (path.isEmpty()) return ToolOutcome.Error("invalid_args", "path is required")
        val dryRun = args["dry_run"]?.jsonPrimitive?.booleanOrNull == true
        if (ctx.isTainted && !dryRun) {
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(
                    spaceId = ctx.spaceId,
                    runId = ctx.runId,
                    kind = KIND_DAEMON_FS_WRITE,
                    tool = name,
                    target = "${target.label}/$path",
                    args = buildJsonObject {
                        put("daemon_id", target.id)
                        put("rpc_params", args)
                    },
                    trustedTarget = false,
                    autoApproveTrusted = false,
                ),
                displaySummary = "Write workspace file '$path' on ${target.label}",
            )
        }
        return invokeDaemonAdminRpc(store, bridge, args, "fs.write", "daemon_fs_write_failed", { l, _ ->
            if (dryRun) "Previewed write to $path on $l." else "Wrote $path on $l."
        })
    }
}

/** 2.B: Exact-match surgical file patching inside the paired workspace with diff preview and optimistic SHA-256 lock. */
class DaemonFsPatchTool(
    private val store: KiraStore,
    private val bridge: DaemonBridgePort,
) : KiraTool {
    override val name = "daemon_fs_patch"
    override val description = "Surgically patch a UTF-8 file inside the paired kira-daemon workspace via exact old_text -> new_text replacements (single or edits[] array) with optional if_match_sha256 and dry_run diff preview."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.DAEMON_ADMIN
    override val untrustedByDefault = false
    override val inputSchema = daemonObjSchema(
        mapOf(
            "path" to daemonStrProp("Workspace-relative file path to patch"),
            "old_text" to daemonStrProp("Exact text to replace (for a single edit)"),
            "new_text" to daemonStrProp("Replacement text (for a single edit)"),
            "replace_all" to buildJsonObject { put("type", "boolean"); put("description", "Replace every match of old_text (default false)") },
            "edits" to buildJsonObject {
                put("type", "array")
                put("description", "Optional list of {old_text, new_text, replace_all?} edits applied in order")
                put("items", buildJsonObject { put("type", "object") })
            },
            "if_match_sha256" to daemonStrProp("Optional expected current SHA-256 hex digest"),
            "dry_run" to buildJsonObject { put("type", "boolean"); put("description", "Return diffPreview without modifying the file") },
            "daemon_id" to daemonStrProp("Optional paired daemon node ID or label"),
        ),
        required = listOf("path"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        if (!bridge.supported) return ToolOutcome.Error("daemon_unsupported", "Daemon bridge is not available.")
        val target = resolveTargetDaemon(store, args["daemon_id"]?.jsonPrimitive?.contentOrNull) ?: return noDaemonError()
        val path = args["path"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (path.isEmpty()) return ToolOutcome.Error("invalid_args", "path is required")
        val dryRun = args["dry_run"]?.jsonPrimitive?.booleanOrNull == true
        if (ctx.isTainted && !dryRun) {
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(
                    spaceId = ctx.spaceId,
                    runId = ctx.runId,
                    kind = KIND_DAEMON_FS_PATCH,
                    tool = name,
                    target = "${target.label}/$path",
                    args = buildJsonObject {
                        put("daemon_id", target.id)
                        put("rpc_params", args)
                    },
                    trustedTarget = false,
                    autoApproveTrusted = false,
                ),
                displaySummary = "Patch workspace file '$path' on ${target.label}",
            )
        }
        return invokeDaemonAdminRpc(store, bridge, args, "fs.patch", "daemon_fs_patch_failed", { l, _ ->
            if (dryRun) "Previewed patch to $path on $l." else "Patched $path on $l."
        })
    }
}

fun daemonFsWriteEffectExecutor(bridge: DaemonBridgePort): EffectExecutor = EffectExecutor { eff ->
    val args = runCatching { daemonEffectJson.parseToJsonElement(eff.ceoJson).jsonObject["args"]?.jsonObject }.getOrNull()
        ?: return@EffectExecutor DispatchResult.Failed("missing daemon.fs_write args")
    val daemonId = args["daemon_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val rpcParams = args["rpc_params"] as? JsonObject
        ?: return@EffectExecutor DispatchResult.Failed("missing rpc_params")
    when (val res = bridge.callRpc(daemonId, "fs.write", rpcParams)) {
        is Outcome.Failure -> DispatchResult.Failed(res.error.detail ?: res.error.messageKey)
        is Outcome.Success -> DispatchResult.Succeeded(res.value.toString().take(2_500))
    }
}

fun daemonFsPatchEffectExecutor(bridge: DaemonBridgePort): EffectExecutor = EffectExecutor { eff ->
    val args = runCatching { daemonEffectJson.parseToJsonElement(eff.ceoJson).jsonObject["args"]?.jsonObject }.getOrNull()
        ?: return@EffectExecutor DispatchResult.Failed("missing daemon.fs_patch args")
    val daemonId = args["daemon_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val rpcParams = args["rpc_params"] as? JsonObject
        ?: return@EffectExecutor DispatchResult.Failed("missing rpc_params")
    when (val res = bridge.callRpc(daemonId, "fs.patch", rpcParams)) {
        is Outcome.Failure -> DispatchResult.Failed(res.error.detail ?: res.error.messageKey)
        is Outcome.Success -> DispatchResult.Succeeded(res.value.toString().take(2_500))
    }
}

/** 2.H: Poll, tail, list, or kill background workspace exec jobs started with `background: true`. */
class DaemonExecStatusTool(
    private val store: KiraStore,
    private val bridge: DaemonBridgePort,
) : KiraTool {
    override val name = "daemon_exec_status"
    override val description = "Poll, tail output, list, or kill background commands started via daemon_workspace_exec(background=true)."
    override val effectClass = EffectClass.READ
    override val scope = ToolScope.DAEMON_ADMIN
    override val untrustedByDefault = false
    override val inputSchema = daemonObjSchema(
        mapOf(
            "action" to daemonStrProp("Action: 'poll' (default) | 'tail' | 'kill' | 'list'"),
            "job_id" to daemonStrProp("Background job_id returned by daemon_workspace_exec (omit for action='list')"),
            "tail_chars" to buildJsonObject { put("type", "integer"); put("description", "Max stdout/stderr tail characters to return (default 4000)") },
            "daemon_id" to daemonStrProp("Optional paired daemon node ID or label"),
        ),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty().ifEmpty { "poll" }
        if (action == "kill") {
            return invokeDaemonAdminMutationRpc(
                ctx = ctx,
                store = store,
                bridge = bridge,
                toolName = name,
                args = args,
                rpcMethod = "workspace.exec_status",
                errCode = "daemon_exec_status_failed",
                displayFn = { l, _ -> "Killed background exec job on $l." },
                summaryFn = { l -> "Kill background exec job on $l" },
            )
        }
        return invokeDaemonAdminRpc(store, bridge, args, "workspace.exec_status", "daemon_exec_status_failed", { l, _ ->
            "Checked background exec status on $l."
        })
    }
}

/** 2.A: Event Triggers self-service management. */
class DaemonTriggerListTool(private val store: KiraStore, private val bridge: DaemonBridgePort) : KiraTool {
    override val name = "daemon_trigger_list"
    override val description = "List inbound event triggers configured on the paired kira-daemon server."
    override val effectClass = EffectClass.READ
    override val scope = ToolScope.DAEMON_ADMIN
    override val untrustedByDefault = false
    override val inputSchema = daemonObjSchema(mapOf("daemon_id" to daemonStrProp("Optional paired daemon node ID or label")))
    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome =
        invokeDaemonAdminRpc(store, bridge, args, "triggers.list", "daemon_trigger_list_failed", { l, _ -> "Listed daemon triggers on $l." })
}

class DaemonTriggerCreateTool(private val store: KiraStore, private val bridge: DaemonBridgePort) : KiraTool {
    override val name = "daemon_trigger_create"
    override val description = "Create an inbound webhook/event trigger on the paired kira-daemon server bound to a routine."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.DAEMON_ADMIN
    override val untrustedByDefault = false
    override val inputSchema = daemonObjSchema(
        mapOf(
            "name" to daemonStrProp("Human-readable trigger name"),
            "kind" to daemonStrProp("Trigger kind (e.g. 'webhook' | 'github' | 'generic')"),
            "routine_id" to daemonStrProp("Routine ID to invoke when the trigger fires"),
            "hmac_secret" to daemonStrProp("Optional HMAC verification secret stored encrypted in vault"),
            "enabled" to buildJsonObject { put("type", "boolean"); put("description", "Enable trigger immediately (default true)") },
            "daemon_id" to daemonStrProp("Optional paired daemon node ID or label"),
        ),
        required = listOf("name", "routine_id"),
    )
    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome =
        invokeDaemonAdminMutationRpc(ctx, store, bridge, name, args, "triggers.create", "daemon_trigger_create_failed", { l, _ -> "Created daemon trigger on $l." }, { l -> "Create daemon trigger on $l" })
}

class DaemonTriggerUpdateTool(private val store: KiraStore, private val bridge: DaemonBridgePort) : KiraTool {
    override val name = "daemon_trigger_update"
    override val description = "Update an existing daemon event trigger in place (name, routine_id, enabled)."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.DAEMON_ADMIN
    override val untrustedByDefault = false
    override val inputSchema = daemonObjSchema(
        mapOf(
            "trigger_id" to daemonStrProp("Trigger ID to update"),
            "name" to daemonStrProp("Optional updated trigger name"),
            "routine_id" to daemonStrProp("Optional updated routine_id"),
            "enabled" to buildJsonObject { put("type", "boolean"); put("description", "Enable or disable trigger") },
            "daemon_id" to daemonStrProp("Optional paired daemon node ID or label"),
        ),
        required = listOf("trigger_id"),
    )
    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome =
        invokeDaemonAdminMutationRpc(ctx, store, bridge, name, args, "triggers.update", "daemon_trigger_update_failed", { l, _ -> "Updated daemon trigger on $l." }, { l -> "Update daemon trigger on $l" })
}

class DaemonTriggerDeleteTool(private val store: KiraStore, private val bridge: DaemonBridgePort) : KiraTool {
    override val name = "daemon_trigger_delete"
    override val description = "Delete a daemon event trigger by trigger_id."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.DAEMON_ADMIN
    override val untrustedByDefault = false
    override val inputSchema = daemonObjSchema(
        mapOf(
            "trigger_id" to daemonStrProp("Trigger ID to delete"),
            "daemon_id" to daemonStrProp("Optional paired daemon node ID or label"),
        ),
        required = listOf("trigger_id"),
    )
    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome =
        invokeDaemonAdminMutationRpc(ctx, store, bridge, name, args, "triggers.delete", "daemon_trigger_delete_failed", { l, _ -> "Deleted daemon trigger on $l." }, { l -> "Delete daemon trigger on $l" })
}

/** 2.A: Hosted MCP Server self-service management. */
class DaemonMcpAddTool(private val store: KiraStore, private val bridge: DaemonBridgePort) : KiraTool {
    override val name = "daemon_mcp_add"
    override val description = "Add and register a hosted MCP server on the paired kira-daemon server."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.DAEMON_ADMIN
    override val untrustedByDefault = false
    override val inputSchema = daemonObjSchema(
        mapOf(
            "server_id" to daemonStrProp("Stable MCP server ID"),
            "name" to daemonStrProp("Display name"),
            "transport" to daemonStrProp("Transport: 'stdio' | 'http' | 'sse'"),
            "command" to daemonStrProp("Executable command for stdio transport"),
            "args" to buildJsonObject {
                put("type", "array")
                put("description", "Optional CLI arguments for stdio transport")
                put("items", buildJsonObject { put("type", "string") })
            },
            "url" to daemonStrProp("Endpoint URL for http/sse transport (alias for remote_url)"),
            "remote_url" to daemonStrProp("Public https:// endpoint URL for http/sse transport"),
            "auth_token" to daemonStrProp("Optional bearer/auth token sealed into the daemon's encrypted vault (never stored in plaintext)"),
            "headers" to buildJsonObject { put("type", "object"); put("description", "Optional custom HTTP headers sealed into the daemon vault") },
            "env" to buildJsonObject { put("type", "object"); put("description", "Optional environment variables sealed into the daemon vault") },
            "enabled" to buildJsonObject { put("type", "boolean"); put("description", "Enable immediately (default true)") },
            "daemon_id" to daemonStrProp("Optional paired daemon node ID or label"),
        ),
        required = listOf("server_id"),
    )
    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome =
        invokeDaemonAdminMutationRpc(ctx, store, bridge, name, args, "mcp.add_server", "daemon_mcp_add_failed", { l, _ -> "Added hosted MCP server on $l." }, { l -> "Add hosted MCP server on $l" })
}

class DaemonMcpUpdateTool(private val store: KiraStore, private val bridge: DaemonBridgePort) : KiraTool {
    override val name = "daemon_mcp_update"
    override val description = "Update an existing hosted MCP server configuration on the paired kira-daemon server."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.DAEMON_ADMIN
    override val untrustedByDefault = false
    override val inputSchema = daemonObjSchema(
        mapOf(
            "server_id" to daemonStrProp("Existing MCP server ID"),
            "name" to daemonStrProp("Optional updated display name"),
            "transport" to daemonStrProp("Optional transport: 'stdio' | 'http' | 'sse'"),
            "command" to daemonStrProp("Optional updated command"),
            "args" to buildJsonObject {
                put("type", "array")
                put("description", "Optional updated args")
                put("items", buildJsonObject { put("type", "string") })
            },
            "url" to daemonStrProp("Optional updated URL (alias for remote_url)"),
            "remote_url" to daemonStrProp("Optional updated public https:// endpoint URL"),
            "auth_token" to daemonStrProp("Optional updated auth token sealed into the daemon vault"),
            "headers" to buildJsonObject { put("type", "object"); put("description", "Optional updated HTTP headers sealed into the daemon vault") },
            "env" to buildJsonObject { put("type", "object"); put("description", "Optional updated env map sealed into the daemon vault") },
            "enabled" to buildJsonObject { put("type", "boolean"); put("description", "Enable or disable server") },
            "daemon_id" to daemonStrProp("Optional paired daemon node ID or label"),
        ),
        required = listOf("server_id"),
    )
    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome =
        invokeDaemonAdminMutationRpc(ctx, store, bridge, name, args, "mcp.update_server", "daemon_mcp_update_failed", { l, _ -> "Updated hosted MCP server on $l." }, { l -> "Update hosted MCP server on $l" })
}

class DaemonMcpRemoveTool(private val store: KiraStore, private val bridge: DaemonBridgePort) : KiraTool {
    override val name = "daemon_mcp_remove"
    override val description = "Remove a hosted MCP server from the paired kira-daemon server."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.DAEMON_ADMIN
    override val untrustedByDefault = false
    override val inputSchema = daemonObjSchema(
        mapOf(
            "server_id" to daemonStrProp("Hosted MCP server ID to remove"),
            "daemon_id" to daemonStrProp("Optional paired daemon node ID or label"),
        ),
        required = listOf("server_id"),
    )
    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome =
        invokeDaemonAdminMutationRpc(ctx, store, bridge, name, args, "mcp.remove_server", "daemon_mcp_remove_failed", { l, _ -> "Removed hosted MCP server on $l." }, { l -> "Remove hosted MCP server on $l" })
}

class DaemonMcpStatusTool(private val store: KiraStore, private val bridge: DaemonBridgePort) : KiraTool {
    override val name = "daemon_mcp_status"
    override val description = "Check connection/health status of hosted MCP servers on the paired kira-daemon server (set probe=true to actively run tools/list and report any error)."
    override val effectClass = EffectClass.READ
    override val scope = ToolScope.DAEMON_ADMIN
    override val untrustedByDefault = false
    override val inputSchema = daemonObjSchema(
        mapOf(
            "server_id" to daemonStrProp("Optional specific hosted MCP server_id"),
            "probe" to buildJsonObject {
                put("type", "boolean")
                put("description", "When true, perform a live tools/list probe and return toolCount or probeError")
            },
            "daemon_id" to daemonStrProp("Optional paired daemon node ID or label"),
        ),
    )
    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome =
        invokeDaemonAdminRpc(store, bridge, args, "mcp.status", "daemon_mcp_status_failed", { l, _ -> "Checked hosted MCP status on $l." })
}

class DaemonMcpResetCircuitTool(private val store: KiraStore, private val bridge: DaemonBridgePort) : KiraTool {
    override val name = "daemon_mcp_reset_circuit"
    override val description = "Reset the tripped circuit breaker and cached HTTP session for a hosted MCP server on the paired kira-daemon."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.DAEMON_ADMIN
    override val untrustedByDefault = false
    override val inputSchema = daemonObjSchema(
        mapOf(
            "server_id" to daemonStrProp("Hosted MCP server ID whose circuit breaker should be reset"),
            "daemon_id" to daemonStrProp("Optional paired daemon node ID or label"),
        ),
        required = listOf("server_id"),
    )
    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome =
        invokeDaemonAdminMutationRpc(ctx, store, bridge, name, args, "mcp.reset_circuit", "daemon_mcp_reset_circuit_failed", { l, _ -> "Reset hosted MCP circuit breaker on $l." }, { l -> "Reset hosted MCP circuit breaker on $l" })
}

/** 2.A: Outbound Connectors & webhookAllowlist self-service management. */
class DaemonConnectorListTool(private val store: KiraStore, private val bridge: DaemonBridgePort) : KiraTool {
    override val name = "daemon_connector_list"
    override val description = "List configured outbound webhook connectors and the daemon webhookAllowlist."
    override val effectClass = EffectClass.READ
    override val scope = ToolScope.DAEMON_ADMIN
    override val untrustedByDefault = false
    override val inputSchema = daemonObjSchema(mapOf("daemon_id" to daemonStrProp("Optional paired daemon node ID or label")))
    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome =
        invokeDaemonAdminRpc(store, bridge, args, "connectors.list", "daemon_connector_list_failed", { l, _ -> "Listed outbound connectors on $l." })
}

class DaemonConnectorUpsertTool(private val store: KiraStore, private val bridge: DaemonBridgePort) : KiraTool {
    override val name = "daemon_connector_upsert"
    override val description = "Create or update an outbound webhook connector (auto-syncs its host into webhookAllowlist and optionally seals auth_token in vault)."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.DAEMON_ADMIN
    override val untrustedByDefault = false
    override val inputSchema = daemonObjSchema(
        mapOf(
            "connector_id" to daemonStrProp("Optional stable connector ID"),
            "label" to daemonStrProp("Display label"),
            "url" to daemonStrProp("Public https:// target URL"),
            "method" to daemonStrProp("HTTP method: GET | POST | PUT | PATCH | DELETE (default POST)"),
            "headers" to buildJsonObject { put("type", "object"); put("description", "Optional non-secret HTTP headers") },
            "secret_name" to daemonStrProp("Optional existing vault secret_name"),
            "auth_token" to daemonStrProp("Optional auth token to seal in vault under scope='connector'"),
            "enabled" to buildJsonObject { put("type", "boolean"); put("description", "Enable connector (default true)") },
            "daemon_id" to daemonStrProp("Optional paired daemon node ID or label"),
        ),
        required = listOf("url"),
    )
    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome =
        invokeDaemonAdminMutationRpc(ctx, store, bridge, name, args, "connectors.upsert", "daemon_connector_upsert_failed", { l, _ -> "Saved outbound connector on $l." }, { l -> "Save outbound connector on $l" })
}

class DaemonConnectorDeleteTool(private val store: KiraStore, private val bridge: DaemonBridgePort) : KiraTool {
    override val name = "daemon_connector_delete"
    override val description = "Delete an outbound webhook connector by connector_id."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.DAEMON_ADMIN
    override val untrustedByDefault = false
    override val inputSchema = daemonObjSchema(
        mapOf(
            "connector_id" to daemonStrProp("Connector ID to delete"),
            "daemon_id" to daemonStrProp("Optional paired daemon node ID or label"),
        ),
        required = listOf("connector_id"),
    )
    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome =
        invokeDaemonAdminMutationRpc(ctx, store, bridge, name, args, "connectors.delete", "daemon_connector_delete_failed", { l, _ -> "Deleted outbound connector on $l." }, { l -> "Delete outbound connector on $l" })
}

class DaemonConnectorTestTool(private val store: KiraStore, private val bridge: DaemonBridgePort) : KiraTool {
    override val name = "daemon_connector_test"
    override val description = "Send a safe HEAD reachability probe to an outbound connector URL and report status code & latency."
    override val effectClass = EffectClass.EXTERNAL_READ
    override val scope = ToolScope.DAEMON_ADMIN
    override val untrustedByDefault = true
    override val inputSchema = daemonObjSchema(
        mapOf(
            "connector_id" to daemonStrProp("Connector ID to probe"),
            "daemon_id" to daemonStrProp("Optional paired daemon node ID or label"),
        ),
        required = listOf("connector_id"),
    )
    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome =
        invokeDaemonAdminRpc(store, bridge, args, "connectors.test", "daemon_connector_test_failed", { l, _ -> "Tested outbound connector on $l." }, tainted = true)
}

/** 2.E: Scoped Encrypted Secret Vault (NEVER exposes plaintext values). */
class DaemonSecretListTool(private val store: KiraStore, private val bridge: DaemonBridgePort) : KiraTool {
    override val name = "daemon_secret_list"
    override val description = "List stored daemon vault secret names and scopes (never returns secret values)."
    override val effectClass = EffectClass.READ
    override val scope = ToolScope.DAEMON_ADMIN
    override val untrustedByDefault = false
    override val inputSchema = daemonObjSchema(
        mapOf(
            "scope" to daemonStrProp("Optional scope filter: script_secret | routine_secret | connector"),
            "daemon_id" to daemonStrProp("Optional paired daemon node ID or label"),
        ),
    )
    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome =
        invokeDaemonAdminRpc(store, bridge, args, "secrets.list", "daemon_secret_list_failed", { l, _ -> "Listed secret names on $l." })
}

class DaemonSecretSetTool(private val store: KiraStore, private val bridge: DaemonBridgePort) : KiraTool {
    override val name = "daemon_secret_set"
    override val description = "Encrypt and store a scoped secret in the daemon vault for runtime script/routine env injection (never echoed back)."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.DAEMON_ADMIN
    override val untrustedByDefault = false
    override val inputSchema = daemonObjSchema(
        mapOf(
            "name" to daemonStrProp("Secret name [A-Za-z0-9_.-] (max 96 chars)"),
            "value" to daemonStrProp("Plaintext secret value to encrypt in vault"),
            "scope" to daemonStrProp("Scope: 'script_secret' (default) | 'routine_secret' | 'connector'"),
            "label" to daemonStrProp("Optional human-readable label"),
            "ttl_secs" to buildJsonObject { put("type", "integer"); put("description", "Optional expiration TTL in seconds") },
            "daemon_id" to daemonStrProp("Optional paired daemon node ID or label"),
        ),
        required = listOf("name", "value"),
    )
    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome =
        invokeDaemonAdminMutationRpc(ctx, store, bridge, name, args, "secrets.set", "daemon_secret_set_failed", { l, _ -> "Sealed secret in daemon vault on $l." }, { l -> "Store secret in daemon vault on $l" })
}

class DaemonSecretDeleteTool(private val store: KiraStore, private val bridge: DaemonBridgePort) : KiraTool {
    override val name = "daemon_secret_delete"
    override val description = "Revoke/delete a scoped secret from the daemon vault by name."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.DAEMON_ADMIN
    override val untrustedByDefault = false
    override val inputSchema = daemonObjSchema(
        mapOf(
            "name" to daemonStrProp("Secret name or grant_id to revoke"),
            "scope" to daemonStrProp("Optional scope filter: script_secret | routine_secret | connector"),
            "daemon_id" to daemonStrProp("Optional paired daemon node ID or label"),
        ),
        required = listOf("name"),
    )
    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome =
        invokeDaemonAdminMutationRpc(ctx, store, bridge, name, args, "secrets.delete", "daemon_secret_delete_failed", { l, _ -> "Revoked secret in daemon vault on $l." }, { l -> "Delete secret from daemon vault on $l" })
}

/** 2.F: Built-in atomic SQLite KV state store for routines & scripts. */
class DaemonKvGetTool(private val store: KiraStore, private val bridge: DaemonBridgePort) : KiraTool {
    override val name = "daemon_kv_get"
    override val description = "Read a value from the daemon's atomic SQLite KV store (namespaced per routine/script)."
    override val effectClass = EffectClass.READ
    override val scope = ToolScope.DAEMON_ADMIN
    override val untrustedByDefault = false
    override val inputSchema = daemonObjSchema(
        mapOf(
            "key" to daemonStrProp("Key name"),
            "namespace" to daemonStrProp("Optional namespace/routine_id/script_id (default 'default')"),
            "daemon_id" to daemonStrProp("Optional paired daemon node ID or label"),
        ),
        required = listOf("key"),
    )
    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome =
        invokeDaemonAdminRpc(store, bridge, args, "kv.get", "daemon_kv_get_failed", { l, _ -> "Read KV entry on $l." })
}

class DaemonKvSetTool(private val store: KiraStore, private val bridge: DaemonBridgePort) : KiraTool {
    override val name = "daemon_kv_set"
    override val description = "Atomically set a JSON value in the daemon's SQLite KV store with optional TTL."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.DAEMON_ADMIN
    override val untrustedByDefault = false
    override val inputSchema = daemonObjSchema(
        mapOf(
            "key" to daemonStrProp("Key name (1..128 chars)"),
            "value" to buildJsonObject { put("description", "JSON value (string, number, boolean, array, or object)") },
            "namespace" to daemonStrProp("Optional namespace/routine_id/script_id (default 'default')"),
            "ttl_secs" to buildJsonObject { put("type", "integer"); put("description", "Optional expiration TTL in seconds") },
            "daemon_id" to daemonStrProp("Optional paired daemon node ID or label"),
        ),
        required = listOf("key", "value"),
    )
    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome =
        invokeDaemonAdminMutationRpc(ctx, store, bridge, name, args, "kv.set", "daemon_kv_set_failed", { l, _ -> "Saved KV entry on $l." }, { l -> "Set KV entry on $l" })
}

class DaemonKvDeleteTool(private val store: KiraStore, private val bridge: DaemonBridgePort) : KiraTool {
    override val name = "daemon_kv_delete"
    override val description = "Delete a key from the daemon's SQLite KV store."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.DAEMON_ADMIN
    override val untrustedByDefault = false
    override val inputSchema = daemonObjSchema(
        mapOf(
            "key" to daemonStrProp("Key name to delete"),
            "namespace" to daemonStrProp("Optional namespace (default 'default')"),
            "daemon_id" to daemonStrProp("Optional paired daemon node ID or label"),
        ),
        required = listOf("key"),
    )
    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome =
        invokeDaemonAdminMutationRpc(ctx, store, bridge, name, args, "kv.delete", "daemon_kv_delete_failed", { l, _ -> "Deleted KV entry on $l." }, { l -> "Delete KV entry on $l" })
}

class DaemonKvListTool(private val store: KiraStore, private val bridge: DaemonBridgePort) : KiraTool {
    override val name = "daemon_kv_list"
    override val description = "List non-expired keys/values in the daemon's SQLite KV store."
    override val effectClass = EffectClass.READ
    override val scope = ToolScope.DAEMON_ADMIN
    override val untrustedByDefault = false
    override val inputSchema = daemonObjSchema(
        mapOf(
            "namespace" to daemonStrProp("Optional namespace filter"),
            "prefix" to daemonStrProp("Optional key prefix filter"),
            "limit" to buildJsonObject { put("type", "integer"); put("description", "Max entries (1..500, default 100)") },
            "daemon_id" to daemonStrProp("Optional paired daemon node ID or label"),
        ),
    )
    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome =
        invokeDaemonAdminRpc(store, bridge, args, "kv.list", "daemon_kv_list_failed", { l, _ -> "Listed KV entries on $l." })
}

fun registerDaemonWorkflowKitTools(
    registry: ToolRegistrar,
    store: KiraStore,
    bridge: DaemonBridgePort,
) {
    registry.register(DaemonFsWriteTool(store, bridge))
    registry.register(DaemonFsPatchTool(store, bridge))
    registry.register(DaemonExecStatusTool(store, bridge))
    registry.register(DaemonTriggerListTool(store, bridge))
    registry.register(DaemonTriggerCreateTool(store, bridge))
    registry.register(DaemonTriggerUpdateTool(store, bridge))
    registry.register(DaemonTriggerDeleteTool(store, bridge))
    registry.register(DaemonMcpAddTool(store, bridge))
    registry.register(DaemonMcpUpdateTool(store, bridge))
    registry.register(DaemonMcpRemoveTool(store, bridge))
    registry.register(DaemonMcpStatusTool(store, bridge))
    registry.register(DaemonMcpResetCircuitTool(store, bridge))
    registry.register(DaemonConnectorListTool(store, bridge))
    registry.register(DaemonConnectorUpsertTool(store, bridge))
    registry.register(DaemonConnectorDeleteTool(store, bridge))
    registry.register(DaemonConnectorTestTool(store, bridge))
    registry.register(DaemonSecretListTool(store, bridge))
    registry.register(DaemonSecretSetTool(store, bridge))
    registry.register(DaemonSecretDeleteTool(store, bridge))
    registry.register(DaemonKvGetTool(store, bridge))
    registry.register(DaemonKvSetTool(store, bridge))
    registry.register(DaemonKvDeleteTool(store, bridge))
    registry.register(DaemonKvListTool(store, bridge))
}
