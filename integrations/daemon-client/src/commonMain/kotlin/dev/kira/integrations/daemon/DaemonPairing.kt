package dev.kira.integrations.daemon

import io.ktor.http.URLBuilder
import io.ktor.http.Url
import kotlinx.serialization.Serializable

/**
 * Parsed `kira://pair?...` URI used by QR code scanning, manual paste, and SSH bootstrap handoff.
 *
 * Canonical query parameters:
 * - `url`: daemon HTTPS endpoint (`https://<host>:<port>`)
 * - `node`: host `node_id` (`node_<16 hex>`)
 * - `spki`: lowercase 64-char hex SHA-256 of the daemon TLS certificate SPKI
 * - `pubkey`: lowercase 64-char hex Ed25519 host public key
 * - `nonce`: single-use 5-minute pairing nonce
 * - `label`: optional human-readable host label
 */
@Serializable
data class DaemonPairingUri(
    val endpointUrl: String,
    val nodeId: String,
    val spkiSha256: String,
    val hostPubkeyHex: String,
    val pairingNonce: String,
    val label: String = "",
    /** `"spki"` for direct SPKI-pinned self-signed TLS (default) or `"ca"` for CA-verified reverse proxies (Oblien/Cloudflare/nginx). */
    val tlsMode: String = TLS_MODE_SPKI,
    /** Optional Kira Link zero-knowledge E2EE relay base URL (`&relay=...`) for NAT/firewall traversal. */
    val relayUrl: String? = null,
) {
    val isCaProxyMode: Boolean get() = tlsMode.equals(TLS_MODE_CA, ignoreCase = true)

    fun toUriString(): String = URLBuilder("kira://pair").apply {
        parameters.append("url", endpointUrl)
        parameters.append("node", nodeId)
        if (label.isNotBlank()) parameters.append("label", label)
        parameters.append("spki", spkiSha256.lowercase())
        parameters.append("pubkey", hostPubkeyHex.lowercase())
        parameters.append("nonce", pairingNonce)
        if (isCaProxyMode) parameters.append("tls", TLS_MODE_CA)
        relayUrl?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }?.let {
            parameters.append("relay", it)
        }
    }.buildString()

    companion object {
        const val TLS_MODE_SPKI: String = "spki"
        const val TLS_MODE_CA: String = "ca"
        const val CA_SPKI_PREFIX: String = "ca:"
        private val HEX_64 = Regex("^[0-9a-f]{64}$")
        internal val NODE_ID_REGEX = Regex("^[A-Za-z0-9._-]{1,64}$")

        fun encodeStoredSpkiPin(spkiSha256: String, tlsMode: String): String {
            val clean = spkiSha256.trim().lowercase().removePrefix(CA_SPKI_PREFIX)
            return if (tlsMode.equals(TLS_MODE_CA, ignoreCase = true)) "$CA_SPKI_PREFIX$clean" else clean
        }

        fun decodeStoredSpkiPin(stored: String): Pair<Boolean, String> {
            val clean = stored.trim().lowercase()
            return if (clean.startsWith(CA_SPKI_PREFIX)) {
                true to clean.removePrefix(CA_SPKI_PREFIX)
            } else {
                false to clean
            }
        }

        fun parse(raw: String): DaemonPairingUri? {
            val trimmed = raw.trim()
            if (!trimmed.startsWith("kira://pair", ignoreCase = true)) return null
            val parsed = runCatching { Url(trimmed) }.getOrNull() ?: return null
            val endpoint = parsed.parameters["url"]?.trim().orEmpty()
            val node = parsed.parameters["node"]?.trim().orEmpty()
            val spki = parsed.parameters["spki"]?.trim()?.lowercase().orEmpty()
            val pubkey = parsed.parameters["pubkey"]?.trim()?.lowercase().orEmpty()
            val nonce = parsed.parameters["nonce"]?.trim().orEmpty()
            val label = parsed.parameters["label"]?.trim().orEmpty()
            val tlsMode = parsed.parameters["tls"]?.trim()?.lowercase()
                ?.takeIf { it == TLS_MODE_CA || it == TLS_MODE_SPKI }
                ?: TLS_MODE_SPKI
            val rawRelay = parsed.parameters["relay"]?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
            if (rawRelay != null) {
                val relayParsed = runCatching { Url(rawRelay) }.getOrNull() ?: return null
                if (relayParsed.protocol.name.lowercase() !in setOf("https", "http")) return null
            }
            if ((endpoint.isEmpty() && rawRelay == null) || node.isEmpty() || nonce.isEmpty()) return null
            if (!NODE_ID_REGEX.matches(node) || node.contains("..")) return null
            if (!HEX_64.matches(spki) || !HEX_64.matches(pubkey)) return null
            val epUrl = if (endpoint.isNotEmpty()) {
                val u = runCatching { Url(endpoint) }.getOrNull() ?: return null
                if (u.protocol.name.lowercase() !in setOf("https", "http")) return null
                u
            } else {
                null
            }
            return DaemonPairingUri(
                endpointUrl = endpoint.trimEnd('/'),
                nodeId = node,
                spkiSha256 = spki,
                hostPubkeyHex = pubkey,
                pairingNonce = nonce,
                label = label.ifBlank { epUrl?.host ?: node },
                tlsMode = tlsMode,
                relayUrl = rawRelay,
            )
        }
    }
}

/**
 * LAN host discovered via mDNS `_kirad._tcp.local.` (TXT records contain zero secrets).
 */
@Serializable
data class DiscoveredDaemonHost(
    val nodeId: String,
    val label: String,
    val host: String,
    val port: Int = 8443,
    val version: String = "",
    val spkiPrefix: String = "",
) {
    val endpointUrl: String get() = "https://$host:$port"
}

/**
 * Copy-ready fallback installation commands when SSH is unavailable or the user prefers self-install.
 */
object DaemonInstallSnippets {
    const val DEFAULT_INSTALL_SCRIPT_URL: String =
        "https://raw.githubusercontent.com/kira-bots/kirabot/main/daemon/scripts/install.sh"

    private fun shellQuote(value: String): String = "'${value.replace("'", "'\\''")}'"

    fun oneLineCurlCommand(
        installScriptUrl: String = DEFAULT_INSTALL_SCRIPT_URL,
        relayUrl: String? = null,
    ): String {
        val cleanRelay = relayUrl?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
        val quotedUrl = shellQuote(installScriptUrl)
        return if (cleanRelay != null) {
            "curl -fsSL $quotedUrl | KIRA_RELAY_URL=${shellQuote(cleanRelay)} sh"
        } else {
            "curl -fsSL $quotedUrl | sh"
        }
    }

    fun behindProxyCurlCommand(
        publicHttpsUrl: String = "https://<id>.preview.oblien.com",
        installScriptUrl: String = DEFAULT_INSTALL_SCRIPT_URL,
    ): String =
        "curl -fsSL ${shellQuote(installScriptUrl)} | KIRA_PUBLIC_HOST=${shellQuote(publicHttpsUrl)} KIRA_BEHIND_PROXY=1 sh"

    fun dockerComposeSnippet(port: Int = 8443): String =
        """
        services:
          kira-daemon:
            image: ghcr.io/kira-bots/kira-daemon:latest
            restart: unless-stopped
            ports:
              - "$port:8443"
            volumes:
              - kira_daemon_data:/data
            security_opt:
              - no-new-privileges:true
        volumes:
          kira_daemon_data:
        """.trimIndent()
}
