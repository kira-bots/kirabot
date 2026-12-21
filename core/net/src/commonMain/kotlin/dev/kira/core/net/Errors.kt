package dev.kira.core.net

import dev.kira.core.model.KiraError
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.io.IOException

/** Thrown by broker clients when the policy or the SSRF guard blocks a request. Maps to [KiraError.Policy]. */
class EgressDeniedException(val reason: DenialReason, val detail: String?) :
    IOException("Egress denied: $reason${detail?.let { " ($it)" } ?: ""}")

/** Maps a failure from a broker client to a [KiraError]. */
fun Throwable.toKiraError(): KiraError {
    val chain = generateSequence(this) { it.cause }.take(16).toList()
    for (t in chain) {
        when (t) {
            is EgressDeniedException -> return KiraError.Policy("${t.reason}")
            is CancellationException -> return KiraError.Cancelled
            else -> Unit
        }
    }
    for (t in chain) {
        if (isTlsOrSpkiFailure(t)) {
            val reason = sanitizeErrorDetail(t.message) ?: t::class.simpleName ?: "certificate rejected"
            return KiraError.Network("TLS certificate / SPKI pin verification failed: $reason")
        }
    }
    for (t in chain) {
        if (isTimeoutFailure(t)) {
            return KiraError.Network("Connection timed out — host unreachable or port blocked")
        }
    }
    for (t in chain) {
        if (isTransientResetThrowable(t)) {
            return KiraError.Network("Network connection was reset by peer")
        }
    }
    val detail = chain.firstNotNullOfOrNull { sanitizeErrorDetail(it.message) } ?: this::class.simpleName
    return if (chain.any { isTransportFailure(it) }) KiraError.Network(detail) else KiraError.Unknown(detail)
}

/**
 * Returns true when [error] represents a transient stale-socket / connection-reset / timeout failure
 * (e.g. iOS `NSURLErrorDomain Code=-1005`, `_kCFStreamErrorCodeKey=54` / `ECONNRESET`, `EPIPE`,
 * `ClosedReceiveChannelException`, or pre-token idle timeout) that is safe to retry on a fresh socket
 * before any streaming tokens have been emitted.
 */
fun isTransientNetworkFailure(error: KiraError): Boolean {
    if (error !is KiraError.Network) return false
    val lower = error.detail?.lowercase().orEmpty()
    if (lower.isEmpty()) return true
    if ("spki" in lower || "certificate" in lower || "tls" in lower || "-1202" in lower) return false
    if ("connection refused" in lower || "econnrefused" in lower || "cannot find host" in lower || "-1003" in lower) return false
    return "-1005" in lower ||
        "-1001" in lower ||
        "-1004" in lower ||
        "-1009" in lower ||
        "_kcfstreamerrorcodekey=54" in lower ||
        "_kcfstreamerrorcodekey=53" in lower ||
        "_kcfstreamerrorcodekey=32" in lower ||
        "_kcfstreamerrorcodekey=57" in lower ||
        "econnreset" in lower ||
        "econnaborted" in lower ||
        "enotconn" in lower ||
        "epipe" in lower ||
        "broken pipe" in lower ||
        "connection reset" in lower ||
        "connection was reset" in lower ||
        "connection abort" in lower ||
        "network connection was lost" in lower ||
        "network connection failed" in lower ||
        "could not connect to the server" in lower ||
        "no internet connection" in lower ||
        "socket is not connected" in lower ||
        "timed out" in lower ||
        "timeout" in lower ||
        "stream ended before completion" in lower ||
        "closedreceivechannel" in lower ||
        "unexpected end of stream" in lower ||
        "eof" in lower
}

private fun isTransientResetThrowable(t: Throwable): Boolean {
    val simpleName = t::class.simpleName.orEmpty()
    if (simpleName == "ClosedReceiveChannelException" || simpleName == "EOFException") return true
    val lower = t.message?.lowercase().orEmpty()
    return "-1005" in lower ||
        "_kcfstreamerrorcodekey=54" in lower ||
        "_kcfstreamerrorcodekey=53" in lower ||
        "_kcfstreamerrorcodekey=32" in lower ||
        "_kcfstreamerrorcodekey=57" in lower ||
        "econnreset" in lower ||
        "econnaborted" in lower ||
        "enotconn" in lower ||
        "epipe" in lower ||
        "broken pipe" in lower ||
        "connection reset" in lower ||
        "connection abort" in lower ||
        "network connection was lost" in lower ||
        "socket is not connected" in lower ||
        "unexpected end of stream" in lower
}

