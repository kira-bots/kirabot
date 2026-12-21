@file:OptIn(ExperimentalUnsignedTypes::class, kotlin.io.encoding.ExperimentalEncodingApi::class)

package dev.kira.core.crypto

import com.ionspin.kotlin.crypto.scalarmult.ScalarMultiplication
import com.ionspin.kotlin.crypto.signature.Signature
import dev.kira.core.common.SecureRandomSource
import dev.kira.core.crypto.Sha256.toHex
import kotlin.io.encoding.Base64

/**
 * Zero-knowledge E2EE wire crypto for `kira-link-v1` (matches Rust `daemon/kira-daemon/src/relay.rs`
 * and Cloudflare Worker `relay/daemon-relay/src/index.ts` byte-for-byte).
 *
 * - Client generates an ephemeral X25519 keypair per request.
 * - Converts the pinned daemon Ed25519 public key to Curve25519 (`crypto_sign_ed25519_pk_to_curve25519`).
 * - Computes X25519 ECDH shared secret and derives separate directional XChaCha20-Poly1305 keys:
 *   - `reqKey  = SHA-256("kira-link-v1-c2d" || shared || ephPub || hostEd25519Pub)`
 *   - `respKey = SHA-256("kira-link-v1-d2c" || shared || ephPub || hostEd25519Pub)`
 * - Signs the opaque ciphertext envelope with the device's Ed25519 key; verifies the daemon's
 *   Ed25519 response signature with the pinned host public key before decryption.
 */
object KiraLinkCrypto {

    data class SealedClientRequest(
        val reqId: String,
        val nodeId: String,
        val deviceId: String,
        val devicePubkeyHex: String,
        val timestampSecs: Long,
        val ephPubHex: String,
        val sealedB64: String,
        val signatureHex: String,
        val respKey: ByteArray,
    ) {
        fun zeroize() {
            respKey.fill(0)
        }
    }

    /** Seals [plaintext] for [nodeId] / [hostEd25519PubkeyHex] and returns the relay envelope + response key. */
    suspend fun sealRequest(
        nodeId: String,
        hostEd25519PubkeyHex: String,
        deviceId: String,
        devicePubkeyHex: String,
        deviceSecretKey: ByteArray,
        plaintext: ByteArray,
        timestampSecs: Long,
        reqId: String = "req_${SecureRandomSource.random.nextBytes(12).toHex()}",
        ephemeralSecretKey: ByteArray = SecureRandomSource.random.nextBytes(32),
    ): SealedClientRequest {
        require(ephemeralSecretKey.size == 32) { "ephemeral secret key must be 32 bytes" }
        val hostEdPub = decodeHex(hostEd25519PubkeyHex)
        require(hostEdPub.size == 32) { "host Ed25519 public key must be 32 bytes" }

        Ed25519.ready()
        val hostX25519Pub = Signature.ed25519PkToCurve25519(hostEdPub.toUByteArray()).toByteArray()
        val ephPub = ScalarMultiplication.scalarMultiplicationBase(ephemeralSecretKey.toUByteArray()).toByteArray()
        val shared = ScalarMultiplication.scalarMultiplication(
            ephemeralSecretKey.toUByteArray(),
            hostX25519Pub.toUByteArray(),
        ).toByteArray()

        val reqKey = deriveKey("kira-link-v1-c2d", shared, ephPub, hostEdPub)
        val respKey = deriveKey("kira-link-v1-d2c", shared, ephPub, hostEdPub)
        shared.fill(0)

        return try {
            val aad = "kira-link-v1:$nodeId:$reqId".encodeToByteArray()
            val sealedBytes = SymmetricCrypto.encrypt(plaintext = plaintext, key = reqKey, associatedData = aad)
            val ephPubHex = ephPub.toHex()
            val sigInput = clientSignatureInput(nodeId, reqId, timestampSecs, ephPubHex, sealedBytes)
            val signatureHex = Ed25519.sign(sigInput, deviceSecretKey).toHex()
            SealedClientRequest(
                reqId = reqId,
                nodeId = nodeId,
                deviceId = deviceId,
                devicePubkeyHex = devicePubkeyHex.lowercase(),
                timestampSecs = timestampSecs,
                ephPubHex = ephPubHex,
                sealedB64 = Base64.encode(sealedBytes),
                signatureHex = signatureHex,
                respKey = respKey,
            )
        } finally {
            reqKey.fill(0)
        }
    }

