package dev.kira.app

import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.security.net.AllowedDestination
import dev.kira.security.net.DestinationPolicy
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.Origin
import dev.kira.domain.mcp.toKiraOutcome
import dev.kira.mcp.client.McpOAuthClient
import dev.kira.mcp.client.OAuthTokenResponse
import dev.kira.security.oauth.OAuthBrowser

/** Why connecting to a T3 machine or an MCP server stopped; the sheets explain each one. */
enum class RemoteSignInFailure {
    /** Not a URL Kira can use. */
    INVALID_URL,

    /** A remote server over plain `http`. */
    NEEDS_HTTPS,

    /** Nothing answered at the address. */
    UNREACHABLE,

    /** The server asked for credentials but offered no OAuth sign-in (for T3: not a T3 Code machine). */
    NO_SIGN_IN,

    /** The server answered, but not as an MCP server (or not as T3 Code). */
    NOT_SUPPORTED,

    /** This device can't open a browser or listen for the redirect. */
    BROWSER_UNAVAILABLE,

    /** The user closed the browser or cancelled. */
    CANCELLED,

    /** The owner refused, or the code or token was wrong or already used. */
    DENIED,

    /** Any other step failed; the detail is logged, not shown. */
    FAILED,
}

/**
 * The OAuth 2.1 sign-in that MCP servers and T3 Code share (#55). An unauthenticated request got a 401 whose
 * `WWW-Authenticate` names the protected-resource metadata (RFC 9728); Kira finds the authorization server (RFC 8414),
 * registers itself (RFC 7591) with a loopback redirect (RFC 8252 §7.3), sends the user through the authorization page
 * in the browser, and exchanges the code with PKCE.
 *
 * The metadata and authorization server can live on other origins than the server itself (an MCP server that signs in
 * through its vendor's identity service). Each is allowed for [purpose] only as the sign-in reaches it; the caller
 * rebuilds the allowlist afterwards, which drops them again.
 */
class LoopbackOAuthSignIn(
    private val oauth: McpOAuthClient,
    private val policy: DestinationPolicy,
    private val purpose: EgressPurpose,
) {
    sealed interface Result {
        data class SignedIn(
            val clientId: String,
            val token: OAuthTokenResponse,
            val tokenEndpoint: String? = null,
            val resource: String? = null,
        ) : Result

        data class Failed(val reason: RemoteSignInFailure, val detail: String? = null) : Result
    }

    /** True when [challenge] is a 401 that names its protected-resource metadata, so [signIn] can proceed. */
    fun offersSignIn(challenge: KiraError?): Boolean = metadataUrl(challenge) != null

    suspend fun signIn(challenge: KiraError?, callbackPath: String, browser: OAuthBrowser, donePage: String): Result {
        val metadataUrl = metadataUrl(challenge) ?: return Result.Failed(
            if (challenge is KiraError.Network) RemoteSignInFailure.UNREACHABLE else RemoteSignInFailure.NO_SIGN_IN,
            challenge?.toString(),
        )
        allow(metadataUrl)?.let { return it }
        val resource = (oauth.discoverProtectedResource(metadataUrl).toKiraOutcome() as? Outcome.Success)?.value
            ?: return Result.Failed(RemoteSignInFailure.NO_SIGN_IN, "protected resource metadata")
        val issuer = resource.authorizationServers.firstOrNull()
            ?: return Result.Failed(RemoteSignInFailure.NO_SIGN_IN, "no authorization server")
        allow(issuer)?.let { return it }
        val server = (oauth.discoverAuthServer(issuer).toKiraOutcome() as? Outcome.Success)?.value
        val registration = server?.registrationEndpoint
            ?: return Result.Failed(RemoteSignInFailure.NO_SIGN_IN, "authorization server metadata")
        for (endpoint in listOf(registration, server.tokenEndpoint)) allow(endpoint)?.let { return it }

        val redirect = browser.openRedirect(callbackPath) ?: return Result.Failed(RemoteSignInFailure.BROWSER_UNAVAILABLE)
        try {
            val client = when (val registered = oauth.registerClient(registration, clientName = CLIENT_NAME, redirectUri = redirect.redirectUri).toKiraOutcome()) {
                is Outcome.Failure -> return Result.Failed(RemoteSignInFailure.FAILED, "registration: ${registered.error}")
                is Outcome.Success -> registered.value
            }
            val (pkce, authorizeUrl) = oauth.beginAuthorization(server.authorizationEndpoint, client.clientId, redirect.redirectUri, resource.resource)
            val back = redirect.authorize(authorizeUrl, donePage) ?: return Result.Failed(RemoteSignInFailure.CANCELLED)
            val code = back["code"]
            if (code.isNullOrEmpty()) {
                val error = back["error"]
                return Result.Failed(if (error == "access_denied") RemoteSignInFailure.DENIED else RemoteSignInFailure.FAILED, error)
            }
            return when (
                val exchanged = oauth.exchangeCode(
                    server.tokenEndpoint,
                    client.clientId,
                    redirect.redirectUri,
                    code,
                    pkce.state,
                    back["state"].orEmpty(),
                    pkce.verifier,
                    resource = resource.resource,
                ).toKiraOutcome()
            ) {
                is Outcome.Failure -> Result.Failed(
                    if (exchanged.error is KiraError.Auth) RemoteSignInFailure.DENIED else RemoteSignInFailure.FAILED,
                    "exchange: ${exchanged.error}",
                )
                is Outcome.Success -> Result.SignedIn(
                    clientId = client.clientId,
                    token = exchanged.value,
                    tokenEndpoint = server.tokenEndpoint,
                    resource = resource.resource,
                )
            }
        } finally {
            redirect.close()
        }
    }

    /** Allows [url]'s origin for this sign-in; a failure when it is not https (or http to this device). */
    private fun allow(url: String): Result.Failed? {
        val origin = Origin.parse(url)?.takeIf { it.scheme == "https" || it.scheme == "http" }
            ?: return Result.Failed(RemoteSignInFailure.NO_SIGN_IN, "bad sign-in URL")
        if (origin.scheme != "https" && origin.host !in LOCAL_HOSTS) return Result.Failed(RemoteSignInFailure.NEEDS_HTTPS, "sign-in over http")
        val current = policy.destinations.value
        if (current.none { it.origin == origin && purpose in it.purposes }) {
            policy.replaceAll(current + AllowedDestination(origin, setOf(purpose), label = "Sign-in", allowCleartext = origin.isCleartext))
        }
        return null
    }

    private fun metadataUrl(challenge: KiraError?): String? =
        (challenge as? KiraError.Auth)?.detail?.let(oauth::parseResourceMetadataUrl)

    companion object {
        const val CLIENT_NAME: String = "Kira"

        /** Hosts where plain `http` is allowed, because traffic never leaves the device. */
        val LOCAL_HOSTS: Set<String> = setOf("localhost", "127.0.0.1", "::1")
    }
}
