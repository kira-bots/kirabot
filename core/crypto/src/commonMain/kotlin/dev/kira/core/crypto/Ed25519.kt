@file:OptIn(ExperimentalUnsignedTypes::class)

package dev.kira.core.crypto

import com.ionspin.kotlin.crypto.LibsodiumInitializer
import com.ionspin.kotlin.crypto.signature.InvalidSignatureException
import com.ionspin.kotlin.crypto.signature.Signature
import com.ionspin.kotlin.crypto.signature.crypto_sign_BYTES
import com.ionspin.kotlin.crypto.signature.crypto_sign_PUBLICKEYBYTES
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Ed25519 detached signatures through libsodium (T-R1-PROV-01: the signed catalog; T-R1-REL: the release
 * manifest). The app only verifies; signing exists for the authoring tools and tests.
 */
object Ed25519 {
    const val PUBLIC_KEY_BYTES: Int = crypto_sign_PUBLICKEYBYTES
    const val SIGNATURE_BYTES: Int = crypto_sign_BYTES

    private val init = Mutex()

    /** Loads libsodium once. Safe to call from any coroutine. */
    suspend fun ready() {
        if (LibsodiumInitializer.isInitialized()) return
        init.withLock { if (!LibsodiumInitializer.isInitialized()) LibsodiumInitializer.initialize() }
    }

    /** True only when [signature] is a valid Ed25519 signature of [message] under [publicKey]. */
    suspend fun verify(signature: ByteArray, message: ByteArray, publicKey: ByteArray): Boolean {
        if (signature.size != SIGNATURE_BYTES || publicKey.size != PUBLIC_KEY_BYTES) return false
        ready()
        return try {
            Signature.verifyDetached(signature.toUByteArray(), message.toUByteArray(), publicKey.toUByteArray())
            true
        } catch (_: InvalidSignatureException) {
            false
        }
    }

    class KeyPair(val publicKey: ByteArray, val secretKey: ByteArray)

    suspend fun generateKeyPair(): KeyPair {
        ready()
        val pair = Signature.keypair()
        return KeyPair(pair.publicKey.toByteArray(), pair.secretKey.toByteArray())
    }

    /** A deterministic key pair from a 32-byte seed (RFC 8032 test vectors use seeds). */
    suspend fun keyPairFromSeed(seed: ByteArray): KeyPair {
        require(seed.size == 32) { "an Ed25519 seed is 32 bytes" }
        ready()
        val pair = Signature.seedKeypair(seed.toUByteArray())
        return KeyPair(pair.publicKey.toByteArray(), pair.secretKey.toByteArray())
    }

    suspend fun sign(message: ByteArray, secretKey: ByteArray): ByteArray {
        ready()
        return Signature.detached(message.toUByteArray(), secretKey.toUByteArray()).toByteArray()
    }
}
