package dev.kira.core.net

import dev.kira.core.model.KiraError
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class SpkiPinTest {
    @Test
    fun extractsExactSpkiAndSha256FromRealEcdsaP256CertDer() {
        val certDer = TEST_ECDSA_P256_CERT_DER_HEX.hexToBytes()
        val expectedSpki = TEST_ECDSA_P256_SPKI_DER_HEX.hexToBytes()

        val extracted = extractSpkiDer(certDer)
        assertNotNull(extracted)
        assertContentEquals(expectedSpki, extracted)

        val digest = computeCertSpkiSha256Hex(certDer)
        assertEquals(TEST_ECDSA_P256_SPKI_SHA256, digest)
        assertEquals(64, digest?.length)
    }

    @Test
    fun rejectsMalformedAndTruncatedDerInputs() {
        val valid = TEST_ECDSA_P256_CERT_DER_HEX.hexToBytes()
        assertNull(extractSpkiDer(ByteArray(0)))
        assertNull(extractSpkiDer(valid.copyOf(16)))
        assertNull(extractSpkiDer(valid + byteArrayOf(0x00)))
        assertNull(computeCertSpkiSha256Hex(byteArrayOf(0x30, 0x80.toByte(), 0x00, 0x00)))
    }

    @Test
    fun matchesSpkiPinIsCaseInsensitiveAndRejectsMismatches() {
        val pin = TEST_ECDSA_P256_SPKI_SHA256
        assertTrue(matchesSpkiPin(pin, pin.uppercase()))
        assertFalse(matchesSpkiPin(pin, "0" + pin.drop(1)))
        assertFalse(matchesSpkiPin(pin, pin.dropLast(1)))
        assertFalse(matchesSpkiPin("z".repeat(64), "z".repeat(64)))
        assertTrue(isValidSpkiSha256Hex(pin))
        assertFalse(isValidSpkiSha256Hex("not-hex"))
    }

    @Test
    fun mapsTimeoutsTlsAndIoErrorsClearly() {
        val reqTimeout = HttpRequestTimeoutException("https://daemon.example:8443/v1/host", 25_000).toKiraError()
        assertEquals(
            KiraError.Network("Connection timed out — host unreachable or port blocked"),
            reqTimeout,
        )

        val sockTimeout = SocketTimeoutException("read timed out").toKiraError()
        assertEquals(
            KiraError.Network("Connection timed out — host unreachable or port blocked"),
            sockTimeout,
        )

        val connTimeout = ConnectTimeoutException("connect timed out").toKiraError()
        assertEquals(
            KiraError.Network("Connection timed out — host unreachable or port blocked"),
            connTimeout,
        )

        val darwinTimeout = IOException("NSURLErrorDomain error -1001: The request timed out.").toKiraError()
        assertEquals(
            KiraError.Network("Connection timed out — host unreachable or port blocked"),
            darwinTimeout,
        )

        val spkiErr = IOException("SPKI pin mismatch: expected aaaa, got bbbb").toKiraError()
        assertIs<KiraError.Network>(spkiErr)
        assertTrue(spkiErr.detail!!.startsWith("TLS certificate / SPKI pin verification failed:"))

        val darwinTls = IOException("NSURLErrorDomain -1202 untrusted server certificate").toKiraError()
        assertIs<KiraError.Network>(darwinTls)
        assertTrue(darwinTls.detail!!.startsWith("TLS certificate / SPKI pin verification failed:"))

        val ioErr = IOException("Connection refused to 203.0.113.10:8443").toKiraError()
        assertEquals(KiraError.Network("Connection refused to 203.0.113.10:8443"), ioErr)
    }

    @Test
    fun spkiPinnedClientCachesByPurposeOriginPinAndStreaming() = runTest {
        val origin = Origin("https", "daemon.example", 8443)
        val policy = DestinationPolicy(
            listOf(AllowedDestination(origin, setOf(EgressPurpose.DAEMON, EgressPurpose.DEBUG_SINK), label = "Daemon")),
        )
        val broker = EgressBroker(
            policy = policy,
            log = InMemoryEgressLog(),
            engines = EngineFactory { MockEngine { respond("ok", HttpStatusCode.OK) } },
        )
        try {
            val pin = TEST_ECDSA_P256_SPKI_SHA256
            val c1 = broker.spkiPinnedClient(EgressPurpose.DAEMON, origin, pin)
            val c2 = broker.spkiPinnedClient(EgressPurpose.DAEMON, origin, pin.uppercase())
            val cStream = broker.spkiPinnedClient(EgressPurpose.DAEMON, origin, pin, streaming = true)
            val cSink = broker.spkiPinnedClient(EgressPurpose.DEBUG_SINK, origin, pin)
            assertSame(c1, c2)
            assertEquals(3, broker.cachedClientCount())
            assertEquals(HttpStatusCode.OK, c1.get("https://daemon.example:8443/v1/host").status)
            assertEquals(HttpStatusCode.OK, cStream.get("https://daemon.example:8443/v1/events").status)
            assertEquals(HttpStatusCode.OK, cSink.get("https://daemon.example:8443/v1/debug-logs").status)
        } finally {
            broker.close()
        }
    }

    internal companion object {
        const val TEST_ECDSA_P256_CERT_DER_HEX: String =
            "308201cc30820173a0030201020214389282af5e5af38f71a379bf02da7b7c759131fa300a06082a8648ce3d040302" +
                "302e311d301b06035504030c146b6972612d746573742d65636473612d70323536310d300b060355040a0c044b697261" +
                "301e170d3236313232303032353530335a170d3336313231373032353530335a302e311d301b06035504030c146b6972" +
                "612d746573742d65636473612d70323536310d300b060355040a0c044b6972613059301306072a8648ce3d020106082a" +
                "8648ce3d03010703420004da3413bae6eb6d9a50b92156f8f7482239c789fb99110d6aec66507cc11c4843efab0d096b" +
                "8dc594b41e0a40d6261cae8fafc995dc523367ea0ec944b41b579da36f306d301d0603551d0e0416041407c709a10023" +
                "37d084297fdbb2f8a0774278eb14301f0603551d2304183016801407c709a1002337d084297fdbb2f8a0774278eb1430" +
                "0f0603551d130101ff040530030101ff301a0603551d110413301182096c6f63616c686f737487047f000001300a0608" +
                "2a8648ce3d040302034700304402206951eb7a2f0631293bcca7d239605a364be841e25066929b10b765d9bcdd90d102" +
                "20521f3830f4756d1fb0bf426a601b7ddd2a5c5a9ec1da163f45e136d262a78e16"

        const val TEST_ECDSA_P256_SPKI_DER_HEX: String =
            "3059301306072a8648ce3d020106082a8648ce3d03010703420004da3413bae6eb6d9a50b92156f8f7482239c789fb99" +
                "110d6aec66507cc11c4843efab0d096b8dc594b41e0a40d6261cae8fafc995dc523367ea0ec944b41b579d"

        const val TEST_ECDSA_P256_SPKI_SHA256: String =
            "565d860da3c73b6097aa73c997938dc1796e550f415e9a18ec2898c2e6111d1a"

        fun String.hexToBytes(): ByteArray = ByteArray(length / 2) { i ->
            substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }
}
