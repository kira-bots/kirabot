package dev.kira.integrations.daemon

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal interface KiraSshNativeLib : Library {
    fun kira_ssh_probe_hostkey(
        host: String,
        port: Short,
        outJson: PointerByReference,
        outErr: PointerByReference,
    ): Int

    fun kira_ssh_exec(
        configJson: String,
        command: String,
        outJson: PointerByReference,
        outErr: PointerByReference,
    ): Int

    fun kira_ssh_upload(
        configJson: String,
        data: ByteArray,
        dataLen: Long,
        remotePath: String,
        mode: Int,
        outErr: PointerByReference,
    ): Int

    fun kira_ssh_bootstrap_daemon(
        configJson: String,
        optionsJson: String,
        outBundleJson: PointerByReference,
        outErr: PointerByReference,
    ): Int

    fun kira_ssh_free_string(ptr: Pointer?)
}

/**
 * JVM/Desktop JNA binding to the Rust `kira-ssh-bridge` (`kira_ssh.h`) shared library.
 */
class JnaSshTransport internal constructor(
    private val lib: KiraSshNativeLib,
) : SshTransportPort {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    override val supported: Boolean = true

    override suspend fun probeHostKey(host: String, port: Int): Outcome<SshHostKeyInfo> =
        withContext(Dispatchers.IO) {
            val outJson = PointerByReference()
            val outErr = PointerByReference()
            try {
                val rc = lib.kira_ssh_probe_hostkey(host, port.toShort(), outJson, outErr)
                if (rc != 0) {
                    return@withContext Outcome.Failure(KiraError.Network(takeString(outErr) ?: "SSH probe failed ($rc)"))
                }
                val raw = takeString(outJson)
                    ?: return@withContext Outcome.Failure(KiraError.Unknown("empty SSH probe result"))
                Outcome.Success(json.decodeFromString<SshHostKeyInfo>(raw))
            } catch (t: Throwable) {
                Outcome.Failure(KiraError.Network(t.message ?: "SSH probe exception"))
            }
        }

    override suspend fun exec(spec: SshConnectionSpec, command: String): Outcome<SshExecOutput> =
        withContext(Dispatchers.IO) {
            val outJson = PointerByReference()
            val outErr = PointerByReference()
            try {
                val cfg = json.encodeToString(spec)
                val rc = lib.kira_ssh_exec(cfg, command, outJson, outErr)
                if (rc != 0) {
                    return@withContext Outcome.Failure(mapSshError(takeString(outErr) ?: "SSH exec failed ($rc)"))
                }
                val raw = takeString(outJson)
                    ?: return@withContext Outcome.Failure(KiraError.Unknown("empty SSH exec output"))
                Outcome.Success(json.decodeFromString<SshExecOutput>(raw))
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
        val outErr = PointerByReference()
        try {
            val cfg = json.encodeToString(spec)
            val rc = lib.kira_ssh_upload(cfg, data, data.size.toLong(), remotePath, mode, outErr)
            if (rc != 0) {
                return@withContext Outcome.Failure(mapSshError(takeString(outErr) ?: "SSH upload failed ($rc)"))
            }
            Outcome.Success(Unit)
        } catch (t: Throwable) {
            Outcome.Failure(KiraError.Network(t.message ?: "SSH upload exception"))
        }
    }

    override suspend fun bootstrapDaemon(
        spec: SshConnectionSpec,
        options: SshBootstrapOptions,
    ): Outcome<SshBootstrapBundle> = withContext(Dispatchers.IO) {
        val outBundle = PointerByReference()
        val outErr = PointerByReference()
        try {
            val cfg = json.encodeToString(spec)
            val opts = json.encodeToString(options)
            val rc = lib.kira_ssh_bootstrap_daemon(cfg, opts, outBundle, outErr)
            if (rc != 0) {
                return@withContext Outcome.Failure(mapSshError(takeString(outErr) ?: "SSH bootstrap failed ($rc)"))
            }
            val raw = takeString(outBundle)
                ?: return@withContext Outcome.Failure(KiraError.Unknown("empty bootstrap bundle"))
            Outcome.Success(json.decodeFromString<SshBootstrapBundle>(raw))
        } catch (t: Throwable) {
            Outcome.Failure(KiraError.Network(t.message ?: "SSH bootstrap exception"))
        }
    }

    private fun takeString(ref: PointerByReference): String? {
        val ptr = ref.value ?: return null
        return try {
            ptr.getString(0, "UTF-8")
        } finally {
            lib.kira_ssh_free_string(ptr)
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
    actual fun defaultTransport(): SshTransportPort {
        val explicitPath = System.getProperty("kira.ssh.bridge.path")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        val libName = explicitPath ?: "kira_ssh_bridge"
        val loaded = runCatching { Native.load(libName, KiraSshNativeLib::class.java) }.getOrNull()
        return if (loaded != null) JnaSshTransport(loaded) else SshTransportPort.Unsupported
    }
}
