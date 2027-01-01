package dev.kira.app

import dev.kira.core.common.KiraClock
import dev.kira.core.database.db.Mcp_server
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.security.net.AllowedDestination
import dev.kira.security.net.DestinationPolicy
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.Origin
import dev.kira.security.secrets.SecretRef
import dev.kira.security.secrets.SecretStore
import dev.kira.mcp.core.McpAuthKind
import dev.kira.mcp.core.McpClientPort
import dev.kira.mcp.core.McpServerEndpoint
import dev.kira.domain.mcp.McpServerService
import dev.kira.domain.mcp.toKiraOutcome
import dev.kira.mcp.core.McpTransportKind
import dev.kira.mcp.core.SyncToolsReport
import dev.kira.security.oauth.OAuthBrowser
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Connects a remote MCP server (T-R1-MCP-02, #55). Kira first talks to the server without storing anything: an open
 * server answers, a server given a bearer token must accept it, and a server that asks for OAuth sends the user
 * through its sign-in in the browser. Only then is the server saved, and its tools are listed with their digests
 * pinned; every tool starts at Ask.
 */
class McpConnectFlow(
    private val mcp: McpClientPort,
    private val service: McpServerService,
    private val signIn: LoopbackOAuthSignIn,
    private val policy: DestinationPolicy,
    private val secrets: SecretStore,
    private val clock: KiraClock = KiraClock.System,
) {
    sealed interface Result {
        /** Saved; [tools] is null when listing the tools failed, which the server row then shows. */
        data class Connected(val server: Mcp_server, val tools: SyncToolsReport?) : Result

        data class Failed(val reason: RemoteSignInFailure, val detail: String? = null) : Result
    }

    suspend fun connect(label: String, address: String, bearerToken: String?, browser: OAuthBrowser, donePage: String): Result {
        val url = endpointUrl(address, suffix = null) ?: return Result.Failed(RemoteSignInFailure.INVALID_URL)
        val origin = Origin.parse(url) ?: return Result.Failed(RemoteSignInFailure.INVALID_URL)
        if (origin.scheme != "https" && origin.host !in LoopbackOAuthSignIn.LOCAL_HOSTS) {
            return Result.Failed(RemoteSignInFailure.NEEDS_HTTPS)
        }
        val others = policy.destinations.value.filterNot { it.origin == origin && EgressPurpose.MCP in it.purposes }
        policy.replaceAll(others + AllowedDestination(origin, setOf(EgressPurpose.MCP), label = "MCP setup", allowCleartext = origin.isCleartext))
        val token = bearerToken?.trim()?.takeIf { it.isNotEmpty() }
        val probeRef = SecretRef("mcp/probe")
        try {
            if (token != null) secrets.put(probeRef, token.encodeToByteArray())
            val probe = McpServerEndpoint(
                serverId = "mcp-probe-${clock.nowMillis()}",
                transport = McpTransportKind.HTTP,
                endpoint = url,
                authKind = if (token != null) McpAuthKind.HEADER else McpAuthKind.NONE,
                secretRef = if (token != null) probeRef else null,
            )
            var oauthSignedIn: LoopbackOAuthSignIn.Result.SignedIn? = null
            val (authKind, secret) = when (val first = mcp.initialize(probe).toKiraOutcome()) {
                is Outcome.Success -> (if (token != null) McpAuthKind.HEADER else McpAuthKind.NONE) to token
                is Outcome.Failure -> {
                    val error = first.error
                    when {
                        error is KiraError.Network -> return Result.Failed(RemoteSignInFailure.UNREACHABLE, error.toString())
                        error !is KiraError.Auth -> return Result.Failed(RemoteSignInFailure.NOT_SUPPORTED, error.toString())
                        // A token the server refused is wrong; Kira does not swap it for a browser sign-in silently.
                        token != null || !signIn.offersSignIn(error) -> return Result.Failed(RemoteSignInFailure.DENIED, error.toString())
                    }
                    when (val signed = signIn.signIn(error, CALLBACK_PATH, browser, donePage)) {
                        is LoopbackOAuthSignIn.Result.Failed -> return Result.Failed(signed.reason, signed.detail)
                        is LoopbackOAuthSignIn.Result.SignedIn -> {
                            oauthSignedIn = signed
                            McpAuthKind.OAUTH to signed.token.accessToken
                        }
                    }
                }
            }
            val name = label.trim().ifEmpty { origin.host }
            val server = when (val added = service.addServer(name, McpTransportKind.HTTP, url, authKind, secret)) {
                is Outcome.Failure -> return Result.Failed(RemoteSignInFailure.FAILED, "store: ${added.error}")
                is Outcome.Success -> added.value
            }
            val oauthMeta = oauthSignedIn
            if (oauthMeta != null && !oauthMeta.token.refreshToken.isNullOrBlank()) {
                val expiresAtMs = oauthMeta.token.expiresInSeconds
                    ?.takeIf { it > 0L }
                    ?.let { clock.nowMillis() + it * 1_000L }
                service.saveOAuthRefreshMetadata(
                    serverId = server.id,
                    refreshToken = oauthMeta.token.refreshToken!!,
                    clientId = oauthMeta.clientId,
                    tokenEndpoint = oauthMeta.tokenEndpoint,
                    resource = oauthMeta.resource,
                    expiresAtMs = expiresAtMs,
                )
            }
            return Result.Connected(server, (service.syncTools(server.id) as? Outcome.Success)?.value)
        } finally {
            // Also when the user cancels: the probe token must not outlive the attempt.
            withContext(NonCancellable) { secrets.delete(probeRef) }
            service.syncDestinations()
        }
    }

    companion object {
        const val CALLBACK_PATH: String = "/kira/mcp/callback"
    }
}