    /** Verifies the daemon's Ed25519 signature over [sealedB64] and decrypts with [respKey]. Returns `null` on tamper. */
    suspend fun openResponse(
        nodeId: String,
        reqId: String,
        hostEd25519PubkeyHex: String,
        respKey: ByteArray,
        sealedB64: String,
        signatureHex: String,
    ): ByteArray? {
        val hostEdPub = runCatching { decodeHex(hostEd25519PubkeyHex) }.getOrNull() ?: return null
        val sigBytes = runCatching { decodeHex(signatureHex) }.getOrNull() ?: return null
        val sealedBytes = runCatching { Base64.decode(sealedB64) }.getOrNull() ?: return null
        if (hostEdPub.size != 32 || sigBytes.size != Ed25519.SIGNATURE_BYTES) return null

        val sigInput = daemonResponseSignatureInput(nodeId, reqId, sealedBytes)
        if (!Ed25519.verify(signature = sigBytes, message = sigInput, publicKey = hostEdPub)) {
            return null
        }
        val aad = "kira-link-v1:$nodeId:$reqId".encodeToByteArray()
        return SymmetricCrypto.decrypt(sealed = sealedBytes, key = respKey, associatedData = aad)
    }

    /**
     * Daemon-side helper (for cross-verification tests): opens a [SealedClientRequest] using the daemon's
     * Ed25519 keypair and seals a response back to the client.
     */
    internal suspend fun daemonOpenAndReply(
        hostEd25519PublicKey: ByteArray,
        hostEd25519SecretKey: ByteArray,
        req: SealedClientRequest,
        replyPlaintext: ByteArray,
    ): Pair<ByteArray, Pair<String, String>>? {
        Ed25519.ready()
        val devPub = decodeHex(req.devicePubkeyHex)
        val sig = decodeHex(req.signatureHex)
        val sealedBytes = Base64.decode(req.sealedB64)
        val sigInput = clientSignatureInput(req.nodeId, req.reqId, req.timestampSecs, req.ephPubHex, sealedBytes)
        if (!Ed25519.verify(sig, sigInput, devPub)) return null

        val hostX25519Sk = Signature.ed25519SkToCurve25519(hostEd25519SecretKey.toUByteArray()).toByteArray()
        val ephPub = decodeHex(req.ephPubHex)
        val shared = ScalarMultiplication.scalarMultiplication(
            hostX25519Sk.toUByteArray(),
            ephPub.toUByteArray(),
        ).toByteArray()
        hostX25519Sk.fill(0)

        val reqKey = deriveKey("kira-link-v1-c2d", shared, ephPub, hostEd25519PublicKey)
        val respKey = deriveKey("kira-link-v1-d2c", shared, ephPub, hostEd25519PublicKey)
        shared.fill(0)

        return try {
            val aad = "kira-link-v1:${req.nodeId}:${req.reqId}".encodeToByteArray()
            val opened = SymmetricCrypto.decrypt(sealedBytes, reqKey, aad) ?: return null
            val respSealed = SymmetricCrypto.encrypt(replyPlaintext, respKey, aad)
            val respSigInput = daemonResponseSignatureInput(req.nodeId, req.reqId, respSealed)
            val respSigHex = Ed25519.sign(respSigInput, hostEd25519SecretKey).toHex()
            opened to (Base64.encode(respSealed) to respSigHex)
        } finally {
            reqKey.fill(0)
            respKey.fill(0)
        }
    }

    private fun deriveKey(
        label: String,
        shared: ByteArray,
        ephPub: ByteArray,
        hostEdPub: ByteArray,
    ): ByteArray {
        val labelBytes = label.encodeToByteArray()
        val buf = ByteArray(labelBytes.size + shared.size + ephPub.size + hostEdPub.size)
        var offset = 0
        labelBytes.copyInto(buf, offset); offset += labelBytes.size
        shared.copyInto(buf, offset); offset += shared.size
        ephPub.copyInto(buf, offset); offset += ephPub.size
        hostEdPub.copyInto(buf, offset)
        return try {
            Sha256.digest(buf)
        } finally {
            buf.fill(0)
        }
    }

    private fun clientSignatureInput(
        nodeId: String,
        reqId: String,
        timestampSecs: Long,
        ephPubHex: String,
        sealedBytes: ByteArray,
    ): ByteArray {
        val sealedSha = Sha256.digest(sealedBytes).toHex()
        return "kira-link-v1\n$nodeId\n$reqId\n$timestampSecs\n$ephPubHex\n$sealedSha".encodeToByteArray()
    }

    private fun daemonResponseSignatureInput(
        nodeId: String,
        reqId: String,
        sealedBytes: ByteArray,
    ): ByteArray {
        val sealedSha = Sha256.digest(sealedBytes).toHex()
        return "kira-link-v1-resp\n$nodeId\n$reqId\n$sealedSha".encodeToByteArray()
    }

    private fun decodeHex(raw: String): ByteArray {
        val clean = raw.trim()
        require(clean.length % 2 == 0) { "odd hex length" }
        return ByteArray(clean.length / 2) { i ->
            clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }
}
