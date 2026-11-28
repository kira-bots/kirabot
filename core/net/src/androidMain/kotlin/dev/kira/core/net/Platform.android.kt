package dev.kira.core.net

import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import okhttp3.Dns
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException

actual object PlatformEngines : EngineFactory {
    actual override fun create(guard: SsrfGuard?): HttpClientEngine = OkHttp.create {
        config {
            followRedirects(false)
            followSslRedirects(false)
            if (guard != null) {
                // Resolve, check and pin: OkHttp connects only to the addresses the guard approved,
                // and a proxy would resolve names itself, so untrusted fetches never use one.
                dns(GuardedDns(guard))
                proxy(Proxy.NO_PROXY)
            }
        }
    }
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
