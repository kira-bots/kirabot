package dev.kira.integrations.mcp

import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.net.EgressBroker
import dev.kira.core.net.EgressPurpose
import dev.kira.core.net.Origin
import dev.kira.core.net.toKiraError
import dev.kira.domain.providers.OpenRouterAuth
import dev.kira.domain.providers.PkceSession
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Parameters
import io.ktor.http.contentType
import io.ktor.http.encodeURLParameter
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
            val resp = broker.client(purpose, origin).get(metadataUrl)
            if (resp.status.value !in 200..299) {
                return Outcome.Failure(KiraError.ProviderUnavailable("RFC 9728 HTTP ${resp.status.value}"))
            }
            val obj = json.parseToJsonElement(resp.bodyAsText()).jsonObject
            val resource = obj["resource"]?.jsonPrimitive?.contentOrNull ?: metadataUrl
            val servers = obj["authorization_servers"]?.jsonArray.orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull }
            if (servers.isEmpty()) return Outcome.Failure(KiraError.InvalidRequest("no authorization_servers in metadata"))
            Outcome.Success(ProtectedResourceMetadata(resource, servers))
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
        val clean = issuerUrl.trimEnd('/')
        val candidates = authServerMetadataUrls(clean)
        if (candidates.isEmpty()) return Outcome.Failure(KiraError.InvalidRequest("invalid issuer URL"))
        var lastFailure: Outcome<AuthServerMetadata> = Outcome.Failure(KiraError.ProviderUnavailable("RFC 8414 discovery failed"))
        for (wellKnown in candidates) {
            val origin = Origin.parse(wellKnown) ?: continue
            val attempt = try {
                val resp = broker.client(purpose, origin).get(wellKnown)
                if (resp.status.value !in 200..299) {
                    Outcome.Failure(KiraError.ProviderUnavailable("RFC 8414 HTTP ${resp.status.value}"))
                } else {
                    val obj = json.parseToJsonElement(resp.bodyAsText()).jsonObject
                    val authEp = obj["authorization_endpoint"]?.jsonPrimitive?.contentOrNull
                    val tokenEp = obj["token_endpoint"]?.jsonPrimitive?.contentOrNull
                    if (authEp == null || tokenEp == null) {
                        Outcome.Failure(KiraError.InvalidRequest("missing authorization_endpoint or token_endpoint"))
                    } else {
                        Outcome.Success(
                            AuthServerMetadata(
                                issuer = obj["issuer"]?.jsonPrimitive?.contentOrNull ?: clean,
                                authorizationEndpoint = authEp,
                                tokenEndpoint = tokenEp,
                                registrationEndpoint = obj["registration_endpoint"]?.jsonPrimitive?.contentOrNull,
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
            lastFailure = attempt
        }
        return lastFailure
    }

    /** RFC 8414 §3 + OIDC discovery metadata URLs for an issuer (handling issuers with path components). */
    fun authServerMetadataUrls(issuerUrl: String): List<String> {
        val clean = issuerUrl.trimEnd('/')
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
            val resp = broker.client(purpose, origin).post(registrationEndpoint) {
                contentType(ContentType.Application.Json)
                setBody(body)
            }
            if (resp.status.value !in 200..299) {
                return Outcome.Failure(KiraError.ProviderUnavailable("DCR HTTP ${resp.status.value}"))
            }
            val obj = json.parseToJsonElement(resp.bodyAsText()).jsonObject
            val cid = obj["client_id"]?.jsonPrimitive?.contentOrNull
                ?: return Outcome.Failure(KiraError.InvalidRequest("missing client_id from DCR"))
            Outcome.Success(RegisteredOAuthClient(cid, obj["client_secret"]?.jsonPrimitive?.contentOrNull))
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
        val sep = if ('?' in authEndpoint) "&" else "?"
        return pkce to "$authEndpoint$sep$params"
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
        if (expectedState != receivedState) {
            return Outcome.Failure(KiraError.Auth("OAuth state mismatch"))
        }
        val origin = Origin.parse(tokenEndpoint) ?: return Outcome.Failure(KiraError.InvalidRequest("invalid token URL"))
        return try {
            val resp = broker.client(purpose, origin).post(tokenEndpoint) {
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
            }
            parseTokenResponse(resp.status.value, resp.bodyAsText())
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
            val resp = broker.client(purpose, origin).post(tokenEndpoint) {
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
            }
            parseTokenResponse(resp.status.value, resp.bodyAsText())
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Outcome.Failure(t.toKiraError())
        }
    }

    private fun parseTokenResponse(status: Int, body: String): Outcome<OAuthTokenResponse> {
        if (status == 401 || status == 403) return Outcome.Failure(KiraError.Auth("OAuth token HTTP $status"))
        if (status !in 200..299) return Outcome.Failure(KiraError.ProviderUnavailable("OAuth token HTTP $status"))
        val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return Outcome.Failure(KiraError.Unknown("invalid token JSON"))
        val access = obj["access_token"]?.jsonPrimitive?.contentOrNull
            ?: return Outcome.Failure(KiraError.Auth("missing access_token"))
        return Outcome.Success(
            OAuthTokenResponse(
                accessToken = access,
                refreshToken = obj["refresh_token"]?.jsonPrimitive?.contentOrNull,
                expiresInSeconds = obj["expires_in"]?.jsonPrimitive?.longOrNull,
            ),
        )
    }

    companion object {
        private const val WELL_KNOWN_RESOURCE = "/.well-known/oauth-protected-resource"
        private val RESOURCE_META_REGEX = Regex("""resource_metadata="([^"]+)"""")
    }
}
