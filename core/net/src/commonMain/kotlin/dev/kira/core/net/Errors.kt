package dev.kira.core.net

import dev.kira.core.model.KiraError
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
    var t: Throwable? = this
    while (t != null) {
        when (t) {
            is EgressDeniedException -> return KiraError.Policy("${t.reason}")
            is CancellationException -> return KiraError.Cancelled
            is HttpRequestTimeoutException -> return KiraError.Network("timeout")
            else -> Unit
        }
        t = t.cause
    }
    return if (this is IOException) KiraError.Network(this::class.simpleName) else KiraError.Unknown(this::class.simpleName)
}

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
