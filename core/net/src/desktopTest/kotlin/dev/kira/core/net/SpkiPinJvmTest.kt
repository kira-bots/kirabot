package dev.kira.core.net

import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import dev.kira.core.model.KiraError
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayInputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class SpkiPinJvmTest {
    @Test
    fun pureKotlinSpkiExtractorMatchesJavaX509PublicKeyEncodedExactly() {
        val certDer = SpkiPinTest.run { SpkiPinTest.TEST_ECDSA_P256_CERT_DER_HEX.hexToBytes() }
        val x509 = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate

        val javaSpki = x509.publicKey.encoded
        val javaSha256 = MessageDigest.getInstance("SHA-256")
            .digest(javaSpki)
            .joinToString("") { "%02x".format(it) }

        val kotlinSpki = extractSpkiDer(certDer)
        assertContentEquals(javaSpki, kotlinSpki)
        assertEquals(javaSha256, computeCertSpkiSha256Hex(certDer))
        assertEquals(SpkiPinTest.TEST_ECDSA_P256_SPKI_SHA256, javaSha256)
    }

    @Test
    fun okHttpSpkiPinnedClientAcceptsMatchingSelfSignedCertAndRejectsWrongPin() = runBlocking {
        val tmpDir = Files.createTempDirectory("kira-spki-tls-test")
        val keystoreFile = tmpDir.resolve("test-daemon.p12").toFile()
        val password = "changeit".toCharArray()
        val keytool = ProcessBuilder(
            "keytool",
            "-genkeypair",
            "-alias", "daemon",
            "-keyalg", "EC",
            "-groupname", "secp256r1",
            "-validity", "365",
            "-storetype", "PKCS12",
            "-keystore", keystoreFile.absolutePath,
            "-storepass", String(password),
            "-keypass", String(password),
            "-dname", "CN=kira-daemon-test, O=Kira",
            "-ext", "SAN=IP:127.0.0.1,DNS:localhost",
        ).redirectErrorStream(true).start()
        val keytoolOut = keytool.inputStream.bufferedReader().readText()
        assertEquals(0, keytool.waitFor(), "keytool failed: $keytoolOut")

        val ks = KeyStore.getInstance("PKCS12").apply {
            keystoreFile.inputStream().use { load(it, password) }
        }
        val cert = ks.getCertificate("daemon") as X509Certificate
        val expectedPin = computeCertSpkiSha256Hex(cert.encoded)!!
        val wrongPin = if (expectedPin.startsWith("0")) "1" + expectedPin.drop(1) else "0" + expectedPin.drop(1)

        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(ks, password)
        }
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(kmf.keyManagers, null, null)
        }

        val server = HttpsServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.httpsConfigurator = HttpsConfigurator(sslContext)
        server.createContext("/v1/host") { exchange ->
            val body = """{"status":"online"}""".toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        val port = server.address.port
        val origin = Origin("https", "127.0.0.1", port)
        val policy = DestinationPolicy(
            listOf(AllowedDestination(origin, setOf(EgressPurpose.DAEMON), label = "Local Test Daemon")),
        )
        val broker = EgressBroker(policy, InMemoryEgressLog())
        try {
            // Matching SPKI pin accepts the self-signed certificate.
            val okResp = broker.spkiPinnedClient(EgressPurpose.DAEMON, origin, expectedPin)
                .get("https://127.0.0.1:$port/v1/host")
            assertEquals(HttpStatusCode.OK, okResp.status)
            assertEquals("""{"status":"online"}""", okResp.bodyAsText())

            // Mismatched SPKI pin fails the TLS handshake and maps to a clear TLS/SPKI error.
            val thrown = assertFailsWith<Throwable> {
                broker.spkiPinnedClient(EgressPurpose.DAEMON, origin, wrongPin)
                    .get("https://127.0.0.1:$port/v1/host")
            }
            val kiraError = thrown.toKiraError()
            assertIs<KiraError.Network>(kiraError)
            assertTrue(
                kiraError.detail.orEmpty().contains("TLS certificate / SPKI pin verification failed"),
                "unexpected error detail: ${kiraError.detail}",
            )
        } finally {
            broker.close()
            server.stop(0)
            tmpDir.toFile().deleteRecursively()
        }
    }
}
