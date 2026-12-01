package dev.kira.core.net

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import kotlin.test.Test
import kotlin.test.assertTrue

/** The OkHttp engine's sockets turn Nagle's algorithm off (AT-ORCH-06: it held tool follow-ups for 40 ms). */
class NoDelaySocketFactoryTest {
    @Test fun everySocketHasNagleOff() {
        ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { server ->
            val factory = NoDelaySocketFactory()
            factory.createSocket().use { unconnected ->
                assertTrue(unconnected.tcpNoDelay, "a socket OkHttp connects itself")
                unconnected.connect(InetSocketAddress(server.inetAddress, server.localPort))
                assertTrue(unconnected.tcpNoDelay, "still off once connected")
            }
            factory.createSocket(server.inetAddress, server.localPort).use { assertTrue(it.tcpNoDelay) }
            factory.createSocket(server.inetAddress.hostAddress, server.localPort).use { assertTrue(it.tcpNoDelay) }
        }
    }
}
