package dev.kira.app

import dev.kira.core.common.KiraClock
import dev.kira.core.database.db.T3_machine
import dev.kira.core.model.Outcome
import dev.kira.security.net.AllowedDestination
import dev.kira.security.net.DestinationPolicy
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.Origin
import dev.kira.security.secrets.SecretRef
import dev.kira.security.secrets.SecretStore
import dev.kira.domain.mcp.toKiraOutcome
import dev.kira.mcp.core.McpAuthKind
import dev.kira.mcp.core.McpClientPort
import dev.kira.mcp.core.McpServerEndpoint
import dev.kira.mcp.core.McpTransportKind
import dev.kira.domain.t3.MachineService
import dev.kira.domain.t3.T3MachineTarget
import dev.kira.domain.t3.T3ModeLimit
import dev.kira.domain.t3.T3TransportPort
import dev.kira.security.oauth.OAuthBrowser
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** `scheme://host[:port]/<suffix>` for what the user typed: a base URL, or the endpoint itself; null if unusable. */
internal fun endpointUrl(input: String, suffix: String?): String? {
    val trimmed = input.trim().trimEnd('/')
    // Only a full address: a URL parser would read "devbox" as a path on localhost.
    if ("://" !in trimmed || trimmed.any { it.isWhitespace() }) return null
    val origin = Origin.parse(trimmed) ?: return null
    if (origin.scheme != "https" && origin.scheme != "http") return null
    return if (suffix == null || trimmed.endsWith("/$suffix")) trimmed else "$trimmed/$suffix"
}

/**
 * Pairs a T3 Code machine (T-R1-T3-02, #55): the unauthenticated `/mcp` call gets a 401 challenge, [LoopbackOAuthSignIn]
 * sends the user to T3's approval page, where the machine's owner enters a one-time pairing code, and the PKCE code
 * exchange gives the token. Kira reads the environment ID it will check before every write, and [MachineService]
 * stores the machine. The same sequence runs against a real T3 server in `integration.yml` (`t3-real`).
 */
class T3PairingFlow(
    private val mcp: McpClientPort,
    private val signIn: LoopbackOAuthSignIn,
    private val transport: T3TransportPort,
    private val machines: MachineService,
    private val policy: DestinationPolicy,
    private val secrets: SecretStore,
    private val clock: KiraClock = KiraClock.System,
) {
    sealed interface Result {
        data class Paired(val machine: T3_machine) : Result

        data class Failed(val reason: RemoteSignInFailure, val detail: String? = null) : Result
    }

    fun mcpUrl(input: String): String? = endpointUrl(input, "mcp")

    suspend fun pair(
        label: String,
        address: String,
        modeLimit: T3ModeLimit,
        confirmFullAccess: Boolean,
        browser: OAuthBrowser,
        donePage: String,
    ): Result {
        val mcpUrl = mcpUrl(address) ?: return Result.Failed(RemoteSignInFailure.INVALID_URL)
        val origin = Origin.parse(mcpUrl) ?: return Result.Failed(RemoteSignInFailure.INVALID_URL)
        if (origin.scheme != "https" && origin.host !in LoopbackOAuthSignIn.LOCAL_HOSTS) {
            return Result.Failed(RemoteSignInFailure.NEEDS_HTTPS)
        }
        // Discovery needs the address allowed before a machine exists; MachineService rebuilds the list afterwards.
        val others = policy.destinations.value.filterNot { it.origin == origin && EgressPurpose.T3 in it.purposes }
        policy.replaceAll(others + AllowedDestination(origin, setOf(EgressPurpose.T3), label = "T3 pairing", allowCleartext = origin.isCleartext))
        val probeRef = SecretRef("t3/pairing")
        try {
            return pairAllowed(label.trim().ifEmpty { origin.host }, mcpUrl, modeLimit, confirmFullAccess, browser, donePage, probeRef)
        } finally {
            // Also when the user cancels: the probe token must not outlive the attempt.
            withContext(NonCancellable) { secrets.delete(probeRef) }
            machines.syncDestinations()
        }
    }

    private suspend fun pairAllowed(
        label: String,
        mcpUrl: String,
        modeLimit: T3ModeLimit,
        confirmFullAccess: Boolean,
        browser: OAuthBrowser,
        donePage: String,
        probeRef: SecretRef,
    ): Result {
        val probeId = "t3-pairing-${clock.nowMillis()}"
        val challenge = mcp.initialize(McpServerEndpoint(probeId, McpTransportKind.HTTP, mcpUrl, McpAuthKind.OAUTH, null)).toKiraOutcome()
        if (challenge is Outcome.Success) {
            // T3 Code always asks for a pairing; an open MCP server is something else.
            return Result.Failed(RemoteSignInFailure.NOT_SUPPORTED, "no sign-in required")
        }
        val error = (challenge as Outcome.Failure).error
        val token = when (val signed = signIn.signIn(error, CALLBACK_PATH, browser, donePage)) {
            is LoopbackOAuthSignIn.Result.Failed -> return Result.Failed(signed.reason, signed.detail)
            is LoopbackOAuthSignIn.Result.SignedIn -> signed
        }
        // The environment ID pins this pairing to this T3 install; every write checks it (AT-T3-03).
        secrets.put(probeRef, token.token.accessToken.encodeToByteArray())
        val environment = when (val read = transport.readEnvironment(T3MachineTarget(probeId, mcpUrl, "", modeLimit, probeRef))) {
            is Outcome.Failure -> return Result.Failed(RemoteSignInFailure.NOT_SUPPORTED, "environment: ${read.error}")
            is Outcome.Success -> read.value
        }
        val expiresAt = token.token.expiresInSeconds?.let { clock.nowMillis() + it * 1000L }
        return when (
            val paired = machines.pairMachine(
                label = label,
                endpointUrl = mcpUrl,
                environmentId = environment.environmentId,
                oauthClientId = token.clientId,
                accessToken = token.token.accessToken,
                modeLimit = modeLimit,
                confirmFullAccess = confirmFullAccess,
                tokenExpiresAt = expiresAt,
                refreshToken = token.token.refreshToken,
            )
        ) {
            is Outcome.Failure -> Result.Failed(RemoteSignInFailure.FAILED, "store: ${paired.error}")
            is Outcome.Success -> {
                machines.checkHealth(paired.value.id)
                Result.Paired(paired.value)
            }
        }
    }

    companion object {
        const val CALLBACK_PATH: String = "/kira/t3/callback"
    }
}
