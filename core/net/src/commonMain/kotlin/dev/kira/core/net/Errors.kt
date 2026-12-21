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
    val detail = chain.firstNotNullOfOrNull { sanitizeErrorDetail(it.message) } ?: this::class.simpleName
    return if (chain.any { isTransportFailure(it) }) KiraError.Network(detail) else KiraError.Unknown(detail)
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
