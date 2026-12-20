package dev.kira.core.net

import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import okhttp3.Dns
import java.net.InetAddress
import java.net.Proxy
import java.net.Socket
import java.net.UnknownHostException
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.SocketFactory
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSession
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

actual object PlatformEngines : EngineFactory {
    actual override fun create(guard: SsrfGuard?): HttpClientEngine = OkHttp.create {
        config {
            followRedirects(false)
            followSslRedirects(false)
            socketFactory(NoDelaySocketFactory())
            if (guard != null) {
                // Resolve, check and pin: OkHttp connects only to the addresses the guard approved,
                // and a proxy would resolve names itself, so untrusted fetches never use one.
                dns(GuardedDns(guard))
                proxy(Proxy.NO_PROXY)
            }
        }
    }

    actual override fun createSpkiPinned(expectedSpkiSha256: String, streaming: Boolean): HttpClientEngine {
        val normalizedPin = expectedSpkiSha256.trim().lowercase()
        require(isValidSpkiSha256Hex(normalizedPin)) { "expectedSpkiSha256 must be 64 hex chars" }
        val trustManager = SpkiPinTrustManager(normalizedPin)
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(trustManager), null)
        }
        return OkHttp.create {
            config {
                followRedirects(false)
                followSslRedirects(false)
                socketFactory(NoDelaySocketFactory())
                sslSocketFactory(sslContext.socketFactory, trustManager)
                hostnameVerifier(SpkiPinHostnameVerifier(normalizedPin))
            }
        }
    }
}

private class SpkiPinTrustManager(private val expectedPinHex: String) : X509TrustManager {
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        throw CertificateException("Client certificate authentication is not supported")
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.firstOrNull()
            ?: throw CertificateException("Server presented an empty certificate chain")
        val spkiDer = leaf.publicKey?.encoded
            ?: throw CertificateException("Server certificate missing SubjectPublicKeyInfo")
        val actualHex = computeSpkiSha256Hex(spkiDer)
        if (!matchesSpkiPin(actualHex, expectedPinHex)) {
            throw CertificateException(
                "SPKI pin mismatch: expected ${expectedPinHex.take(12)}..., got ${actualHex.take(12)}...",
            )
        }
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

private class SpkiPinHostnameVerifier(private val expectedPinHex: String) : HostnameVerifier {
    override fun verify(hostname: String, session: SSLSession): Boolean {
        val leaf = runCatching { session.peerCertificates.firstOrNull() as? X509Certificate }
            .getOrNull() ?: return false
        val spkiDer = leaf.publicKey?.encoded ?: return false
        val actualHex = computeSpkiSha256Hex(spkiDer)
        return matchesSpkiPin(actualHex, expectedPinHex)
    }
}

/**
 * Sockets with Nagle's algorithm off, as curl and most HTTP clients use. OkHttp writes a request's headers and
 * body in separate writes. With Nagle on, a body that needs more than one write waits for the server to
 * acknowledge what was sent, and a server that delays its acknowledgements holds it for up to 40 ms. On CI this
 * added about 40 ms to every follow-up request after a tool call, whose body carries the tool definitions
 * (AT-ORCH-06). TLS sockets are layered on these, so HTTPS requests get the same.
 */
internal class NoDelaySocketFactory(private val delegate: SocketFactory = SocketFactory.getDefault()) : SocketFactory() {
    override fun createSocket(): Socket = delegate.createSocket().noDelay()

    override fun createSocket(host: String, port: Int): Socket = delegate.createSocket(host, port).noDelay()

    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
        delegate.createSocket(host, port, localHost, localPort).noDelay()

    override fun createSocket(host: InetAddress, port: Int): Socket = delegate.createSocket(host, port).noDelay()

    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
        delegate.createSocket(address, port, localAddress, localPort).noDelay()

    private fun Socket.noDelay(): Socket = apply { tcpNoDelay = true }
}

/** OkHttp DNS that returns only guard-approved addresses. */
internal class GuardedDns(private val guard: SsrfGuard) : Dns {
    override fun lookup(hostname: String): List<InetAddress> = when (val r = guard.checkHostBlocking(hostname)) {
        is GuardResult.Allowed -> r.addresses.map { InetAddress.getByAddress(hostname, it.toByteArray()) }
        is GuardResult.Blocked -> throw GuardedLookupException(EgressDeniedException(r.reason, r.detail))
    }
}

/** OkHttp only propagates [UnknownHostException] from DNS; the cause carries the denial. */
internal class GuardedLookupException(denied: EgressDeniedException) : UnknownHostException(denied.message) {
    init {
        initCause(denied)
    }
}

actual fun systemHostResolver(): HostResolver = HostResolver { host ->
    try {
        InetAddress.getAllByName(host).map { IpAddress(it.address) }
    } catch (e: UnknownHostException) {
        throw HostResolutionException("cannot resolve $host")
    }
}

/** OkHttp connects only to the addresses [GuardedDns] approved, so no separate pinned transport is needed. */
actual fun platformPinnedTransport(): PinnedTransport? = null
