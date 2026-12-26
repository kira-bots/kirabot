package dev.kira.domain.mcp

import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.mcp.core.McpError
import dev.kira.mcp.core.McpOutcome

fun McpError.toKiraError(): KiraError = when (this) {
    is McpError.Auth -> KiraError.Auth(detail)
    is McpError.Quota -> KiraError.Quota(detail)
    is McpError.RateLimit -> KiraError.RateLimit(retryAfterMillis = retryAfterMillis, detail = detail)
    is McpError.Network -> KiraError.Network(detail)
    is McpError.InvalidRequest -> KiraError.InvalidRequest(detail)
    is McpError.Policy -> KiraError.Policy(detail)
    is McpError.ProviderUnavailable -> KiraError.ProviderUnavailable(detail)
    McpError.Cancelled -> KiraError.Cancelled
    is McpError.Unknown -> KiraError.Unknown(detail)
}

fun KiraError.toMcpError(): McpError = when (this) {
    is KiraError.Auth -> McpError.Auth(detail)
    is KiraError.Quota -> McpError.Quota(detail)
    is KiraError.RateLimit -> McpError.RateLimit(retryAfterMillis = retryAfterMillis, detail = detail)
    is KiraError.Network -> McpError.Network(detail)
    is KiraError.InvalidRequest -> McpError.InvalidRequest(detail)
    is KiraError.Policy -> McpError.Policy(detail)
    is KiraError.ProviderUnavailable -> McpError.ProviderUnavailable(detail)
    KiraError.Cancelled -> McpError.Cancelled
    is KiraError.Unknown -> McpError.Unknown(detail)
    else -> McpError.Unknown(detail)
}

fun <T> McpOutcome<T>.toKiraOutcome(): Outcome<T> = when (this) {
    is McpOutcome.Success -> Outcome.Success(value)
    is McpOutcome.Failure -> Outcome.Failure(error.toKiraError())
}

fun <T> Outcome<T>.toMcpOutcome(): McpOutcome<T> = when (this) {
    is Outcome.Success -> McpOutcome.Success(value)
    is Outcome.Failure -> McpOutcome.Failure(error.toMcpError())
}
