package dev.kira.core.crypto

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class SymmetricCryptoTest {
    @Test fun xchacha20Poly1305RoundTripAndTamperDetection() = runTest {
        val master = ByteArray(32) { (it + 1).toByte() }
        val keyA = SymmetricCrypto.deriveSubkey(master, "blob:aaa".encodeToByteArray())
        val keyB = SymmetricCrypto.deriveSubkey(master, "blob:bbb".encodeToByteArray())
        assertFalse(keyA.contentEquals(keyB))

        val plain = "Hello Kira — مرحبا كيرا".encodeToByteArray()
        val aad = "sha256:aaa".encodeToByteArray()
        val sealed = SymmetricCrypto.encrypt(plain, keyA, aad)
        val opened = SymmetricCrypto.decrypt(sealed, keyA, aad)
        assertNotNull(opened)
        assertContentEquals(plain, opened)

        // Wrong key or wrong AAD or flipped bit must fail authentication
        assertNull(SymmetricCrypto.decrypt(sealed, keyB, aad))
        assertNull(SymmetricCrypto.decrypt(sealed, keyA, "sha256:other".encodeToByteArray()))
        val tampered = sealed.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0x01).toByte() }
        assertNull(SymmetricCrypto.decrypt(tampered, keyA, aad))
    }

    @Test fun argon2idDerivesDeterministicKey() = runTest {
        val salt = ByteArray(SymmetricCrypto.SALT_BYTES) { (it * 7).toByte() }
        val k1 = SymmetricCrypto.derivePasswordKey("correct horse battery staple", salt, SymmetricCrypto.Argon2Profile.INTERACTIVE)
        val k2 = SymmetricCrypto.derivePasswordKey("correct horse battery staple", salt, SymmetricCrypto.Argon2Profile.INTERACTIVE)
        val k3 = SymmetricCrypto.derivePasswordKey("wrong passphrase", salt, SymmetricCrypto.Argon2Profile.INTERACTIVE)
        assertContentEquals(k1, k2)
        assertFalse(k1.contentEquals(k3))
    }

    @Test fun ietfChaCha20Poly1305RoundTripAndTamperDetection() = runTest {
        val key = ByteArray(32) { (it * 3 + 5).toByte() }
        val nonce = ByteArray(SymmetricCrypto.IETF_NONCE_BYTES) { it.toByte() }
        val plain = "Push payload — إشعار مشفر".encodeToByteArray()
        val aad = "kira-push-v1:k1:abc".encodeToByteArray()
        val sealed = SymmetricCrypto.encryptIetf(plain, key, aad, nonce)
        assertContentEquals(nonce, sealed.copyOfRange(0, SymmetricCrypto.IETF_NONCE_BYTES))
        val opened = SymmetricCrypto.decryptIetf(sealed, key, aad)
        assertNotNull(opened)
        assertContentEquals(plain, opened)
        assertNull(SymmetricCrypto.decryptIetf(sealed, key, "wrong-aad".encodeToByteArray()))
        val flipped = sealed.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0x80).toByte() }
        assertNull(SymmetricCrypto.decryptIetf(flipped, key, aad))
    }
}