private fun isTransportFailure(t: Throwable): Boolean {
    if (t is IOException) return true
    val simpleName = t::class.simpleName.orEmpty()
    if (simpleName in TRANSPORT_EXCEPTION_NAMES) return true
    val lower = t.message?.lowercase().orEmpty()
    return "nsurlerrordomain" in lower ||
        "_kcfstreamerrorcodekey" in lower ||
        "kcferrordomaincf" in lower ||
        "connection refused" in lower ||
        "could not connect to the server" in lower ||
        "econnrefused" in lower ||
        "enetunreach" in lower ||
        "ehostunreach" in lower ||
        "network is unreachable" in lower ||
        "host is unreachable" in lower ||
        "failed to connect" in lower ||
        "cannot connect to host" in lower
}

private fun isTimeoutFailure(t: Throwable): Boolean {
    if (t is HttpRequestTimeoutException || t is ConnectTimeoutException || t is SocketTimeoutException) {
        return true
    }
    val simpleName = t::class.simpleName.orEmpty()
    if (simpleName in TIMEOUT_EXCEPTION_NAMES) return true
    val lower = t.message?.lowercase().orEmpty()
    return "-1001" in lower || "timed out" in lower || "timeout" in lower
}

private fun isTlsOrSpkiFailure(t: Throwable): Boolean {
    val simpleName = t::class.simpleName.orEmpty()
    if (simpleName in TLS_EXCEPTION_NAMES) return true
    val lower = t.message?.lowercase().orEmpty()
    return "spki" in lower ||
        "-1202" in lower ||
        "untrusted" in lower ||
        "servercertificate" in lower ||
        ("certificate" in lower && ("pin" in lower || "verify" in lower || "trust" in lower || "handshake" in lower))
}

private fun sanitizeErrorDetail(raw: String?): String? {
    if (raw.isNullOrBlank()) return null
    val collapsed = raw.replace('\r', ' ').replace('\n', ' ').trim()
    if (collapsed.isEmpty()) return null
    val lower = collapsed.lowercase()
    // Never leak raw Objective-C NSError UserInfo / hex pointer dumps into user-facing error details.
    if ("nsurlerrordomain" in lower || "nsunderlyingerror=" in lower || "_kcfstreamerrorcodekey" in lower) {
        return when {
            "-1005" in lower || "_kcfstreamerrorcodekey=54" in lower || "_kcfstreamerrorcodekey=53" in lower || "_kcfstreamerrorcodekey=32" in lower || "_kcfstreamerrorcodekey=57" in lower -> "Network connection was reset by peer"
            "-1001" in lower -> "Connection timed out"
            "-1009" in lower -> "No internet connection"
            "-1004" in lower -> "Could not connect to the server"
            "-1003" in lower -> "Server hostname could not be resolved"
            else -> "Network connection failed"
        }
    }
    // Strip query strings that might carry tokens or credentials in raw exception messages.
    val scrubbed = QUERY_PARAM_REGEX.replace(collapsed, "?<redacted>")
    return scrubbed.take(200)
}

private val TRANSPORT_EXCEPTION_NAMES = setOf(
    "DarwinHttpRequestException",
    "ConnectException",
    "UnknownHostException",
    "NoRouteToHostException",
    "SocketException",
    "UnresolvedAddressException",
    "ClosedReceiveChannelException",
)

private val TIMEOUT_EXCEPTION_NAMES = setOf(
    "HttpRequestTimeoutException",
    "ConnectTimeoutException",
    "SocketTimeoutException",
    "TimeoutCancellationException",
)

private val TLS_EXCEPTION_NAMES = setOf(
    "SSLHandshakeException",
    "SSLPeerUnverifiedException",
    "SSLException",
    "CertificateException",
    "CertPathValidatorException",
)

private val QUERY_PARAM_REGEX = Regex("""\?[^\s)\]]+""")

/** Maps an unsuccessful HTTP status to a [KiraError]; null for 1xx–3xx and 2xx responses. */
fun HttpResponse.statusToKiraError(): KiraError? {
    val code = status.value
    if (code < 400) return null
    val detail = "HTTP $code"
    return when {
        status == HttpStatusCode.Unauthorized || status == HttpStatusCode.Forbidden -> KiraError.Auth(detail)
        status == HttpStatusCode.PaymentRequired -> KiraError.Quota(detail)
        status == HttpStatusCode.TooManyRequests ->
            KiraError.RateLimit(retryAfterMillis = headers[HttpHeaders.RetryAfter]?.toLongOrNull()?.times(1_000), detail)
        status == HttpStatusCode.RequestTimeout -> KiraError.Network(detail)
        code in 400..499 -> KiraError.InvalidRequest(detail)
        else -> KiraError.ProviderUnavailable(detail)
    }
}
