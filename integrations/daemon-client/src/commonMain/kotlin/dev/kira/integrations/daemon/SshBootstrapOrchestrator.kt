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
    val releaseBaseUrl: String = "https://github.com/kira-bots/kirabot/releases/latest/download",
    val port: Int = 8443,
    val label: String? = null,
    val dataDir: String? = null,
    val publicHost: String? = null,
)

@Serializable
data class SshBootstrapBundle(
    val nodeId: String,
    val label: String,
    val version: String,
    val osArch: String,
    val endpointUrl: String,
    val tailscaleUrl: String? = null,
    val spkiSha256: String,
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
        val pairingUri = bundle.toPairingUri(preferTailscale = preferTailscale)
        val paired = when (val claimed = daemonClient.claimPairing(pairingUri, deviceLabel)) {
            is Outcome.Failure -> return claimed
            is Outcome.Success -> claimed.value
        }

        onStage(SshBootstrapStage.COMPLETED)
        return Outcome.Success(SshBootstrapResult(daemon = paired, bundle = bundle))
    }
}
