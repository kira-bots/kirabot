package dev.kira.core.net

import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import okhttp3.Dns
import java.net.InetAddress
import java.net.Proxy
import java.net.Socket
import java.net.UnknownHostException
import javax.net.SocketFactory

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
