package dev.kira.core.crypto

import dev.kira.core.crypto.Sha256.toHex
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class KiraLinkCryptoTest {
    @Test fun e2eeRoundTripAndTamperRejection() = runTest {
        val hostPair = Ed25519.keyPairFromSeed(ByteArray(32) { 0x42 })
        val devicePair = Ed25519.keyPairFromSeed(ByteArray(32) { 0x19 })
        val hostPubHex = hostPair.publicKey.toHex()
        val devPubHex = devicePair.publicKey.toHex()

        val requestPlain = """{"method":"POST","path":"/v1/rpc","body":"{\"method\":\"host.info\"}"}""".encodeToByteArray()
        val replyPlain = """{"status":200,"body":"{\"result\":{\"status\":\"online\"}}"}""".encodeToByteArray()

        val sealed = KiraLinkCrypto.sealRequest(
            nodeId = "node_abc1234567890def",
            hostEd25519PubkeyHex = hostPubHex,
            deviceId = "dev_iphone",
            devicePubkeyHex = devPubHex,
            deviceSecretKey = devicePair.secretKey,
            plaintext = requestPlain,
            timestampSecs = 1_797_850_000L,
            reqId = "req_test_001",
        )
        assertFalse(sealed.sealedB64.contains("host.info"))

        val daemonResult = KiraLinkCrypto.daemonOpenAndReply(
            hostEd25519PublicKey = hostPair.publicKey,
            hostEd25519SecretKey = hostPair.secretKey,
            req = sealed,
            replyPlaintext = replyPlain,
        )
        assertNotNull(daemonResult)
        val (openedReq, respPair) = daemonResult
        assertContentEquals(requestPlain, openedReq)

        val (respSealedB64, respSigHex) = respPair
        assertFalse(respSealedB64.contains("online"))

        val openedResp = KiraLinkCrypto.openResponse(
            nodeId = sealed.nodeId,
            reqId = sealed.reqId,
            hostEd25519PubkeyHex = hostPubHex,
            respKey = sealed.respKey,
            sealedB64 = respSealedB64,
            signatureHex = respSigHex,
        )
        assertNotNull(openedResp)
        assertContentEquals(replyPlain, openedResp)

        // Wrong host key or tampered signature MUST fail
        assertNull(
            KiraLinkCrypto.openResponse(
                nodeId = sealed.nodeId,
                reqId = sealed.reqId,
                hostEd25519PubkeyHex = devPubHex,
                respKey = sealed.respKey,
                sealedB64 = respSealedB64,
                signatureHex = respSigHex,
            ),
        )
        assertNull(
            KiraLinkCrypto.openResponse(
                nodeId = sealed.nodeId,
                reqId = "req_wrong_id",
                hostEd25519PubkeyHex = hostPubHex,
                respKey = sealed.respKey,
                sealedB64 = respSealedB64,
                signatureHex = respSigHex,
            ),
        )
        sealed.zeroize()
    }
}
