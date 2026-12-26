package dev.kira.integrations.mcp

import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.Origin
import dev.kira.core.net.toKiraError
import dev.kira.domain.providers.OpenRouterAuth
import dev.kira.domain.providers.PkceSession
import io.ktor.client.plugins.timeout
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.prepareGet
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.Parameters
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.http.encodeURLParameter
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.io.Buffer
import kotlinx.io.readByteArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

data class ProtectedResourceMetadata(
    val resource: String,
    val authorizationServers: List<String>,
)

data class AuthServerMetadata(
    val issuer: String,
    val authorizationEndpoint: String,
    val tokenEndpoint: String,
    val registrationEndpoint: String?,
)

data class RegisteredOAuthClient(
    val clientId: String,
    val clientSecret: String? = null,
)

data class OAuthTokenResponse(
    val accessToken: String,
    val refreshToken: String? = null,
    val expiresInSeconds: Long? = null,
)

/**
 * MCP / T3 Code OAuth 2.1 client: RFC 9728 protected-resource discovery, RFC 8414 auth server metadata,
 * RFC 7591 Dynamic Client Registration (DCR), and PKCE S256 token exchange & refresh (T-R1-MCP-01, T-R1-T3-02).
 */
class McpOAuthClient(
    private val broker: EgressBroker,
    private val purpose: EgressPurpose = EgressPurpose.MCP,
) {
    private val json = Json { ignoreUnknownKeys = true }

    /** Parses `resource_metadata="..."` from a 401 `WWW-Authenticate` header (RFC 9728). */
    fun parseResourceMetadataUrl(wwwAuthenticateHeader: String): String? =
        RESOURCE_META_REGEX.find(wwwAuthenticateHeader)?.groupValues?.get(1)

    suspend fun discoverProtectedResource(metadataUrl: String): Outcome<ProtectedResourceMetadata> {
        val origin = Origin.parse(metadataUrl) ?: return Outcome.Failure(KiraError.InvalidRequest("invalid metadata URL"))
        return try {
            broker.client(purpose, origin).prepareGet(metadataUrl) {
                timeout {
                    requestTimeoutMillis = OAUTH_HTTP_TIMEOUT_MS
                    socketTimeoutMillis = OAUTH_HTTP_TIMEOUT_MS
                }
            }.execute { resp ->
                if (resp.status.value !in 200..299) {
                    return@execute Outcome.Failure(KiraError.ProviderUnavailable("RFC 9728 HTTP ${resp.status.value}"))
                }
                val body = readBoundedBody(resp)
                    ?: return@execute Outcome.Failure(KiraError.Policy("RFC 9728 metadata exceeded size limit"))
                val obj = (json.parseToJsonElement(body) as? JsonObject)
                    ?: return@execute Outcome.Failure(KiraError.InvalidRequest("invalid RFC 9728 metadata JSON"))
                val resource = (obj["resource"] as? JsonPrimitive)?.contentOrNull ?: metadataUrl
                val servers = (obj["authorization_servers"] as? JsonArray).orEmpty()
                    .mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                if (servers.isEmpty()) {
                    return@execute Outcome.Failure(KiraError.InvalidRequest("no authorization_servers in metadata"))
                }
                Outcome.Success(ProtectedResourceMetadata(resource, servers))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Outcome.Failure(t.toKiraError())
        }
    }

    /**
     * The RFC 9728 §3.1 metadata URLs for a protected resource such as `https://host/mcp`: the well-known path inserted
     * before the resource's path first, then the host-level document. A token refresh has no 401 challenge to read
     * the URL from, so it tries these.
     */
    fun protectedResourceMetadataUrls(resourceUrl: String): List<String> {
        // Only an absolute URL: the URL parser reads a bare word as a path on localhost.
        if ("://" !in resourceUrl) return emptyList()
        val origin = Origin.parse(resourceUrl) ?: return emptyList()
        val defaultPort = (origin.scheme == "https" && origin.port == 443) || (origin.scheme == "http" && origin.port == 80)
        val host = if (':' in origin.host && !origin.host.startsWith("[")) "[${origin.host}]" else origin.host
        val base = "${origin.scheme}://$host" + if (defaultPort) "" else ":${origin.port}"
        val afterAuthority = resourceUrl.substringAfter("://").let { rest ->
            rest.indexOfFirst { it == '/' || it == '?' || it == '#' }.let { i -> if (i < 0) "" else rest.substring(i) }
        }
        val path = afterAuthority.substringBefore('?').substringBefore('#').trimEnd('/')
        val root = "$base$WELL_KNOWN_RESOURCE"
        return if (path.isEmpty()) listOf(root) else listOf("$root$path", root)
    }

    /** [discoverProtectedResource] for a resource URL rather than a metadata URL; see [protectedResourceMetadataUrls]. */
    suspend fun discoverProtectedResourceFor(resourceUrl: String): Outcome<ProtectedResourceMetadata> {
        val candidates = protectedResourceMetadataUrls(resourceUrl)
        if (candidates.isEmpty()) return Outcome.Failure(KiraError.InvalidRequest("invalid resource URL"))
        var last: Outcome<ProtectedResourceMetadata>? = null
        for (url in candidates) {
            val found = discoverProtectedResource(url)
            if (found is Outcome.Success) return found
            last = found
        }
        return last!!
    }

    suspend fun discoverAuthServer(issuerUrl: String): Outcome<AuthServerMetadata> {
        val clean = issuerUrl.trim().trimEnd('/')
        val candidates = authServerMetadataUrls(clean)
        if (candidates.isEmpty()) return Outcome.Failure(KiraError.InvalidRequest("invalid issuer URL"))
        var lastFailure: Outcome<AuthServerMetadata> = Outcome.Failure(KiraError.ProviderUnavailable("RFC 8414 discovery failed"))
        for (wellKnown in candidates) {
            val origin = Origin.parse(wellKnown) ?: continue
            val attempt: Outcome<AuthServerMetadata> = try {
                broker.client(purpose, origin).prepareGet(wellKnown) {
                    timeout {
                        requestTimeoutMillis = OAUTH_HTTP_TIMEOUT_MS
                        socketTimeoutMillis = OAUTH_HTTP_TIMEOUT_MS
                    }
                }.execute { resp ->
                    if (resp.status.value !in 200..299) {
                        return@execute Outcome.Failure(KiraError.ProviderUnavailable("RFC 8414 HTTP ${resp.status.value}"))
                    }
                    val body = readBoundedBody(resp)
                        ?: return@execute Outcome.Failure(KiraError.Policy("RFC 8414 metadata exceeded size limit"))
                    val obj = (json.parseToJsonElement(body) as? JsonObject)
                        ?: return@execute Outcome.Failure(KiraError.InvalidRequest("invalid RFC 8414 metadata JSON"))
                    val returnedIssuer = (obj["issuer"] as? JsonPrimitive)?.contentOrNull?.trim()?.trimEnd('/')
                    val authEp = (obj["authorization_endpoint"] as? JsonPrimitive)?.contentOrNull
                    val tokenEp = (obj["token_endpoint"] as? JsonPrimitive)?.contentOrNull
                    val regEp = (obj["registration_endpoint"] as? JsonPrimitive)?.contentOrNull
                    val challengeMethods = (obj["code_challenge_methods_supported"] as? JsonArray)
                        ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    when {
                        returnedIssuer != clean ->
                            Outcome.Failure(
                                KiraError.Policy(
                                    "RFC 8414 issuer mismatch: expected $clean, got ${returnedIssuer ?: "<missing>"}",
                                ),
                            )
                        authEp == null || tokenEp == null ->
                            Outcome.Failure(KiraError.InvalidRequest("missing authorization_endpoint or token_endpoint"))
                        !isValidOAuthEndpointUrl(authEp) || !isValidOAuthEndpointUrl(tokenEp) ||
                            (regEp != null && !isValidOAuthEndpointUrl(regEp)) ->
                            Outcome.Failure(KiraError.Policy("unsafe OAuth endpoint URL scheme"))
                        challengeMethods != null && "S256" !in challengeMethods ->
                            Outcome.Failure(KiraError.Policy("OAuth server does not advertise PKCE S256 support"))
                        else ->
                            Outcome.Success(
                                AuthServerMetadata(
                                    issuer = returnedIssuer,
                                    authorizationEndpoint = authEp.trim(),
                                    tokenEndpoint = tokenEp.trim(),
                                    registrationEndpoint = regEp?.trim(),
                                ),
                            )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Outcome.Failure(t.toKiraError())
            }
            if (attempt is Outcome.Success) return attempt
            if (attempt is Outcome.Failure && attempt.error is KiraError.Policy) return attempt
            lastFailure = attempt
        }
        return lastFailure
    }

    /** RFC 8414 §3 + OIDC discovery metadata URLs for an issuer (handling issuers with path components). */
    fun authServerMetadataUrls(issuerUrl: String): List<String> {
        val clean = issuerUrl.trim().trimEnd('/')
        if ("://" !in clean) return emptyList()
        val origin = Origin.parse(clean) ?: return emptyList()
        val defaultPort = (origin.scheme == "https" && origin.port == 443) || (origin.scheme == "http" && origin.port == 80)
        val host = if (':' in origin.host && !origin.host.startsWith("[")) "[${origin.host}]" else origin.host
        val base = "${origin.scheme}://$host" + if (defaultPort) "" else ":${origin.port}"
        val afterAuthority = clean.substringAfter("://").let { rest ->
            val i = rest.indexOf('/')
            if (i < 0) "" else rest.substring(i).trimEnd('/')
        }
        return buildList {
            if (afterAuthority.isNotEmpty()) {
                add("$base/.well-known/oauth-authorization-server$afterAuthority")
                add("$base/.well-known/openid-configuration$afterAuthority")
                add("$clean/.well-known/openid-configuration")
            }
            add("$base/.well-known/oauth-authorization-server")
            add("$base/.well-known/openid-configuration")
        }.distinct()
    }

    /** RFC 7591 Dynamic Client Registration (public PKCE client). */
    suspend fun registerClient(
        registrationEndpoint: String,
        clientName: String = "Kira Bot",
        redirectUri: String,
    ): Outcome<RegisteredOAuthClient> {
        val origin = Origin.parse(registrationEndpoint) ?: return Outcome.Failure(KiraError.InvalidRequest("invalid DCR URL"))
        val body = buildJsonObject {
            put("client_name", clientName)
            put("redirect_uris", JsonArray(listOf(JsonPrimitive(redirectUri))))
            put("grant_types", JsonArray(listOf(JsonPrimitive("authorization_code"), JsonPrimitive("refresh_token"))))
            put("response_types", JsonArray(listOf(JsonPrimitive("code"))))
            put("token_endpoint_auth_method", "none")
        }.toString()
        return try {
            broker.client(purpose, origin).preparePost(registrationEndpoint) {
                timeout {
                    requestTimeoutMillis = OAUTH_HTTP_TIMEOUT_MS
                    socketTimeoutMillis = OAUTH_HTTP_TIMEOUT_MS
                }
                contentType(ContentType.Application.Json)
                setBody(body)
            }.execute { resp ->
                if (resp.status.value !in 200..299) {
                    return@execute Outcome.Failure(KiraError.ProviderUnavailable("DCR HTTP ${resp.status.value}"))
                }
                val respBody = readBoundedBody(resp)
                    ?: return@execute Outcome.Failure(KiraError.Policy("DCR response exceeded size limit"))
                val obj = (json.parseToJsonElement(respBody) as? JsonObject)
                    ?: return@execute Outcome.Failure(KiraError.InvalidRequest("invalid DCR JSON"))
                val cid = (obj["client_id"] as? JsonPrimitive)?.contentOrNull
                    ?: return@execute Outcome.Failure(KiraError.InvalidRequest("missing client_id from DCR"))
                Outcome.Success(RegisteredOAuthClient(cid, (obj["client_secret"] as? JsonPrimitive)?.contentOrNull))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Outcome.Failure(t.toKiraError())
        }
    }

    /** Creates an in-memory PKCE S256 challenge and authorization URL (verifier never persisted). */
    fun beginAuthorization(
        authEndpoint: String,
        clientId: String,
        redirectUri: String,
        resource: String? = null,
        scope: String? = null,
    ): Pair<PkceSession, String> {
        val cleanEndpoint = authEndpoint.trim()
        require(isValidOAuthEndpointUrl(cleanEndpoint)) { "unsafe OAuth authorization_endpoint: $authEndpoint" }
        require(redirectUri.none { it.code < 0x20 || it.code == 0x7F }) { "redirectUri must not contain control characters" }
        val pkce = OpenRouterAuth.createPkceSession(redirectUri)
        val params = buildList {
            add("response_type=code")
            add("client_id=${clientId.encodeURLParameter()}")
            add("redirect_uri=${redirectUri.encodeURLParameter()}")
            add("code_challenge=${pkce.challenge.encodeURLParameter()}")
            add("code_challenge_method=S256")
            add("state=${pkce.state.encodeURLParameter()}")
            if (!resource.isNullOrBlank()) add("resource=${resource.encodeURLParameter()}")
            if (!scope.isNullOrBlank()) add("scope=${scope.encodeURLParameter()}")
        }.joinToString("&")
        val sep = if ('?' in cleanEndpoint) "&" else "?"
        return pkce to "$cleanEndpoint$sep$params"
    }

    suspend fun exchangeCode(
        tokenEndpoint: String,
        clientId: String,
        redirectUri: String,
        code: String,
        expectedState: String,
        receivedState: String,
        pkceVerifier: String,
        resource: String? = null,
    ): Outcome<OAuthTokenResponse> {
        if (expectedState.isBlank() || receivedState.isBlank() || !constantTimeEquals(expectedState, receivedState)) {
            return Outcome.Failure(KiraError.Auth("OAuth state mismatch"))
        }
        val origin = Origin.parse(tokenEndpoint) ?: return Outcome.Failure(KiraError.InvalidRequest("invalid token URL"))
        return try {
            broker.client(purpose, origin).preparePost(tokenEndpoint) {
                timeout {
                    requestTimeoutMillis = OAUTH_HTTP_TIMEOUT_MS
                    socketTimeoutMillis = OAUTH_HTTP_TIMEOUT_MS
                }
                setBody(
                    FormDataContent(
                        Parameters.build {
                            append("grant_type", "authorization_code")
                            append("client_id", clientId)
                            append("redirect_uri", redirectUri)
                            append("code", code)
                            append("code_verifier", pkceVerifier)
                            if (!resource.isNullOrBlank()) append("resource", resource)
                        },
                    ),
                )
            }.execute { resp ->
                val body = readBoundedBody(resp)
                    ?: return@execute Outcome.Failure(KiraError.Policy("OAuth token response exceeded size limit"))
                parseTokenResponse(resp.status.value, body)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Outcome.Failure(t.toKiraError())
        }
    }

    suspend fun refreshToken(
        tokenEndpoint: String,
        clientId: String,
        refreshToken: String,
        resource: String? = null,
    ): Outcome<OAuthTokenResponse> {
        val origin = Origin.parse(tokenEndpoint) ?: return Outcome.Failure(KiraError.InvalidRequest("invalid token URL"))
        return try {
            broker.client(purpose, origin).preparePost(tokenEndpoint) {
                timeout {
                    requestTimeoutMillis = OAUTH_HTTP_TIMEOUT_MS
                    socketTimeoutMillis = OAUTH_HTTP_TIMEOUT_MS
                }
                setBody(
                    FormDataContent(
                        Parameters.build {
                            append("grant_type", "refresh_token")
                            append("client_id", clientId)
                            append("refresh_token", refreshToken)
                            if (!resource.isNullOrBlank()) append("resource", resource)
                        },
                    ),
                )
            }.execute { resp ->
                val body = readBoundedBody(resp)
                    ?: return@execute Outcome.Failure(KiraError.Policy("OAuth refresh response exceeded size limit"))
                parseTokenResponse(resp.status.value, body)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Outcome.Failure(t.toKiraError())
        }
    }

    private fun parseTokenResponse(status: Int, body: String): Outcome<OAuthTokenResponse> {
        if (status == 401 || status == 403) return Outcome.Failure(KiraError.Auth("OAuth token HTTP $status"))
        if (status == 400) {
            val oauthErr = runCatching {
                ((json.parseToJsonElement(body) as? JsonObject)?.get("error") as? JsonPrimitive)?.contentOrNull?.lowercase()
            }.getOrNull()
            if (oauthErr in AUTH_ERROR_CODES) {
                return Outcome.Failure(KiraError.Auth("OAuth token HTTP 400: $oauthErr"))
            }
        }
        if (status !in 200..299) return Outcome.Failure(KiraError.ProviderUnavailable("OAuth token HTTP $status"))
        val obj = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
            ?: return Outcome.Failure(KiraError.Unknown("invalid token JSON"))
        val access = (obj["access_token"] as? JsonPrimitive)?.contentOrNull
            ?: return Outcome.Failure(KiraError.Auth("missing access_token"))
        return Outcome.Success(
            OAuthTokenResponse(
                accessToken = access,
                refreshToken = (obj["refresh_token"] as? JsonPrimitive)?.contentOrNull,
                expiresInSeconds = (obj["expires_in"] as? JsonPrimitive)?.longOrNull,
            ),
        )
    }

    private suspend fun readBoundedBody(response: HttpResponse): String? {
        val channel = response.bodyAsChannel()
        val buf = ByteArray(8 * 1024)
        val out = Buffer()
        while (true) {
            val n = channel.readAvailable(buf, 0, buf.size)
            if (n == -1) break
            if (out.size + n > MAX_OAUTH_BODY_BYTES) {
                channel.cancel(null)
                return null
            }
            out.write(buf, 0, n)
        }
        return out.readByteArray().decodeToString()
    }

    private fun isValidOAuthEndpointUrl(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || '#' in trimmed) return false
        if (trimmed.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }) return false
        val parsed = runCatching { Url(trimmed) }.getOrNull() ?: return false
        if (parsed.user != null || parsed.password != null) return false
        val scheme = parsed.protocol.name.lowercase()
        if (scheme == "https") return parsed.host.isNotBlank()
        if (scheme == "http") {
            val host = parsed.host.lowercase().trim('[', ']')
            return host == "127.0.0.1" || host == "localhost" || host == "::1"
        }
        return false
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        val ab = a.encodeToByteArray()
        val bb = b.encodeToByteArray()
        var diff = ab.size xor bb.size
        val len = minOf(ab.size, bb.size)
        for (i in 0 until len) {
            diff = diff or (ab[i].toInt() xor bb[i].toInt())
        }
        return diff == 0
    }

    companion object {
        private const val WELL_KNOWN_RESOURCE = "/.well-known/oauth-protected-resource"
        private const val OAUTH_HTTP_TIMEOUT_MS = 20_000L
        private const val MAX_OAUTH_BODY_BYTES = 64L * 1024L
        private val AUTH_ERROR_CODES = setOf(
            "invalid_grant",
            "invalid_client",
            "unauthorized_client",
            "invalid_token",
            "access_denied",
        )
        private val RESOURCE_META_REGEX = Regex("""resource_metadata="([^"]+)"""")
    }
}
