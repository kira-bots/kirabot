package dev.kira.integrations.daemon

import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Android hook for `libkira_ssh_bridge.so` (built from `daemon/kira-ssh-bridge` via `cargo-ndk`).
 * Automatically binds [AndroidJniSshBridge] when `libkira_ssh_bridge.so` is packaged in `jniLibs/<abi>/`,
 * and falls back gracefully to [SshTransportPort.Unsupported] when running in non-NDK dev builds.
 */
object AndroidSshBridgeHook {
    @Volatile
    var nativeBridge: SshTransportPort? = null
}

internal object AndroidJniSshBridge : SshTransportPort {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    val loaded: Boolean = runCatching {
        System.loadLibrary("kira_ssh_bridge")
        true
    }.getOrDefault(false)

    override val supported: Boolean get() = loaded

    @JvmStatic private external fun nativeProbeHostKey(host: String, port: Int): String
    @JvmStatic private external fun nativeExec(configJson: String, command: String): String
    @JvmStatic private external fun nativeUpload(configJson: String, data: ByteArray, remotePath: String, mode: Int): String
    @JvmStatic private external fun nativeBootstrapDaemon(configJson: String, optionsJson: String): String
    @JvmStatic private external fun nativeGenerateEd25519Keypair(comment: String): String
    @JvmStatic private external fun nativeTunnelStart(configJson: String, remoteHost: String, remotePort: Int): String
    @JvmStatic private external fun nativeTunnelStatus(tunnelId: String): Int
    @JvmStatic private external fun nativeTunnelStop(tunnelId: String): Int

    override suspend fun probeHostKey(host: String, port: Int): Outcome<SshHostKeyInfo> =
        invokeJson { nativeProbeHostKey(host, port) }

    override suspend fun exec(spec: SshConnectionSpec, command: String): Outcome<SshExecOutput> =
        invokeJson { nativeExec(json.encodeToString(spec), command) }

    override suspend fun upload(
        spec: SshConnectionSpec,
        data: ByteArray,
        remotePath: String,
        mode: Int,
    ): Outcome<Unit> = withContext(Dispatchers.IO) {
        try {
            val raw = nativeUpload(json.encodeToString(spec), data, remotePath, mode)
            val obj = json.parseToJsonElement(raw).jsonObject
            if (obj["ok"]?.jsonPrimitive?.booleanOrNull == true) {
                Outcome.Success(Unit)
            } else {
                Outcome.Failure(mapSshError(obj["error"]?.jsonPrimitive?.contentOrNull ?: "SSH upload failed"))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Outcome.Failure(KiraError.Network(t.message ?: "SSH upload exception"))
        }
    }

    override suspend fun bootstrapDaemon(
        spec: SshConnectionSpec,
        options: SshBootstrapOptions,
    ): Outcome<SshBootstrapBundle> =
        invokeJson { nativeBootstrapDaemon(json.encodeToString(spec), json.encodeToString(options)) }

    override suspend fun generateEd25519Keypair(comment: String): Outcome<SshEd25519Keypair> =
        invokeJson { nativeGenerateEd25519Keypair(comment) }

    override suspend fun startTunnel(
        spec: SshConnectionSpec,
        remoteHost: String,
        remotePort: Int,
    ): Outcome<SshTunnelInfo> =
        invokeJson { nativeTunnelStart(json.encodeToString(spec), remoteHost, remotePort) }

    override fun isTunnelAlive(tunnelId: String): Boolean =
        loaded && runCatching { nativeTunnelStatus(tunnelId) == 1 }.getOrDefault(false)

    override fun stopTunnel(tunnelId: String): Boolean =
        loaded && runCatching { nativeTunnelStop(tunnelId) == 0 }.getOrDefault(false)

    private suspend inline fun <reified T> invokeJson(crossinline block: () -> String): Outcome<T> =
        withContext(Dispatchers.IO) {
            try {
                val raw = block()
                val obj = json.parseToJsonElement(raw).jsonObject
                if (obj["ok"]?.jsonPrimitive?.booleanOrNull == true) {
                    val dataEl = obj["data"] ?: return@withContext Outcome.Failure(KiraError.Unknown("empty SSH data"))
                    Outcome.Success(json.decodeFromJsonElement<T>(dataEl))
                } else {
                    Outcome.Failure(mapSshError(obj["error"]?.jsonPrimitive?.contentOrNull ?: "SSH call failed"))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Outcome.Failure(KiraError.Network(t.message ?: "SSH bridge exception"))
            }
        }

    private fun mapSshError(msg: String): KiraError {
        val lower = msg.lowercase()
        return when {
            "host key mismatch" in lower || "authentication failed" in lower -> KiraError.Auth(msg)
            "invalid" in lower -> KiraError.InvalidRequest(msg)
            else -> KiraError.Network(msg)
        }
    }
}

actual object PlatformSshTransport {
    actual fun defaultTransport(): SshTransportPort =
        AndroidSshBridgeHook.nativeBridge
            ?: if (AndroidJniSshBridge.loaded) AndroidJniSshBridge else SshTransportPort.Unsupported
}
