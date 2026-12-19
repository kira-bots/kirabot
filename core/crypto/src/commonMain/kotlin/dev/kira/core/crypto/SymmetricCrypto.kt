@file:OptIn(ExperimentalUnsignedTypes::class)

package dev.kira.core.crypto

import com.ionspin.kotlin.crypto.aead.AeadCorrupedOrTamperedDataException
import com.ionspin.kotlin.crypto.aead.AuthenticatedEncryptionWithAssociatedData
import com.ionspin.kotlin.crypto.aead.crypto_aead_xchacha20poly1305_ietf_KEYBYTES
import com.ionspin.kotlin.crypto.aead.crypto_aead_xchacha20poly1305_ietf_NPUBBYTES
import com.ionspin.kotlin.crypto.generichash.GenericHash
import com.ionspin.kotlin.crypto.pwhash.PasswordHash
import com.ionspin.kotlin.crypto.pwhash.crypto_pwhash_MEMLIMIT_INTERACTIVE
import com.ionspin.kotlin.crypto.pwhash.crypto_pwhash_MEMLIMIT_MODERATE
import com.ionspin.kotlin.crypto.pwhash.crypto_pwhash_OPSLIMIT_INTERACTIVE
import com.ionspin.kotlin.crypto.pwhash.crypto_pwhash_OPSLIMIT_MODERATE
import com.ionspin.kotlin.crypto.pwhash.crypto_pwhash_SALTBYTES
import com.ionspin.kotlin.crypto.pwhash.crypto_pwhash_argon2id_ALG_ARGON2ID13
import dev.kira.core.common.SecureRandomSource

/**
 * Authenticated symmetric encryption (XChaCha20-Poly1305-IETF), keyed BLAKE2b subkey derivation,
 * and Argon2id password key derivation backed by libsodium (T-R1-CORE-02, T-R1-DATA-04).
 */
object SymmetricCrypto {
    const val KEY_BYTES: Int = 32
    const val NONCE_BYTES: Int = 24
    const val IETF_NONCE_BYTES: Int = 12
    const val SALT_BYTES: Int = crypto_pwhash_SALTBYTES

    /** Derives a 32-byte domain-separated subkey from [masterKey] and [context] using keyed BLAKE2b. */
    suspend fun deriveSubkey(masterKey: ByteArray, context: ByteArray): ByteArray {
        require(masterKey.size == KEY_BYTES) { "masterKey must be $KEY_BYTES bytes" }
        Ed25519.ready()
        return GenericHash.genericHash(
            message = context.toUByteArray(),
            requestedHashLength = KEY_BYTES,
            key = masterKey.toUByteArray(),
        ).toByteArray()
    }

    /** Encrypts [plaintext] with XChaCha20-Poly1305-IETF. Output format: `[24-byte nonce || ciphertext+16-byte tag]`. */
    suspend fun encrypt(
        plaintext: ByteArray,
        key: ByteArray,
        associatedData: ByteArray = ByteArray(0),
        nonce: ByteArray = SecureRandomSource.random.nextBytes(crypto_aead_xchacha20poly1305_ietf_NPUBBYTES),
    ): ByteArray {
        require(key.size == crypto_aead_xchacha20poly1305_ietf_KEYBYTES) { "key must be $KEY_BYTES bytes" }
        require(nonce.size == crypto_aead_xchacha20poly1305_ietf_NPUBBYTES) { "nonce must be $NONCE_BYTES bytes" }
        Ed25519.ready()
        val ct = AuthenticatedEncryptionWithAssociatedData.xChaCha20Poly1305IetfEncrypt(
            message = plaintext.toUByteArray(),
            associatedData = associatedData.toUByteArray(),
            nonce = nonce.toUByteArray(),
            key = key.toUByteArray(),
        ).toByteArray()
        return nonce + ct
    }

