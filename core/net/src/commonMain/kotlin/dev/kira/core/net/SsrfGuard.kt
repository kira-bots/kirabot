package dev.kira.core.net

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext

/** Resolves a host name to addresses. Blocking; callers move it off the main thread. */
fun interface HostResolver {
    /** Returns the addresses for [host], or throws [HostResolutionException]. */
    fun resolve(host: String): List<IpAddress>
}

class HostResolutionException(message: String) : Exception(message)

/** The platform resolver (`InetAddress` on the JVM and Android, `getaddrinfo` on Apple platforms). */
expect fun systemHostResolver(): HostResolver

sealed interface GuardResult {
    /** The request may go to exactly these addresses. */
    data class Allowed(val addresses: List<IpAddress>) : GuardResult

    data class Blocked(val reason: DenialReason, val detail: String) : GuardResult
}

/**
 * SSRF guard for untrusted URLs (`url_read`), architecture §13.
 *
 * Blocks local-only host names, then resolves the host and requires every address to be public. The
 * returned address list is what the connection must use ("resolve, check, pin"): on the JVM and Android the
 * guarded OkHttp DNS returns exactly these addresses, which defeats DNS rebinding. `NSURLSession` cannot pin, so
 * Apple platforms read untrusted URLs over a Network.framework connection to one of these addresses (#122).
 *
 * [allowedLocalHosts] are hosts the user explicitly allowed (for example a NAS on the LAN).
 */
class SsrfGuard(
    private val resolver: HostResolver = systemHostResolver(),
    private val allowedLocalHosts: () -> Set<String> = { emptySet() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun check(origin: Origin): GuardResult = withContext(ioDispatcher) { checkBlocking(origin) }

    fun checkBlocking(origin: Origin): GuardResult {
        if (origin.scheme != "http" && origin.scheme != "https") {
            return GuardResult.Blocked(DenialReason.UNSUPPORTED_SCHEME, origin.scheme)
        }
        return checkHostBlocking(origin.host)
    }

    fun checkHostBlocking(rawHost: String): GuardResult {
        val host = Origin.canonicalHost(rawHost)
        val userAllowed = host in allowedLocalHosts()
        val literal = IpAddress.parse(host)
        if (literal == null && !userAllowed) {
            blockedName(host)?.let { return GuardResult.Blocked(DenialReason.BLOCKED_HOST_NAME, it) }
        }
        val addresses = if (literal != null) {
            listOf(literal)
        } else {
            try {
                resolver.resolve(host)
            } catch (e: HostResolutionException) {
                return GuardResult.Blocked(DenialReason.RESOLUTION_FAILED, e.message ?: host)
            }
        }
        if (addresses.isEmpty()) return GuardResult.Blocked(DenialReason.RESOLUTION_FAILED, host)
        if (!userAllowed) {
            val bad = addresses.firstOrNull { AddressClassifier.classify(it) != AddressClass.PUBLIC }
            if (bad != null) {
                return GuardResult.Blocked(
                    DenialReason.NON_PUBLIC_ADDRESS,
                    "$host resolves to ${AddressClassifier.classify(bad)} address",
                )
            }
        }
        return GuardResult.Allowed(addresses.distinct())
    }

    /** Names that only make sense on a local network, or that can never be a public web host. */
    private fun blockedName(host: String): String? = when {
        host == "localhost" || host.endsWith(".localhost") -> "localhost"
        host.endsWith(".local") -> "mDNS name"
        host.endsWith(".internal") || host.endsWith(".home.arpa") || host.endsWith(".lan") -> "local-network name"
        '.' !in host -> "single-label name"
        host.substringAfterLast('.').let { tld -> tld.all { it.isDigit() } || tld.startsWith("0x") } ->
            "non-canonical numeric host"
        else -> null
    }
}
