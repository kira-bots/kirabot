package dev.kira.integrations.daemon

import dev.kira.core.database.db.Kira_daemon
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import kotlinx.serialization.Serializable

@Serializable
data class SshHostKeyInfo(
    val host: String,
    val port: Int,
    val algorithm: String,
    val sha256Fingerprint: String,
    val publicKeyOpenSsh: String = "",
)

@Serializable
data class SshConnectionSpec(
    val host: String,
    val port: Int = 22,
    val username: String,
    /** Explicit user-confirmed TOFU SSH host key SHA-256 fingerprint (`SHA256:...`). */
    val expectedHostKeySha256: String,
    val password: String? = null,
    val privateKeyPem: String? = null,
    val keyPassphrase: String? = null,
    val timeoutSecs: Int = 60,
)

@Serializable
data class SshExecOutput(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
)

@Serializable
data class SshBootstrapOptions(
    val releaseBaseUrl: String = "https://github.com/kira-bots/kira-daemon/releases/latest/download",
    val port: Int = 8443,
    val label: String? = null,
    val dataDir: String? = null,
    val publicHost: String? = null,
    val relayUrl: String? = null,
)

@Serializable
data class SshEd25519Keypair(
    val privateKeyPem: String,
    val publicKeyOpenSsh: String,
    val sha256Fingerprint: String,
)

@Serializable
data class SshTunnelInfo(
    val tunnelId: String,
    val localHost: String = "127.0.0.1",
    val localPort: Int,
)

@Serializable
data class SshTunnelConfig(
    val sshHost: String,
    val sshPort: Int = 22,
    val username: String,
    val expectedHostKeySha256: String,
    val privateKeyPem: String? = null,
    val password: String? = null,
    val remoteHost: String = "127.0.0.1",
    val remotePort: Int = 8443,
    val keyPassphrase: String? = null,
) {
    fun toConnectionSpec(timeoutSecs: Int = 30): SshConnectionSpec = SshConnectionSpec(
        host = sshHost,
        port = sshPort,
        username = username,
        expectedHostKeySha256 = expectedHostKeySha256,
        password = password,
        privateKeyPem = privateKeyPem,
        keyPassphrase = keyPassphrase,
        timeoutSecs = timeoutSecs,
    )
}

@Serializable
data class SshBootstrapBundle(
    val nodeId: String,
    val label: String,
    val version: String,
    val osArch: String,
    val endpointUrl: String,
    val tailscaleUrl: String? = null,
    val relayUrl: String? = null,
    val spkiSha256: String,
    val tlsMode: String = DaemonPairingUri.TLS_MODE_SPKI,
    val hostPubkeyHex: String,
    val pairingNonce: String,
    val expiresAtSecs: Long = 0L,
    val pairingUrl: String,
    val detectedServices: List<String> = emptyList(),
) {
    fun toPairingUri(preferTailscale: Boolean = true): DaemonPairingUri = DaemonPairingUri(
        endpointUrl = (if (preferTailscale) tailscaleUrl else null)?.takeIf { it.isNotBlank() } ?: endpointUrl,
        nodeId = nodeId,
        spkiSha256 = spkiSha256,
        hostPubkeyHex = hostPubkeyHex,
        pairingNonce = pairingNonce,
        label = label,
        tlsMode = tlsMode,
        relayUrl = relayUrl,
    )
}

/**
 * Hexagonal port for SSH operations backed by Rust `kira-ssh-bridge` (`kira_ssh.h`) on JVM/Android/iOS.
 */
interface SshTransportPort {
    val supported: Boolean

    suspend fun probeHostKey(host: String, port: Int = 22): Outcome<SshHostKeyInfo>

    suspend fun exec(spec: SshConnectionSpec, command: String): Outcome<SshExecOutput>

    suspend fun upload(
        spec: SshConnectionSpec,
        data: ByteArray,
        remotePath: String,
        mode: Int = 0x1ED, // 0755
    ): Outcome<Unit>

    suspend fun bootstrapDaemon(
        spec: SshConnectionSpec,
        options: SshBootstrapOptions = SshBootstrapOptions(),
    ): Outcome<SshBootstrapBundle>

    suspend fun generateEd25519Keypair(comment: String = "kira-client"): Outcome<SshEd25519Keypair> =
        Outcome.Failure(KiraError.Policy("SSH keypair generation is not supported on this transport"))

