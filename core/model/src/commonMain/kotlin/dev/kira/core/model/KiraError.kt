package dev.kira.core.model

/**
 * Every expected failure that crosses a module boundary (architecture §3).
 *
 * [retryable] says whether repeating the same request may succeed. It never authorizes retrying an
 * external write: effects follow the effect-broker rules, and an unknown outcome stays uncertain.
 * [messageKey] selects the localized user message; [detail] is for diagnostics and must never contain
 * secrets or message content.
 */
sealed interface KiraError {
    val retryable: Boolean
    val messageKey: String
    val detail: String?

    data class Network(override val detail: String? = null) : KiraError {
        override val retryable = true
        override val messageKey = "error.network"
    }

    data class Auth(override val detail: String? = null) : KiraError {
        override val retryable = false
        override val messageKey = "error.auth"
    }

    /** [retryAfterMillis] comes from the server when it says when to retry. */
    data class RateLimit(val retryAfterMillis: Long? = null, override val detail: String? = null) : KiraError {
        override val retryable = true
        override val messageKey = "error.rate_limit"
    }

    data class Quota(override val detail: String? = null) : KiraError {
        override val retryable = false
        override val messageKey = "error.quota"
    }

    data class InvalidRequest(override val detail: String? = null) : KiraError {
        override val retryable = false
        override val messageKey = "error.invalid_request"
    }

    data class ProviderUnavailable(override val detail: String? = null) : KiraError {
        override val retryable = true
        override val messageKey = "error.provider_unavailable"
    }

    data object Cancelled : KiraError {
        override val retryable = false
        override val messageKey = "error.cancelled"
        override val detail: String? = null
    }

    data class Storage(override val detail: String? = null) : KiraError {
        override val retryable = false
        override val messageKey = "error.storage"
    }

    data class Permission(override val detail: String? = null) : KiraError {
        override val retryable = false
        override val messageKey = "error.permission"
    }

    /** Blocked by Kira's own policy, for example an egress destination that is not allowed. */
    data class Policy(override val detail: String? = null) : KiraError {
        override val retryable = false
        override val messageKey = "error.policy"
    }

    data class Unknown(override val detail: String? = null) : KiraError {
        override val retryable = false
        override val messageKey = "error.unknown"
    }
}
