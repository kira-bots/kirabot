package dev.kira.core.crypto

import dev.kira.core.crypto.Sha256.toHex
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Ed25519 through libsodium on every target (T-R1-PROV-01). Vectors are RFC 8032 §7.1 tests 1 and 2. */
class Ed25519Test {
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private val vectors = listOf(
        Triple(
            "9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60",
            "" to "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a",
            "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b",
        ),
        Triple(
            "4ccd089b28ff96da9db6c346ec114e0f5b8a319f35aba624da8cf6ed4fb8a6fb",
            "72" to "3d4017c3e843895a92b70aa74d1b7ebc9c982ccf2ec4968cc0cd55f12af4660c",
            "92a009a9f0d4cab8720e820b5f642540a2b27b5416503f8fb3762223ebdb69da085ac1e43e15996e458f3613d0f11d8c387b2eaeb4302aeeb00d291612bb0c00",
        ),
    )

    @Test fun rfc8032Vectors() = runTest {
        vectors.forEach { (seed, messageAndKey, signature) ->
            val (message, publicKey) = messageAndKey
            val pair = Ed25519.keyPairFromSeed(hex(seed))
            assertEquals(publicKey, pair.publicKey.toHex())
            assertEquals(signature, Ed25519.sign(hex(message), pair.secretKey).toHex())
            assertTrue(Ed25519.verify(hex(signature), hex(message), hex(publicKey)))
        }
    }

    @Test fun tamperedMessageSignatureOrKeyIsRejected() = runTest {
        val pair = Ed25519.generateKeyPair()
        val message = "{\"schema_version\":1}".encodeToByteArray()
        val signature = Ed25519.sign(message, pair.secretKey)
        assertTrue(Ed25519.verify(signature, message, pair.publicKey))

        val flippedMessage = message.copyOf().also { it[3] = (it[3].toInt() xor 1).toByte() }
        assertFalse(Ed25519.verify(signature, flippedMessage, pair.publicKey))
        val flippedSignature = signature.copyOf().also { it[10] = (it[10].toInt() xor 0x40).toByte() }
        assertFalse(Ed25519.verify(flippedSignature, message, pair.publicKey))
        assertFalse(Ed25519.verify(signature, message, Ed25519.generateKeyPair().publicKey))
        assertFalse(Ed25519.verify(signature.copyOf(63), message, pair.publicKey), "short signature")
        assertFalse(Ed25519.verify(signature, message, pair.publicKey.copyOf(31)), "short key")
        assertFalse(Ed25519.verify(signature, message + 0, pair.publicKey), "appended byte")
    }

    @Test fun signingIsDeterministic() = runTest {
        val pair = Ed25519.keyPairFromSeed(ByteArray(32) { it.toByte() })
        val message = ByteArray(1_000) { (it * 7).toByte() }
        assertContentEquals(Ed25519.sign(message, pair.secretKey), Ed25519.sign(message, pair.secretKey))
    }
}
