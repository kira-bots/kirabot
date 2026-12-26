package dev.kira.app

import dev.kira.app.di.KiraRuntime
import dev.kira.core.logging.KiraLog
import dev.kira.core.logging.LogCategory
import dev.kira.core.logging.LogLevel
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.mcp.core.McpStdioSpec
import dev.kira.mcp.core.McpToolPolicyKind
import dev.kira.ui.mcp.McpConnectInput
import dev.kira.ui.mcp.McpConnectProblem
import dev.kira.ui.mcp.McpConnectUi
import dev.kira.ui.mcp.McpLocalInput
import dev.kira.ui.mcp.McpServerUi
import dev.kira.ui.mcp.McpToolUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Coordinates MCP Hub server connection (remote OAuth/header and local stdio), tool refresh,
 * disable/re-enable/unquarantine, tool policies, digest approvals, trust, and server removal.
 */
internal class McpHubCoordinator(
    private val controller: KiraAppController,
) {
    private val mcpBusyServerIds = MutableStateFlow<Set<String>>(emptySet())
    private var mcpConnectJob: Job? = null

    fun openMcpConnect() {
        val rt = controller.runtime ?: return
        val stdio = rt.mcpService.stdioSupported
        controller._ui.update { it.copy(mcpConnect = it.mcpConnect ?: McpConnectUi(stdioSupported = stdio)) }
    }

    /** Adds a remote MCP server, signing in through the browser when it asks (#55). */
    fun connectMcpServer(input: McpConnectInput, donePage: String) {
        val rt = controller.runtime ?: return
        if (mcpConnectJob?.isActive == true) return
        input.local?.let { local ->
            connectLocalMcpServer(rt, input.name, local)
            return
        }
        controller._ui.update { it.copy(mcpConnect = McpConnectUi(busy = true, stdioSupported = rt.mcpService.stdioSupported)) }
        mcpConnectJob = controller.scope.launch {
            val result = try {
                rt.mcpConnect.connect(input.name, input.address, input.token.ifEmpty { null }, controller.oauthBrowser(), donePage)
            } catch (e: CancellationException) {
                controller._ui.update { s -> s.copy(mcpConnect = s.mcpConnect?.let { McpConnectUi(problem = McpConnectProblem.CANCELLED) }) }
                throw e
            }
            when (result) {
                is McpConnectFlow.Result.Connected -> {
                    rt.mcpService.syncToolsInto(rt.toolRegistry)
                    controller.refreshAll()
                    controller._ui.update { it.copy(mcpConnect = null) }
                }
                is McpConnectFlow.Result.Failed -> {
                    rt.logs.log(LogLevel.INFO, "mcp", "connect stopped: ${result.reason} ${result.detail.orEmpty()}".trim())
                    val problem = result.reason.toMcpProblem()
                    controller._ui.update { s -> s.copy(mcpConnect = s.mcpConnect?.let { McpConnectUi(problem = problem, stdioSupported = it.stdioSupported) }) }
                }
            }
        }
    }

    /**
     * Adds a local server started on this computer (X-02, AT-MCP-03, #99). It is kept only when it starts and lists
     * its tools; otherwise it is removed again with its stored variables.
     */
    private fun connectLocalMcpServer(rt: KiraRuntime, name: String, local: McpLocalInput) {
        fun stopWith(problem: McpConnectProblem) =
            controller._ui.update { s -> s.copy(mcpConnect = s.mcpConnect?.let { McpConnectUi(problem = problem, stdioSupported = true) }) }
        val env = local.parseVariables()?.takeIf { vars -> vars.keys.all(McpStdioSpec::isValidEnvName) }
            ?: return stopWith(McpConnectProblem.LOCAL_BAD_VARIABLE)
        controller._ui.update { it.copy(mcpConnect = McpConnectUi(busy = true, stdioSupported = true)) }
        mcpConnectJob = controller.scope.launch {
            val label = name.ifBlank { local.command.substringAfterLast('/').substringAfterLast('\\') }
            val spec = McpStdioSpec(local.command, local.args, local.folder)
            val added = when (val res = rt.mcpService.addStdioServer(label, spec, env)) {
                is Outcome.Success -> res.value
                is Outcome.Failure -> {
                    rt.logs.log(LogLevel.INFO, "mcp", "local server refused: ${res.error.messageKey}")
                    return@launch stopWith(McpConnectProblem.LOCAL_START_FAILED)
                }
            }
            val synced = try {
                rt.mcpService.syncTools(added.id)
            } catch (e: CancellationException) {
                withContext(NonCancellable) { rt.mcpService.removeServer(added.id) }
                stopWith(McpConnectProblem.CANCELLED)
                throw e
            }
            when (synced) {
                is Outcome.Success -> {
                    rt.mcpService.syncToolsInto(rt.toolRegistry)
                    controller._ui.update { it.copy(mcpConnect = null) }
                    controller.refreshAll()
                }
                is Outcome.Failure -> {
                    rt.logs.log(LogLevel.INFO, "mcp", "local server did not start: ${synced.error.messageKey}")
                    rt.mcpService.removeServer(added.id)
                    stopWith(McpConnectProblem.LOCAL_START_FAILED)
                }
            }
        }
    }

    fun cancelMcpConnect() {
        mcpConnectJob?.cancel()
    }

    fun dismissMcpConnect() {
        mcpConnectJob?.cancel()
        controller._ui.update { it.copy(mcpConnect = null) }
    }

    /** Lists the server's tools again; changed tools go back to Ask until approved (AT-MCP-04). */
    fun refreshMcpTools(serverId: String) {
        val rt = controller.runtime ?: return
        controller.scope.launch {
            mcpBusyServerIds.update { it + serverId }
            controller.refreshAll()
            try {
                val synced = rt.mcpService.syncTools(serverId)
                if (synced is Outcome.Failure) {
                    KiraLog.w(LogCategory.MCP, "Mcp", "tool refresh failed: ${synced.error.detail ?: synced.error.messageKey}")
                }
                rt.mcpService.syncToolsInto(rt.toolRegistry)
            } finally {
                mcpBusyServerIds.update { it - serverId }
                controller.refreshAll()
            }
        }
    }

    fun disableMcpServer(serverId: String) {
        val rt = controller.runtime ?: return
        controller.scope.launch {
            mcpBusyServerIds.update { it + serverId }
            try {
                rt.mcpService.disableServer(serverId)
                rt.mcpService.syncToolsInto(rt.toolRegistry)
            } finally {
                mcpBusyServerIds.update { it - serverId }
                controller.refreshAll()
            }
        }
    }

    fun reEnableMcpServer(serverId: String) {
        val rt = controller.runtime ?: return
        controller.scope.launch {
            mcpBusyServerIds.update { it + serverId }
            controller.refreshAll()
            try {
                val res = rt.mcpService.reEnableServer(serverId)
                if (res is Outcome.Failure) {
                    KiraLog.w(LogCategory.MCP, "Mcp", "reconnect failed: ${res.error.detail ?: res.error.messageKey}")
                }
                rt.mcpService.syncToolsInto(rt.toolRegistry)
            } finally {
                mcpBusyServerIds.update { it - serverId }
                controller.refreshAll()
            }
        }
    }

    fun unquarantineMcpServer(serverId: String) {
        val rt = controller.runtime ?: return
        controller.scope.launch {
            mcpBusyServerIds.update { it + serverId }
            controller.refreshAll()
            try {
                val res = rt.mcpService.unquarantineServer(serverId)
                if (res is Outcome.Failure) {
                    KiraLog.w(LogCategory.MCP, "Mcp", "unquarantine failed: ${res.error.detail ?: res.error.messageKey}")
                }
                rt.mcpService.syncToolsInto(rt.toolRegistry)
            } finally {
                mcpBusyServerIds.update { it - serverId }
                controller.refreshAll()
            }
        }
    }

    fun setMcpToolPolicy(serverId: String, toolName: String, policyWire: String) {
        val rt = controller.runtime ?: return
        val sid = controller.conversationSelection.value.spaceId ?: return
        val kind = McpToolPolicyKind.entries.firstOrNull { it.wire == policyWire } ?: return
        controller.scope.launch {
            rt.mcpService.setToolPolicy(sid, serverId, toolName, kind)
            controller.refreshAll()
        }
    }

    fun approveMcpDigest(serverId: String, toolName: String) {
        val rt = controller.runtime ?: return
        controller.scope.launch {
            rt.mcpService.approveDigest(serverId, toolName)
            controller.refreshAll()
        }
    }

    fun setMcpServerTrusted(serverId: String, trusted: Boolean) {
        val rt = controller.runtime ?: return
        val sid = controller.conversationSelection.value.spaceId ?: return
        controller.scope.launch {
            rt.mcpService.setServerTrusted(sid, serverId, trusted)
            controller.refreshAll()
        }
    }

    fun removeMcpServer(serverId: String) {
        val rt = controller.runtime ?: return
        controller.scope.launch {
            rt.mcpService.removeServer(serverId)
            rt.mcpService.syncToolsInto(rt.toolRegistry)
            controller.refreshAll()
        }
    }

    fun buildServersUi(rt: KiraRuntime, sid: SpaceId): List<McpServerUi> {
        val busyMcp = mcpBusyServerIds.value
        return rt.store.mcp.listServers().map { srv ->
            val tools = rt.store.mcp.listTools(srv.id).map { t ->
                val pol = rt.mcpService.effectivePolicy(sid, t).wire
                McpToolUi(srv.id, t.tool_name, t.description, pol, t.digest_changed != 0L)
            }
            McpServerUi(
                id = srv.id,
                label = srv.label,
                transport = srv.transport,
                endpoint = srv.endpoint,
                enabled = srv.enabled != 0L,
                quarantined = srv.quarantined != 0L,
                tools = tools,
                trusted = rt.mcpService.isServerTrusted(srv.id),
                lastError = srv.last_error,
                consecutiveFailures = srv.consecutive_failures.toInt(),
                busy = srv.id in busyMcp,
            )
        }
    }
}

private fun RemoteSignInFailure.toMcpProblem(): McpConnectProblem = when (this) {
    RemoteSignInFailure.INVALID_URL -> McpConnectProblem.INVALID_URL
    RemoteSignInFailure.NEEDS_HTTPS -> McpConnectProblem.NEEDS_HTTPS
    RemoteSignInFailure.UNREACHABLE -> McpConnectProblem.UNREACHABLE
    RemoteSignInFailure.NOT_SUPPORTED -> McpConnectProblem.NOT_MCP
    RemoteSignInFailure.NO_SIGN_IN, RemoteSignInFailure.DENIED -> McpConnectProblem.DENIED
    RemoteSignInFailure.BROWSER_UNAVAILABLE -> McpConnectProblem.BROWSER_UNAVAILABLE
    RemoteSignInFailure.CANCELLED -> McpConnectProblem.CANCELLED
    RemoteSignInFailure.FAILED -> McpConnectProblem.FAILED
}
