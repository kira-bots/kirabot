package dev.kira.integrations.daemon

import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.integrations.daemon.sshnative.kira_ssh_bootstrap_daemon
import dev.kira.integrations.daemon.sshnative.kira_ssh_exec
import dev.kira.integrations.daemon.sshnative.kira_ssh_free_string
import dev.kira.integrations.daemon.sshnative.kira_ssh_generate_ed25519_keypair
import dev.kira.integrations.daemon.sshnative.kira_ssh_probe_hostkey
import dev.kira.integrations.daemon.sshnative.kira_ssh_tunnel_start
import dev.kira.integrations.daemon.sshnative.kira_ssh_tunnel_status
import dev.kira.integrations.daemon.sshnative.kira_ssh_tunnel_stop
import dev.kira.integrations.daemon.sshnative.kira_ssh_upload
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Optional override hook for tests or custom iOS SSH transport injection.
 * By default, [PlatformSshTransport.defaultTransport] returns the statically linked [CinteropSshTransport].
 */
object IosSshBridgeHook {
    @kotlin.concurrent.Volatile
    var nativeBridge: SshTransportPort? = null
}

/**
 * iOS `cinterop` binding to the statically linked Rust `libkira_ssh_bridge.a` (`kira_ssh.h`).
 */
@OptIn(ExperimentalForeignApi::class)
class CinteropSshTransport : SshTransportPort {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    override val supported: Boolean = true

