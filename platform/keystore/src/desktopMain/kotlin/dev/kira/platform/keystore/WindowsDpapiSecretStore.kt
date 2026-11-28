package dev.kira.platform.keystore

import com.sun.jna.platform.win32.Crypt32Util
import com.sun.jna.platform.win32.Win32Exception
import dev.kira.core.secrets.SecretRef
import dev.kira.core.secrets.SecretStore
import dev.kira.core.secrets.SecretStoreException
import dev.kira.core.secrets.SecretStoreException.Kind
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.file.Path

/**
 * Secrets sealed with Windows DPAPI for the current user, one file per secret in [dir]. The reference is the
 * DPAPI entropy, so a file copied to another name does not decrypt. Windows is a Tier B platform: this
 * implementation backs CI-only builds in R1 (architecture §5.2).
 */
class WindowsDpapiSecretStore(
    dir: Path,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : SecretStore {
    private val files = FileSecretDirectory(dir)
    private val mutex = Mutex()

    override suspend fun put(ref: SecretRef, value: ByteArray) = locked {
        val sealed = try {
            Crypt32Util.cryptProtectData(value, entropy(ref), UI_FORBIDDEN, "Kira secret", null)
        } catch (e: Win32Exception) {
            throw SecretStoreException(Kind.PLATFORM, "DPAPI protect failed (${e.errorCode})", e)
        }
        files.write(ref.value, sealed)
    }

    override suspend fun get(ref: SecretRef): ByteArray? = locked {
        val sealed = files.read(ref.value) ?: return@locked null
        try {
            Crypt32Util.cryptUnprotectData(sealed, entropy(ref), UI_FORBIDDEN, null)
        } catch (e: Win32Exception) {
            throw SecretStoreException(Kind.CORRUPTED, "DPAPI unprotect failed (${e.errorCode})", e)
        }
    }

    override suspend fun delete(ref: SecretRef) = locked { files.delete(ref.value) }

    override suspend fun list(prefix: String): List<SecretRef> = locked {
        files.refs().filter { it.startsWith(prefix) }.sorted().map(::SecretRef)
    }

    private fun entropy(ref: SecretRef) = "dev.kira.secrets:${ref.value}".encodeToByteArray()

    private suspend fun <T> locked(block: () -> T): T = withContext(io) { mutex.withLock { block() } }

    private companion object {
        const val UI_FORBIDDEN = 0x1 // CRYPTPROTECT_UI_FORBIDDEN
    }
}
