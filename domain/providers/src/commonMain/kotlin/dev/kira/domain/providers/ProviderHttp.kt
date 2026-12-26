package dev.kira.domain.providers

import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.Origin
import io.ktor.client.HttpClient
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/** Structured summary parsed from a provider's JSON error envelope (Issue #34). */
data class ParsedProviderError(
    val code: String?,
    val type: String?,
    val message: String?,
)

/** Shared HTTP helpers for all four provider dialect adapters (PROV-02..05). */
object ProviderHttp {
    private val json = Json { ignoreUnknownKeys = true }
    private val secretPatterns = listOf(
        Regex("""(?i)Bearer\s+[A-Za-z0-9._~+/=-]{8,}"""),
        Regex("""sk-(?:proj-|ant-api\d+-|or-v1-)?[A-Za-z0-9_-]{12,}"""),
        Regex("""AIza[0-9A-Za-z_-]{20,}"""),
        Regex("""(?:gsk_|xai-|hf_|ghp_|gho_|xox[baprs]-)[A-Za-z0-9_-]{10,}"""),
    )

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
     * Parses OpenAI, Anthropic, and Gemini JSON error envelopes (`error.code`, `error.type`/`status`,
     * and a short redacted `error.message`) without leaking credentials (Issue #34).
     */
    fun parseErrorEnvelope(bodySnippet: String): ParsedProviderError? {
        val trimmed = bodySnippet.trim()
        if (!trimmed.startsWith("{")) return null
        val root = runCatching { json.parseToJsonElement(trimmed) as? JsonObject }.getOrNull() ?: return null
        val errObj = (root["error"] as? JsonObject) ?: root
        val code = errObj["code"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val type = (errObj["type"] ?: errObj["status"])?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val rawMessage = errObj["message"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        if (code == null && type == null && rawMessage == null) return null
        return ParsedProviderError(
            code = code,
            type = type,
            message = rawMessage?.let(::redactSnippet),
        )
    }

    private fun redactSnippet(raw: String): String {
        var cleaned = raw.replace(Regex("""[\r\n\t]+"""), " ").trim()
        for (pattern in secretPatterns) {
            cleaned = cleaned.replace(pattern, "[REDACTED]")
        }
        return if (cleaned.length <= 160) cleaned else cleaned.take(157) + "..."
    }

    private fun formatDetail(status: Int, parsed: ParsedProviderError?): String {
        if (parsed == null) return "HTTP $status"
        val tag = listOfNotNull(parsed.code, parsed.type?.takeIf { it != parsed.code }).joinToString("/")
        val isModelUnavailable = parsed.code.equals("model_not_found", ignoreCase = true) ||
            (status == 404 && parsed.message?.lowercase()?.contains("model") == true)
        return buildString {
            append("HTTP ")
            append(status)
            if (tag.isNotBlank()) {
                append(" (")
                append(tag)
                append(")")
            }
            if (isModelUnavailable) {
                append(": model not available for this account")
                if (!parsed.message.isNullOrBlank()) {
                    append(" — ")
                    append(parsed.message)
                }
            } else if (!parsed.message.isNullOrBlank()) {
                append(": ")
                append(parsed.message)
            }
        }
    }

    /**
     * Maps non-2xx provider HTTP responses to typed [KiraError] values while preserving parsed provider
     * error codes, types, and redacted messages without leaking secrets (Issue #34).
     * Distinguishes `insufficient_quota` (non-retryable [KiraError.Quota]) from rate limits ([KiraError.RateLimit]).
     */
    fun mapHttpError(status: Int, bodySnippet: String, headers: Headers = Headers.Empty): KiraError {
        val parsed = parseErrorEnvelope(bodySnippet)
        val detail = formatDetail(status, parsed)
        val lower = bodySnippet.lowercase()
        val codeLower = parsed?.code?.lowercase().orEmpty()
        return when (status) {
            401, 403 -> KiraError.Auth(detail)
            402 -> KiraError.Quota(detail)
            429 -> {
                if (codeLower == "insufficient_quota" ||
                    codeLower == "billing_hard_limit_reached" ||
                    codeLower == "billing_not_active" ||
                    "insufficient_quota" in lower ||
                    "billing_hard_limit" in lower ||
                    "exceeded your current quota" in lower ||
                    "credit balance" in lower
                ) {
                    KiraError.Quota(if ("insufficient_quota" in detail.lowercase()) detail else "$detail (insufficient_quota)")
                } else {
                    val retryAfterMs = headers["retry-after-ms"]?.trim()?.toLongOrNull()
                        ?: headers[HttpHeaders.RetryAfter]?.trim()?.toDoubleOrNull()?.let { (it * 1_000.0).toLong() }
                    KiraError.RateLimit(retryAfterMillis = retryAfterMs?.coerceAtLeast(0L), detail = detail)
                }
            }
            // Gemini refuses a bad key with 400 INVALID_ARGUMENT and reason API_KEY_INVALID: the account needs fixing.
            400 -> if ("api_key_invalid" in lower || "api key not valid" in lower) KiraError.Auth(detail) else KiraError.InvalidRequest(detail)
            404, 422 -> KiraError.InvalidRequest(detail)
            500, 502, 503, 504, 529 -> KiraError.ProviderUnavailable(detail)
            else -> if (status >= 500) KiraError.ProviderUnavailable(detail) else KiraError.Unknown(detail)
        }
    }
}
