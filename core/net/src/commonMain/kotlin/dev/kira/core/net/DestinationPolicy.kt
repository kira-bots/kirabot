package dev.kira.core.net

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class DenialReason {
    NOT_ALLOWLISTED,
    PURPOSE_MISMATCH,
    BOUND_ORIGIN_MISMATCH,
    CLEARTEXT_NOT_ALLOWED,
    UNSUPPORTED_SCHEME,
    BLOCKED_HOST_NAME,
    NON_PUBLIC_ADDRESS,
    RESOLUTION_FAILED,
    TOO_MANY_REDIRECTS,
}

sealed interface EgressDecision {
    data object Allowed : EgressDecision

    data class Denied(val reason: DenialReason, val detail: String? = null) : EgressDecision
}

/**
 * The destination allowlist. It is evaluated on every request, so removing an account or server takes
 * effect immediately for clients that were already handed out.
 */
class DestinationPolicy(initial: Collection<AllowedDestination> = emptyList()) {
    private val state = MutableStateFlow(initial.toList())

    /** Current allowlist, for the privacy view. */
    val destinations: StateFlow<List<AllowedDestination>> = state.asStateFlow()

    fun replaceAll(entries: Collection<AllowedDestination>) {
        state.value = entries.toList()
    }

    /**
     * Atomically replaces all destinations matching any purpose in [purposes] while preserving
     * destinations owned by other subsystems (e.g., MCP, T3, providers) without a drop window.
     */
    fun replaceForPurposes(purposes: Set<EgressPurpose>, entries: Collection<AllowedDestination>) {
        val next = entries.toList()
        state.update { current ->
            current.filter { entry -> entry.purposes.none { it in purposes } } + next
        }
    }

    /** Decides a request to an allowlisted destination. `URL_READ` is decided by [SsrfGuard] instead. */
    fun decide(purpose: EgressPurpose, origin: Origin): EgressDecision {
        require(purpose != EgressPurpose.URL_READ) { "url_read requests are decided by SsrfGuard" }
        val matches = state.value.filter { it.origin == origin }
        if (matches.isEmpty()) return EgressDecision.Denied(DenialReason.NOT_ALLOWLISTED, origin.toString())
        val forPurpose = matches.filter { purpose in it.purposes }
        if (forPurpose.isEmpty()) return EgressDecision.Denied(DenialReason.PURPOSE_MISMATCH, "$purpose -> $origin")
        if (origin.isCleartext && forPurpose.none { it.allowCleartext }) {
            return EgressDecision.Denied(DenialReason.CLEARTEXT_NOT_ALLOWED, origin.toString())
        }
        return EgressDecision.Allowed
    }
}
