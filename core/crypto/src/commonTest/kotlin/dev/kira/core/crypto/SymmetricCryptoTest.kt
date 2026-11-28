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
}