    /** Decrypts `[nonce || ciphertext+tag]` produced by [encrypt]. Returns `null` on tamper or wrong key/AAD. */
    suspend fun decrypt(
        sealed: ByteArray,
        key: ByteArray,
        associatedData: ByteArray = ByteArray(0),
    ): ByteArray? {
        require(key.size == crypto_aead_xchacha20poly1305_ietf_KEYBYTES) { "key must be $KEY_BYTES bytes" }
        if (sealed.size < NONCE_BYTES + 16) return null
        Ed25519.ready()
        val nonce = sealed.copyOfRange(0, NONCE_BYTES)
        val ct = sealed.copyOfRange(NONCE_BYTES, sealed.size)
        return try {
            AuthenticatedEncryptionWithAssociatedData.xChaCha20Poly1305IetfDecrypt(
                ciphertextAndTag = ct.toUByteArray(),
                associatedData = associatedData.toUByteArray(),
                nonce = nonce.toUByteArray(),
                key = key.toUByteArray(),
            ).toByteArray()
        } catch (_: AeadCorrupedOrTamperedDataException) {
            null
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Encrypts [plaintext] with RFC 8439 IETF ChaCha20-Poly1305 (12-byte nonce, wire-compatible with
     * Apple `CryptoKit.ChaChaPoly.SealedBox(combined:)`). Output format: `[12-byte nonce || ciphertext+16-byte tag]`.
     */
    suspend fun encryptIetf(
        plaintext: ByteArray,
        key: ByteArray,
        associatedData: ByteArray = ByteArray(0),
        nonce: ByteArray = SecureRandomSource.random.nextBytes(IETF_NONCE_BYTES),
    ): ByteArray {
        require(key.size == KEY_BYTES) { "key must be $KEY_BYTES bytes" }
        require(nonce.size == IETF_NONCE_BYTES) { "nonce must be $IETF_NONCE_BYTES bytes" }
        Ed25519.ready()
        val ct = AuthenticatedEncryptionWithAssociatedData.chaCha20Poly1305IetfEncrypt(
            message = plaintext.toUByteArray(),
            associatedData = associatedData.toUByteArray(),
            nonce = nonce.toUByteArray(),
            key = key.toUByteArray(),
        ).toByteArray()
        return nonce + ct
    }

    /** Decrypts `[12-byte nonce || ciphertext+tag]` produced by [encryptIetf]. Returns `null` on tamper or wrong key/AAD. */
    suspend fun decryptIetf(
        sealed: ByteArray,
        key: ByteArray,
        associatedData: ByteArray = ByteArray(0),
    ): ByteArray? {
        require(key.size == KEY_BYTES) { "key must be $KEY_BYTES bytes" }
        if (sealed.size < IETF_NONCE_BYTES + 16) return null
        Ed25519.ready()
        val nonce = sealed.copyOfRange(0, IETF_NONCE_BYTES)
        val ct = sealed.copyOfRange(IETF_NONCE_BYTES, sealed.size)
        return try {
            AuthenticatedEncryptionWithAssociatedData.chaCha20Poly1305IetfDecrypt(
                ciphertextAndTag = ct.toUByteArray(),
                associatedData = associatedData.toUByteArray(),
                nonce = nonce.toUByteArray(),
                key = key.toUByteArray(),
            ).toByteArray()
        } catch (_: AeadCorrupedOrTamperedDataException) {
            null
        } catch (_: Exception) {
            null
        }
    }

    enum class Argon2Profile(val opsLimit: ULong, val memLimit: Int) {
        INTERACTIVE(crypto_pwhash_OPSLIMIT_INTERACTIVE.toULong(), crypto_pwhash_MEMLIMIT_INTERACTIVE),
        MODERATE(crypto_pwhash_OPSLIMIT_MODERATE, crypto_pwhash_MEMLIMIT_MODERATE),
    }

    /** Derives a 32-byte key from a user passphrase using Argon2id13 (for `kira-backup-v1`). */
    suspend fun derivePasswordKey(
        passphrase: String,
        salt: ByteArray,
        profile: Argon2Profile = Argon2Profile.MODERATE,
    ): ByteArray {
        require(salt.size == SALT_BYTES) { "salt must be $SALT_BYTES bytes" }
        Ed25519.ready()
        return PasswordHash.pwhash(
            outputLength = KEY_BYTES,
            password = passphrase,
            salt = salt.toUByteArray(),
            opsLimit = profile.opsLimit,
            memLimit = profile.memLimit,
            algorithm = crypto_pwhash_argon2id_ALG_ARGON2ID13,
        ).toByteArray()
    }
}
