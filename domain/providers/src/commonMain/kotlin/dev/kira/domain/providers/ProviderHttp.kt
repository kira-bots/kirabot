package dev.kira.domain.providers

import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.net.EgressBroker
import dev.kira.core.net.EgressPurpose
import dev.kira.core.net.Origin
import io.ktor.client.HttpClient
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders

/** Shared HTTP helpers for all four provider dialect adapters (PROV-02..05). */
object ProviderHttp {
    /** Opens an egress-brokered [HttpClient] bound to [account]'s origin. */
    fun clientFor(broker: EgressBroker, account: ProviderAccount): Outcome<HttpClient> {
        val origin = Origin.parse(account.baseUrl)
            ?: return Outcome.Failure(KiraError.InvalidRequest("invalid provider base URL for ${account.id}"))
        return Outcome.Success(broker.client(EgressPurpose.PROVIDER, origin))
    }

    /** Joins [baseUrl] and [path] without duplicating slashes. */
    fun endpoint(baseUrl: String, path: String): String {
        val cleanBase = baseUrl.trimEnd('/')
        val cleanPath = if (path.startsWith("/")) path else "/$path"
        return cleanBase + cleanPath
    }

    /**
     * Maps non-2xx provider HTTP responses to typed [KiraError] values without leaking secrets or user content.
     * Distinguishes `insufficient_quota` (non-retryable [KiraError.Quota]) from rate limits ([KiraError.RateLimit]).
     */
    fun mapHttpError(status: Int, bodySnippet: String, headers: Headers = Headers.Empty): KiraError {
        val lower = bodySnippet.lowercase()
        return when (status) {
            401, 403 -> KiraError.Auth("HTTP $status")
            402 -> KiraError.Quota("HTTP 402")
            429 -> {
                if ("insufficient_quota" in lower || "billing" in lower || "credit balance" in lower) {
                    KiraError.Quota("HTTP 429 insufficient_quota")
                } else {
                    val retryAfterMs = headers[HttpHeaders.RetryAfter]?.trim()?.toLongOrNull()?.times(1_000L)
                    KiraError.RateLimit(retryAfterMillis = retryAfterMs, detail = "HTTP 429")
                }
            }
            400, 404, 422 -> KiraError.InvalidRequest("HTTP $status")
            500, 502, 503, 504, 529 -> KiraError.ProviderUnavailable("HTTP $status")
            else -> if (status >= 500) KiraError.ProviderUnavailable("HTTP $status") else KiraError.Unknown("HTTP $status")
        }
    }
}