    override suspend fun probeHostKey(host: String, port: Int): Outcome<SshHostKeyInfo> =
        withContext(Dispatchers.IO) {
            try {
                memScoped {
                    val outJson = alloc<CPointerVar<ByteVar>>()
                    val outErr = alloc<CPointerVar<ByteVar>>()
                    val rc = kira_ssh_probe_hostkey(host, port.toUShort(), outJson.ptr, outErr.ptr)
                    val (errText, okText) = takeStrings(outErr, outJson)
                    if (rc != 0) {
                        return@withContext Outcome.Failure(KiraError.Network(errText ?: "SSH probe failed ($rc)"))
                    }
                    val raw = okText
                        ?: return@withContext Outcome.Failure(KiraError.Unknown("empty SSH probe result"))
                    Outcome.Success(json.decodeFromString<SshHostKeyInfo>(raw))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Outcome.Failure(KiraError.Network(t.message ?: "SSH probe exception"))
            }
        }

    override suspend fun exec(spec: SshConnectionSpec, command: String): Outcome<SshExecOutput> =
        withContext(Dispatchers.IO) {
            try {
                memScoped {
                    val outJson = alloc<CPointerVar<ByteVar>>()
                    val outErr = alloc<CPointerVar<ByteVar>>()
                    val cfg = json.encodeToString(spec)
                    val rc = kira_ssh_exec(cfg, command, outJson.ptr, outErr.ptr)
                    val (errText, okText) = takeStrings(outErr, outJson)
                    if (rc != 0) {
                        return@withContext Outcome.Failure(mapSshError(errText ?: "SSH exec failed ($rc)"))
                    }
                    val raw = okText
                        ?: return@withContext Outcome.Failure(KiraError.Unknown("empty SSH exec output"))
                    Outcome.Success(json.decodeFromString<SshExecOutput>(raw))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Outcome.Failure(KiraError.Network(t.message ?: "SSH exec exception"))
            }
        }

    override suspend fun upload(
        spec: SshConnectionSpec,
        data: ByteArray,
        remotePath: String,
        mode: Int,
    ): Outcome<Unit> = withContext(Dispatchers.IO) {
        try {
            memScoped {
                val outErr = alloc<CPointerVar<ByteVar>>()
                val cfg = json.encodeToString(spec)
                val rc = if (data.isEmpty()) {
                    kira_ssh_upload(cfg, null, 0.convert(), remotePath, mode.toUInt(), outErr.ptr)
                } else {
                    data.usePinned { pinned ->
                        kira_ssh_upload(
                            cfg,
                            pinned.addressOf(0).reinterpret<UByteVar>(),
                            data.size.convert(),
                            remotePath,
                            mode.toUInt(),
                            outErr.ptr,
                        )
                    }
                }
                val errText = takeString(outErr)
                if (rc != 0) {
                    return@withContext Outcome.Failure(mapSshError(errText ?: "SSH upload failed ($rc)"))
                }
                Outcome.Success(Unit)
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
    ): Outcome<SshBootstrapBundle> = withContext(Dispatchers.IO) {
        try {
            memScoped {
                val outBundle = alloc<CPointerVar<ByteVar>>()
                val outErr = alloc<CPointerVar<ByteVar>>()
                val cfg = json.encodeToString(spec)
                val opts = json.encodeToString(options)
                val rc = kira_ssh_bootstrap_daemon(cfg, opts, outBundle.ptr, outErr.ptr)
                val (errText, okText) = takeStrings(outErr, outBundle)
                if (rc != 0) {
                    return@withContext Outcome.Failure(mapSshError(errText ?: "SSH bootstrap failed ($rc)"))
                }
                val raw = okText
                    ?: return@withContext Outcome.Failure(KiraError.Unknown("empty bootstrap bundle"))
                Outcome.Success(json.decodeFromString<SshBootstrapBundle>(raw))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Outcome.Failure(KiraError.Network(t.message ?: "SSH bootstrap exception"))
        }
    }

    override suspend fun generateEd25519Keypair(comment: String): Outcome<SshEd25519Keypair> =
        withContext(Dispatchers.IO) {
            try {
                memScoped {
                    val outJson = alloc<CPointerVar<ByteVar>>()
                    val outErr = alloc<CPointerVar<ByteVar>>()
                    val rc = kira_ssh_generate_ed25519_keypair(comment, outJson.ptr, outErr.ptr)
                    val (errText, okText) = takeStrings(outErr, outJson)
                    if (rc != 0) {
                        return@withContext Outcome.Failure(KiraError.Unknown(errText ?: "SSH keygen failed ($rc)"))
                    }
                    val raw = okText ?: return@withContext Outcome.Failure(KiraError.Unknown("empty keygen output"))
                    Outcome.Success(json.decodeFromString<SshEd25519Keypair>(raw))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Outcome.Failure(KiraError.Unknown(t.message ?: "SSH keygen exception"))
            }
        }

    override suspend fun startTunnel(
        spec: SshConnectionSpec,
        remoteHost: String,
        remotePort: Int,
    ): Outcome<SshTunnelInfo> = withContext(Dispatchers.IO) {
        try {
            memScoped {
                val outJson = alloc<CPointerVar<ByteVar>>()
                val outErr = alloc<CPointerVar<ByteVar>>()
                val cfg = json.encodeToString(spec)
                val rc = kira_ssh_tunnel_start(cfg, remoteHost, remotePort.toUShort(), outJson.ptr, outErr.ptr)
                val (errText, okText) = takeStrings(outErr, outJson)
                if (rc != 0) {
                    return@withContext Outcome.Failure(mapSshError(errText ?: "SSH tunnel failed ($rc)"))
                }
                val raw = okText ?: return@withContext Outcome.Failure(KiraError.Unknown("empty tunnel info"))
                Outcome.Success(json.decodeFromString<SshTunnelInfo>(raw))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Outcome.Failure(KiraError.Network(t.message ?: "SSH tunnel exception"))
        }
    }

    override fun isTunnelAlive(tunnelId: String): Boolean = kira_ssh_tunnel_status(tunnelId) == 1

    override fun stopTunnel(tunnelId: String): Boolean = kira_ssh_tunnel_stop(tunnelId) == 0

    private fun takeString(slot: CPointerVar<ByteVar>): String? {
        val ptr = slot.value ?: return null
        slot.value = null
        return try {
            ptr.toKString()
        } finally {
            kira_ssh_free_string(ptr)
        }
    }

    private fun takeStrings(
        first: CPointerVar<ByteVar>,
        second: CPointerVar<ByteVar>,
    ): Pair<String?, String?> {
        val p1 = first.value
        first.value = null
        val p2 = second.value
        second.value = null
        return try {
            val s1 = p1?.toKString()
            val s2 = p2?.toKString()
            s1 to s2
        } finally {
            if (p1 != null) kira_ssh_free_string(p1)
            if (p2 != null) kira_ssh_free_string(p2)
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
    private val defaultCinterop by lazy { CinteropSshTransport() }

    actual fun defaultTransport(): SshTransportPort =
        IosSshBridgeHook.nativeBridge ?: defaultCinterop
}
