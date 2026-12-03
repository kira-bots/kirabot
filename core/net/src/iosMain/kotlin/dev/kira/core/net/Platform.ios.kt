package dev.kira.core.net

import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.darwin.Darwin
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.value
import platform.posix.AF_INET
import platform.posix.AF_INET6
import platform.posix.AF_UNSPEC
import platform.posix.SOCK_STREAM
import platform.posix.addrinfo
import platform.posix.freeaddrinfo
import platform.posix.getaddrinfo
import platform.posix.sockaddr_in
import platform.posix.sockaddr_in6

/**
 * NSURLSession resolves names itself, so it cannot be held to guard-approved addresses. Untrusted URLs are
 * therefore never read through it: [EgressBroker] reads them over [platformPinnedTransport] (#122), and a
 * guarded engine is refused here so nothing can fall back to an unpinned fetch.
 */
actual object PlatformEngines : EngineFactory {
    actual override fun create(guard: SsrfGuard?): HttpClientEngine {
        check(guard == null) { "untrusted URLs are read over the pinned transport on iOS (#122)" }
        return Darwin.create()
    }
}

actual fun platformPinnedTransport(): PinnedTransport? = NetworkPinnedTransport

@OptIn(ExperimentalForeignApi::class)
actual fun systemHostResolver(): HostResolver = HostResolver { host ->
    memScoped {
        val hints = alloc<addrinfo>().apply {
            ai_family = AF_UNSPEC
            ai_socktype = SOCK_STREAM
        }
        val result = alloc<CPointerVar<addrinfo>>()
        if (getaddrinfo(host, null, hints.ptr, result.ptr) != 0) {
            throw HostResolutionException("cannot resolve $host")
        }
        try {
            val out = mutableListOf<IpAddress>()
            var node = result.value
            while (node != null) {
                val info = node.pointed
                val address = info.ai_addr
                if (address != null) {
                    when (info.ai_family) {
                        AF_INET -> {
                            val sin = address.reinterpret<sockaddr_in>().pointed
                            out += IpAddress(sin.sin_addr.ptr.reinterpret<ByteVar>().readBytes(4))
                        }
                        AF_INET6 -> {
                            val sin6 = address.reinterpret<sockaddr_in6>().pointed
                            out += IpAddress(sin6.sin6_addr.ptr.reinterpret<ByteVar>().readBytes(16))
                        }
                    }
                }
                node = info.ai_next
            }
            out.distinct()
        } finally {
            freeaddrinfo(result.value)
        }
    }
}