    suspend fun startTunnel(
        spec: SshConnectionSpec,
        remoteHost: String = "127.0.0.1",
        remotePort: Int = 8443,
    ): Outcome<SshTunnelInfo> =
        Outcome.Failure(KiraError.Policy("SSH tunneling is not supported on this transport"))

    fun isTunnelAlive(tunnelId: String): Boolean = false

    fun stopTunnel(tunnelId: String): Boolean = false

    object Unsupported : SshTransportPort {
        override val supported: Boolean = false

        override suspend fun probeHostKey(host: String, port: Int): Outcome<SshHostKeyInfo> =
            Outcome.Failure(KiraError.Policy("Native SSH bridge is not bundled on this target; use 1-line curl or Docker install"))

        override suspend fun exec(spec: SshConnectionSpec, command: String): Outcome<SshExecOutput> =
            Outcome.Failure(KiraError.Policy("Native SSH bridge is not bundled on this target"))

        override suspend fun upload(spec: SshConnectionSpec, data: ByteArray, remotePath: String, mode: Int): Outcome<Unit> =
            Outcome.Failure(KiraError.Policy("Native SSH bridge is not bundled on this target"))

        override suspend fun bootstrapDaemon(spec: SshConnectionSpec, options: SshBootstrapOptions): Outcome<SshBootstrapBundle> =
            Outcome.Failure(KiraError.Policy("Native SSH bridge is not bundled on this target; use 1-line curl or Docker install"))
    }
}

enum class SshBootstrapStage {
    PROBING_HOST_KEY,
    INSTALLING_DAEMON,
    CLAIMING_PAIRING,
    COMPLETED,
}

data class SshBootstrapResult(
    val daemon: Kira_daemon,
    val bundle: SshBootstrapBundle,
)

/**
 * Drives end-to-end 1-tap SSH onboarding:
 * 1. Probe SSH host key (user confirms TOFU fingerprint explicitly in UI).
 * 2. Provision verified `kira-daemon` + hardened service unit via [SshTransportPort.bootstrapDaemon].
 * 3. Claim the single-use 5-minute pairing nonce via [KiraDaemonClient.claimPairing] with SPKI + Ed25519 verification.
 */
