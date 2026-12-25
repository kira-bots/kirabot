package dev.kira.core.net

import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.content.ByteArrayContent
import io.ktor.http.takeFrom
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.io.Buffer
import kotlinx.io.IOException
import kotlinx.io.readByteArray

class UrlReadResult(
    val finalUrl: String,
    val status: Int,
    val contentType: String?,
    val body: ByteArray,
    val truncated: Boolean,
    val redirects: Int,
)

/**
 * Fetches untrusted URLs for the `url_read` tool. Each hop, including every redirect target, passes the SSRF
 * guard before a connection is made; at most [maxRedirects] redirects are followed and at most [maxBodyBytes]
 * are read. Content from here is untrusted and is tainted by the caller.
 */
class UrlReader internal constructor(
    private val client: HttpClient?,
    private val maxRedirects: Int,
    private val maxBodyBytes: Long,
    /** Set where the HTTP stack cannot pin addresses (iOS, #122): each hop is checked, then fetched pinned. */
    private val pinned: PinnedHops? = null,
) {
    /** The guard and pinned fetcher for platforms whose HTTP stack resolves names itself (#122). */
    internal class PinnedHops(
        val guard: SsrfGuard,
        val fetcher: PinnedHttpFetcher,
        val record: (origin: String, method: String, result: EgressResult, status: Int?, reason: DenialReason?) -> Unit,
    )

    suspend fun read(url: String, headers: Map<String, String> = emptyMap()): Outcome<UrlReadResult> {
        var current = runCatching { Url(url) }.getOrNull()
            ?: return Outcome.Failure(KiraError.InvalidRequest("malformed URL"))
        var currentHeaders = headers
        var redirects = 0
        while (true) {
            if (current.user != null || current.password != null) {
                return Outcome.Failure(KiraError.Policy("credentials in URL"))
            }
            val outcome = try {
                if (pinned != null) {
                    pinnedHop(pinned, current, redirects, method = "GET", body = null, contentType = null, headers = currentHeaders)
                } else {
                    clientHop(checkNotNull(client), current, redirects, method = "GET", body = null, contentType = null, headers = currentHeaders)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                return Outcome.Failure(t.toKiraError())
            }
            when (outcome) {
                is Hop.Done -> return Outcome.Success(outcome.result)
                is Hop.Redirect -> {
                    redirects++
                    if (redirects > maxRedirects) {
                        return Outcome.Failure(KiraError.Policy("${DenialReason.TOO_MANY_REDIRECTS}"))
                    }
                    if (Origin.of(outcome.target) != Origin.of(current)) {
                        currentHeaders = stripSensitiveHeaders(currentHeaders)
                    }
                    current = outcome.target
                }
            }
        }
    }

    /**
     * SSRF-guarded HTTP POST (for public search endpoints such as DuckDuckGo Lite or BYOK search APIs).
     * Never forwards request bodies or cross-origin credentials across redirects; redirect hops degrade to GET.
     */
    suspend fun post(
        url: String,
        body: String,
        contentType: String = "application/x-www-form-urlencoded",
        headers: Map<String, String> = emptyMap(),
    ): Outcome<UrlReadResult> = request(
        method = "POST",
        url = url,
        body = body,
        contentType = contentType,
        headers = headers,
    )

    /**
     * SSRF-guarded HTTP request supporting `GET`, `POST`, `PUT`, and `PATCH`.
     * Never forwards request bodies or cross-origin credentials across redirects; redirect hops degrade to GET.
     */
    suspend fun request(
        method: String,
        url: String,
        body: String? = null,
        contentType: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): Outcome<UrlReadResult> {
        val normalizedMethod = method.trim().uppercase()
        if (normalizedMethod !in setOf("GET", "POST", "PUT", "PATCH")) {
            return Outcome.Failure(KiraError.InvalidRequest("unsupported HTTP method: $method"))
        }
        var current = runCatching { Url(url) }.getOrNull()
            ?: return Outcome.Failure(KiraError.InvalidRequest("malformed URL"))
        var currentHeaders = headers
        var redirects = 0
        var activeMethod = normalizedMethod
        var activeBody: ByteArray? = if (normalizedMethod == "GET") null else body?.encodeToByteArray()
        var activeContentType: String? = if (normalizedMethod == "GET" || body == null) null else contentType
        while (true) {
            if (current.user != null || current.password != null) {
                return Outcome.Failure(KiraError.Policy("credentials in URL"))
            }
            val outcome = try {
                if (pinned != null) {
                    pinnedHop(pinned, current, redirects, activeMethod, activeBody, activeContentType, currentHeaders)
                } else {
                    clientHop(checkNotNull(client), current, redirects, activeMethod, activeBody, activeContentType, currentHeaders)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                return Outcome.Failure(t.toKiraError())
            }
            when (outcome) {
                is Hop.Done -> return Outcome.Success(outcome.result)
                is Hop.Redirect -> {
                    redirects++
                    if (redirects > maxRedirects) {
                        return Outcome.Failure(KiraError.Policy("${DenialReason.TOO_MANY_REDIRECTS}"))
                    }
                    if (Origin.of(outcome.target) != Origin.of(current)) {
                        currentHeaders = stripSensitiveHeaders(currentHeaders)
                    }
                    current = outcome.target
                    activeMethod = "GET"
                    activeBody = null
                    activeContentType = null
                }
            }
        }
    }

    private fun stripSensitiveHeaders(headers: Map<String, String>): Map<String, String> {
        if (headers.isEmpty()) return headers
        return headers.filterKeys { key ->
            val lower = key.lowercase()
            lower != "authorization" &&
                lower != "proxy-authorization" &&
                lower != "cookie" &&
                "token" !in lower &&
                "secret" !in lower &&
                "api-key" !in lower &&
                "apikey" !in lower &&
                "auth" !in lower
        }
    }

    private suspend fun clientHop(
        client: HttpClient,
        current: Url,
        redirects: Int,
        method: String,
        body: ByteArray?,
        contentType: String?,
        headers: Map<String, String>,
    ): Hop {
        val httpMethod = when (method.uppercase()) {
            "GET" -> HttpMethod.Get
            "POST" -> HttpMethod.Post
            "PUT" -> HttpMethod.Put
            "PATCH" -> HttpMethod.Patch
            else -> throw IOException("unsupported HTTP method: $method")
        }
        val statement = client.prepareRequest(current) {
            this.method = httpMethod
            headers.forEach { (k, v) -> header(k, v) }
            if (body != null && httpMethod != HttpMethod.Get) {
                val parsedType = contentType?.takeIf { it.isNotBlank() }?.let {
                    runCatching { ContentType.parse(it) }.getOrNull()
                } ?: ContentType.Application.FormUrlEncoded
                setBody(ByteArrayContent(body, parsedType))
            }
        }
        return statement.execute { response: HttpResponse ->
            val status = response.status.value
            val location = response.headers[HttpHeaders.Location]
            if (status in 300..399 && location != null) {
                Hop.Redirect(URLBuilder(current).takeFrom(location).build())
            } else {
                val channel = response.bodyAsChannel()
                val buffer = ByteArray(8 * 1024)
                val out = Buffer()
                var truncated = false
                while (true) {
                    val n = channel.readAvailable(buffer, 0, buffer.size)
                    if (n == -1) break
                    val room = maxBodyBytes - out.size
                    if (n > room) {
                        out.write(buffer, 0, room.toInt())
                        truncated = true
                        break
                    }
                    out.write(buffer, 0, n)
                }
                Hop.Done(
                    UrlReadResult(
                        finalUrl = current.toString(),
                        status = status,
                        contentType = response.headers[HttpHeaders.ContentType],
                        body = out.readByteArray(),
                        truncated = truncated,
                        redirects = redirects,
                    ),
                )
            }
        }
    }

    /**
     * One hop on a platform that cannot pin through its HTTP stack (#122): the guard approves the host's addresses,
     * and the connection goes to one of exactly those, so a second lookup can never pick another address.
     */
    private suspend fun pinnedHop(
        pinned: PinnedHops,
        current: Url,
        redirects: Int,
        method: String,
        body: ByteArray?,
        contentType: String?,
        headers: Map<String, String>,
    ): Hop {
        val origin = Origin.of(current)
            ?: throw EgressDeniedException(DenialReason.UNSUPPORTED_SCHEME, current.protocol.name)
        val addresses = when (val r = pinned.guard.check(origin)) {
            is GuardResult.Allowed -> r.addresses
            is GuardResult.Blocked -> {
                pinned.record(origin.toString(), method, EgressResult.BLOCKED, null, r.reason)
                throw EgressDeniedException(r.reason, r.detail)
            }
        }
        val normalizedMethod = method.uppercase()
        val response = try {
            if (normalizedMethod == "GET") {
                pinned.fetcher.get(current, addresses, maxBodyBytes, headers)
            } else {
                pinned.fetcher.send(
                    method = normalizedMethod,
                    url = current,
                    addresses = addresses,
                    maxBodyBytes = maxBodyBytes,
                    body = body,
                    contentType = contentType,
                    extraHeaders = headers,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            pinned.record(origin.toString(), method, EgressResult.FAILED, null, null)
            throw t
        }
        pinned.record(origin.toString(), method, EgressResult.COMPLETED, response.status, null)
        val location = response.headers["location"]
        return if (response.status in 300..399 && location != null) {
            Hop.Redirect(URLBuilder(current).takeFrom(location).build())
        } else {
            Hop.Done(
                UrlReadResult(
                    finalUrl = current.toString(),
                    status = response.status,
                    contentType = response.headers["content-type"],
                    body = response.body,
                    truncated = response.truncated,
                    redirects = redirects,
                ),
            )
        }
    }

    private sealed interface Hop {
        class Done(val result: UrlReadResult) : Hop

        class Redirect(val target: Url) : Hop
    }
}
