package dev.kira.core.net

import io.ktor.http.Url

/** Why Kira is making a request. Every client the broker hands out is bound to one purpose. */
enum class EgressPurpose {
    /** Model provider APIs, including user-configured OpenAI-compatible local servers. */
    PROVIDER,

    /** User-configured MCP servers. */
    MCP,

    /** Paired T3 Code machines. */
    T3,

    /** OAuth issuers discovered for configured accounts, servers and machines. */
    OAUTH,

    /** The static Kira domain: association files, the signed catalog and the release manifest. */
    KIRA_DOMAIN,

    /** Live voice WebSocket sessions to a configured provider. */
    VOICE,

    /** The `url_read` tool: untrusted, model- or user-supplied URLs behind the SSRF guard. */
    URL_READ,

    /** User-approved outgoing webhooks from `webhook_call` (HITL-gated and SSRF-checked). */
    WEBHOOK,

    /** Paired self-hosted `kira-daemon` companion servers (SPKI-pinned TLS + Ed25519). */
    DAEMON,

    /** User-configured private/BYOK search backends such as self-hosted SearXNG. */
    SEARCH,

    /** End-to-end encrypted multi-device sync endpoints (WebDAV, S3, or daemon sync hub). */
    SYNC,

    /** Zero-knowledge stateless APNs/FCM push relay carrying opaque E2EE ciphertext envelopes. */
    PUSH_RELAY,

    /** Optional developer-configured debug log sink endpoint. */
    DEBUG_SINK,
}

/** Scheme, canonical host and effective port. Paths never matter for egress decisions. */
data class Origin(val scheme: String, val host: String, val port: Int) {
    init {
        require(scheme == scheme.lowercase()) { "scheme must be lowercase" }
        require(host.isNotEmpty() && host == canonicalHost(host)) { "host must be canonical" }
        require(port in 1..65_535) { "port out of range" }
    }

    val isCleartext: Boolean get() = scheme == "http" || scheme == "ws"

    override fun toString(): String {
        val h = if (':' in host) "[$host]" else host
        return "$scheme://$h:$port"
    }

    companion object {
        private val supportedSchemes = setOf("http", "https", "ws", "wss")

        fun of(url: Url): Origin? {
            val scheme = url.protocol.name.lowercase()
            if (scheme !in supportedSchemes || url.host.isEmpty()) return null
            return Origin(scheme, canonicalHost(url.host), url.port)
        }

        fun parse(url: String): Origin? = runCatching { of(Url(url)) }.getOrNull()

        /** Lowercase, no trailing dot, no IPv6 brackets. */
        fun canonicalHost(host: String): String = host.trim().removePrefix("[").removeSuffix("]").trimEnd('.').lowercase()
    }
}

/**
 * One allowlist entry. The app computes the allowlist from configured provider accounts, MCP servers,
 * T3 machines, their OAuth issuers and the static Kira domain (architecture §13).
 *
 * [allowCleartext] exists for user-configured local servers such as `http://localhost:8080`; it is never
 * set for remote destinations.
 */
data class AllowedDestination(
    val origin: Origin,
    val purposes: Set<EgressPurpose>,
    val allowCleartext: Boolean = false,
    val label: String,
)
