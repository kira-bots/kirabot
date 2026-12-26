package dev.kira.core.net

import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.security.net.NetError
import dev.kira.security.net.NetOutcome
import dev.kira.security.net.statusToNetError
import dev.kira.security.net.toNetError
import io.ktor.client.statement.HttpResponse

fun NetError.toKiraError(): KiraError = when (this) {
    is NetError.Auth -> KiraError.Auth(detail)
    is NetError.Quota -> KiraError.Quota(detail)
    is NetError.RateLimit -> KiraError.RateLimit(retryAfterMillis = retryAfterMillis, detail = detail)
    is NetError.Network -> KiraError.Network(detail)
    is NetError.InvalidRequest -> KiraError.InvalidRequest(detail)
    is NetError.Policy -> KiraError.Policy(detail)
    is NetError.ProviderUnavailable -> KiraError.ProviderUnavailable(detail)
    NetError.Cancelled -> KiraError.Cancelled
    is NetError.Unknown -> KiraError.Unknown(detail)
}

fun KiraError.toNetError(): NetError = when (this) {
    is KiraError.Auth -> NetError.Auth(detail)
    is KiraError.Quota -> NetError.Quota(detail)
    is KiraError.RateLimit -> NetError.RateLimit(retryAfterMillis = retryAfterMillis, detail = detail)
    is KiraError.Network -> NetError.Network(detail)
    is KiraError.InvalidRequest -> NetError.InvalidRequest(detail)
    is KiraError.Policy -> NetError.Policy(detail)
    is KiraError.ProviderUnavailable -> NetError.ProviderUnavailable(detail)
    KiraError.Cancelled -> NetError.Cancelled
    is KiraError.Unknown -> NetError.Unknown(detail)
    else -> NetError.Unknown(detail)
}

fun <T> NetOutcome<T>.toKiraOutcome(): Outcome<T> = when (this) {
    is NetOutcome.Success -> Outcome.Success(value)
    is NetOutcome.Failure -> Outcome.Failure(error.toKiraError())
}

/** Maps a failure from an egress broker client to a [KiraError]. */
fun Throwable.toKiraError(): KiraError = toNetError().toKiraError()

/** Maps an unsuccessful HTTP status to a [KiraError]; null for 1xx–3xx responses. */
fun HttpResponse.statusToKiraError(): KiraError? = statusToNetError()?.toKiraError()

/** Returns true when [error] represents a transient stale-socket / reset / timeout failure. */
fun isTransientNetworkFailure(error: KiraError): Boolean =
    dev.kira.security.net.isTransientNetworkFailure(error.toNetError())