class SshBootstrapOrchestrator(
    private val ssh: SshTransportPort,
    private val daemonClient: KiraDaemonClient,
) {
    val nativeSshSupported: Boolean get() = ssh.supported

    suspend fun probeHostKey(host: String, port: Int = 22): Outcome<SshHostKeyInfo> {
        if (host.isBlank() || port !in 1..65_535) {
            return Outcome.Failure(KiraError.InvalidRequest("invalid SSH host or port"))
        }
        return ssh.probeHostKey(host.trim(), port)
    }

    suspend fun installAndPair(
        spec: SshConnectionSpec,
        options: SshBootstrapOptions = SshBootstrapOptions(),
        deviceLabel: String = "Kira Client",
        preferTailscale: Boolean = true,
        onStage: (SshBootstrapStage) -> Unit = {},
    ): Outcome<SshBootstrapResult> {
        if (spec.host.isBlank() || spec.username.isBlank()) {
            return Outcome.Failure(KiraError.InvalidRequest("SSH host and username are required"))
        }
        if (spec.host.any { it == '\r' || it == '\n' || it == '\u0000' } ||
            spec.username.any { it == '\r' || it == '\n' || it == '\u0000' }
        ) {
            return Outcome.Failure(KiraError.InvalidRequest("SSH host and username must not contain control characters"))
        }
        if (spec.port !in 1..65_535 || options.port !in 1..65_535) {
            return Outcome.Failure(KiraError.InvalidRequest("SSH and daemon ports must be in 1..65535"))
        }
        if (spec.expectedHostKeySha256.isBlank()) {
            return Outcome.Failure(KiraError.Policy("confirm the SSH server host key fingerprint before connecting"))
        }
        if (spec.password.isNullOrEmpty() && spec.privateKeyPem.isNullOrBlank()) {
            return Outcome.Failure(KiraError.InvalidRequest("provide an SSH private key or password"))
        }

        val effectiveOptions = if (options.publicHost.isNullOrBlank()) {
            options.copy(publicHost = spec.host.trim())
        } else {
            options
        }

        onStage(SshBootstrapStage.INSTALLING_DAEMON)
        val bundle = when (val boot = ssh.bootstrapDaemon(spec, effectiveOptions)) {
            is Outcome.Failure -> return boot
            is Outcome.Success -> boot.value
        }

        onStage(SshBootstrapStage.CLAIMING_PAIRING)
        val pairingUri = bundle.toPairingUri(preferTailscale = preferTailscale).let { uri ->
            if (uri.relayUrl.isNullOrBlank() && !effectiveOptions.relayUrl.isNullOrBlank()) {
                uri.copy(relayUrl = effectiveOptions.relayUrl.trim().trimEnd('/'))
            } else {
                uri
            }
        }
        // Option A (Kira Link E2EE Relay) & Direct HTTPS: never save SSH credentials at runtime when
        // direct or Kira Link Relay succeeds — SSH is strictly a one-time installer.
        val paired = when (val claimed = daemonClient.claimPairing(pairingUri, deviceLabel)) {
            is Outcome.Success -> claimed.value
            is Outcome.Failure -> {
                // Only fall back to legacy SSH tunnel if no Kira Link relay URL was configured.
                if (pairingUri.relayUrl.isNullOrBlank() && shouldFallbackToSshTunnel(claimed.error)) {
                    val tunnelCfg = provisionTunnelConfig(spec, effectiveOptions.port)
                    when (val tunneled = daemonClient.claimPairingViaSshTunnel(pairingUri, tunnelCfg, deviceLabel)) {
                        is Outcome.Success -> tunneled.value
                        is Outcome.Failure -> return tunneled
                    }
                } else {
                    return claimed
                }
            }
        }

        onStage(SshBootstrapStage.COMPLETED)
        return Outcome.Success(SshBootstrapResult(daemon = paired, bundle = bundle))
    }

    /**
     * Generates a dedicated Ed25519 client keypair, installs its public key into `~/.ssh/authorized_keys`
     * on the remote server, and verifies whether the SSH endpoint accepts key auth. If the host is a
     * token-only SSH bastion (like `ssh.oblien.com`) that rejects container key auth, keeps the user's
     * verified credentials in the hardware-backed `SecretStore` tunnel config.
     */
    private suspend fun provisionTunnelConfig(
        spec: SshConnectionSpec,
        daemonPort: Int,
    ): SshTunnelConfig {
        val base = SshTunnelConfig(
            sshHost = spec.host.trim(),
            sshPort = spec.port,
            username = spec.username.trim(),
            expectedHostKeySha256 = spec.expectedHostKeySha256.trim(),
            privateKeyPem = spec.privateKeyPem,
            password = spec.password,
            remoteHost = "127.0.0.1",
            remotePort = daemonPort,
            keyPassphrase = spec.keyPassphrase,
        )
        if (!spec.privateKeyPem.isNullOrBlank()) {
            return base.copy(password = null)
        }
        val safeComment = "kira-${spec.username.trim().filter { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' }}"
        val keypair = (ssh.generateEd25519Keypair(safeComment) as? Outcome.Success)?.value
            ?: return base
        val cleanPub = keypair.publicKeyOpenSsh.trim()
        if (cleanPub.contains('\n') || cleanPub.contains('\r')) return base
        val escapedPub = cleanPub.replace("'", "'\\''")
        val installCmd = "mkdir -p \"\$HOME/.ssh\" && chmod 700 \"\$HOME/.ssh\" && " +
            "touch \"\$HOME/.ssh/authorized_keys\" && chmod 600 \"\$HOME/.ssh/authorized_keys\" && " +
            "(grep -qxF '$escapedPub' \"\$HOME/.ssh/authorized_keys\" || printf '%s\\n' '$escapedPub' >> \"\$HOME/.ssh/authorized_keys\")"
        val installRes = ssh.exec(spec, installCmd)
        if (installRes is Outcome.Success && installRes.value.exitCode == 0) {
            val keySpec = spec.copy(privateKeyPem = keypair.privateKeyPem, keyPassphrase = null, password = null, timeoutSecs = 15)
            val probeKeyAuth = ssh.exec(keySpec, "true")
            if (probeKeyAuth is Outcome.Success && probeKeyAuth.value.exitCode == 0) {
                return base.copy(privateKeyPem = keypair.privateKeyPem, keyPassphrase = null, password = null)
            }
        }
        return base
    }

    private fun shouldFallbackToSshTunnel(error: KiraError): Boolean = when (error) {
        is KiraError.Network,
        is KiraError.ProviderUnavailable,
        -> true
        is KiraError.Unknown -> {
            val lower = error.detail?.lowercase().orEmpty()
            "refused" in lower || "connect" in lower || "unreachable" in lower || "timeout" in lower ||
                "timed out" in lower || "nsurlerrordomain" in lower || "kcfstreamerrorcodekey" in lower ||
                "reset" in lower
        }
        else -> false
    }
}
