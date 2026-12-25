package dev.kira.platform.keystore

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import android.util.AtomicFile
import android.util.Base64
import dev.kira.core.secrets.SecretRef
import dev.kira.core.secrets.SecretStore
import dev.kira.core.secrets.SecretStoreException
import dev.kira.core.secrets.SecretStoreException.Kind
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

/**
 * Secrets encrypted with an AES-256-GCM key that lives in the Android Keystore (StrongBox when the device
 * has it, otherwise the TEE). Ciphertexts are files in `noBackupFilesDir`, excluded from Android backups.
 * The secret's reference is bound as GCM associated data, so swapping two files is detected.
 *
 * File format: `[1 byte version=1][1 byte iv length][iv][ciphertext+tag]`.
 * Includes a session-scoped in-memory decrypted cache to avoid per-request StrongBox latency (Issue #31);
 * callers can zero it on app lock via [clearCache].
 */
class AndroidKeystoreSecretStore(
    context: Context,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : SecretStore {
    private class CachedEntry(val ciphertextSha256: ByteArray, val plaintext: ByteArray)

    private val directory = File(context.noBackupFilesDir, "kira-secrets")
    private val mutex = Mutex()
    private val sessionCache = mutableMapOf<SecretRef, CachedEntry>()

    /** True when the wrapping key is StrongBox-backed; populated accurately on generate AND existing-key load. */
    var strongBoxBacked: Boolean = false
        private set

    override suspend fun put(ref: SecretRef, value: ByteArray) = locked {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        initOrThrow { cipher.init(Cipher.ENCRYPT_MODE, wrappingKey()) }
        cipher.updateAAD(ref.value.encodeToByteArray())
        val sealed = cipher.doFinal(value)
        val iv = cipher.iv
        val payload = ByteArray(2 + iv.size + sealed.size).apply {
            this[0] = FORMAT_VERSION
            this[1] = iv.size.toByte()
            iv.copyInto(this, destinationOffset = 2)
            sealed.copyInto(this, destinationOffset = 2 + iv.size)
        }
        val file = AtomicFile(fileFor(ref))
        val out = file.startWrite()
        try {
            out.write(payload)
            file.finishWrite(out)
        } catch (t: Throwable) {
            file.failWrite(out)
            throw SecretStoreException(Kind.PLATFORM, "could not write secret", t)
        }
        sessionCache.put(ref, CachedEntry(sha256(payload), value.copyOf()))?.plaintext?.fill(0)
        Unit
    }

    override suspend fun get(ref: SecretRef): ByteArray? = locked {
        val file = fileFor(ref)
        if (!file.exists()) {
            sessionCache.remove(ref)?.plaintext?.fill(0)
            return@locked null
        }
        val bytes = AtomicFile(file).readFully()
        val digest = sha256(bytes)
        sessionCache[ref]?.let { cached ->
            if (cached.ciphertextSha256.contentEquals(digest)) {
                return@locked cached.plaintext.copyOf()
            }
            cached.plaintext.fill(0)
            sessionCache.remove(ref)
        }
        if (bytes.size < 2 || bytes[0] != FORMAT_VERSION) throw SecretStoreException(Kind.CORRUPTED, "unknown secret format")
        val ivLength = bytes[1].toInt() and 0xFF
        if (ivLength <= 0 || bytes.size < 2 + ivLength + TAG_BYTES) throw SecretStoreException(Kind.CORRUPTED, "truncated secret")
        val iv = bytes.copyOfRange(2, 2 + ivLength)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        initOrThrow { cipher.init(Cipher.DECRYPT_MODE, wrappingKey(), GCMParameterSpec(TAG_BYTES * 8, iv)) }
        cipher.updateAAD(ref.value.encodeToByteArray())
        val plain = try {
            cipher.doFinal(bytes, 2 + ivLength, bytes.size - 2 - ivLength)
        } catch (e: AEADBadTagException) {
            throw SecretStoreException(Kind.CORRUPTED, "secret failed authentication", e)
        }
        sessionCache[ref] = CachedEntry(digest, plain.copyOf())
        plain
    }

    override suspend fun delete(ref: SecretRef) = locked {
        sessionCache.remove(ref)?.plaintext?.fill(0)
        AtomicFile(fileFor(ref)).delete()
    }

    /** Zeroes and clears all session-cached decrypted secrets (e.g. when app lock engages). */
    suspend fun clearCache() = locked {
        sessionCache.values.forEach { it.plaintext.fill(0) }
        sessionCache.clear()
    }

    private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    override suspend fun list(prefix: String): List<SecretRef> = locked {
        directory.listFiles().orEmpty()
            .mapNotNull { f -> runCatching { decodeName(f.name) }.getOrNull() }
            .filter { it.startsWith(prefix) }
            .sorted()
            .map(::SecretRef)
    }

    private suspend fun <T> locked(block: () -> T): T = withContext(io) { mutex.withLock { block() } }

    private fun fileFor(ref: SecretRef): File {
        directory.mkdirs()
        return File(directory, encodeName(ref.value))
    }

    private fun encodeName(ref: String) =
        Base64.encodeToString(ref.encodeToByteArray(), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

    private fun decodeName(name: String) =
        Base64.decode(name, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING).decodeToString()

    private inline fun initOrThrow(init: () -> Unit) {
        try {
            init()
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw SecretStoreException(Kind.INVALIDATED, "the keystore key was invalidated; secrets need re-entry", e)
        } catch (e: GeneralSecurityException) {
            throw SecretStoreException(Kind.PLATFORM, "keystore error: ${e::class.simpleName}", e)
        }
    }

    private fun wrappingKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { existing ->
            strongBoxBacked = inspectStrongBox(existing)
            return existing
        }
        return try {
            generate(strongBox = true).also { strongBoxBacked = true }
        } catch (_: StrongBoxUnavailableException) {
            generate(strongBox = false).also { strongBoxBacked = false }
        }
    }

    private fun inspectStrongBox(key: SecretKey): Boolean = runCatching {
        val factory = SecretKeyFactory.getInstance(key.algorithm, ANDROID_KEYSTORE)
        val info = factory.getKeySpec(key, KeyInfo::class.java) as KeyInfo
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            info.securityLevel == KeyProperties.SECURITY_LEVEL_STRONGBOX
        } else {
            @Suppress("DEPRECATION")
            info.isInsideSecureHardware
        }
    }.getOrDefault(false)

    private fun generate(strongBox: Boolean): SecretKey {
        val spec = KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .setIsStrongBoxBacked(strongBox)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
            init(spec)
            generateKey()
        }
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "dev.kira.secrets.wrap.v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val FORMAT_VERSION: Byte = 1
        const val TAG_BYTES = 16
    }
}
