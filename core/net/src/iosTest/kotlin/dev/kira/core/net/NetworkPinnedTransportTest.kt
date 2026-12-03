package dev.kira.core.net

import io.ktor.http.Url
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import platform.posix.AF_INET
import platform.posix.SOCK_STREAM
import platform.posix.SOL_SOCKET
import platform.posix.SO_REUSEADDR
import platform.posix.accept
import platform.posix.bind
import platform.posix.getsockname
import platform.posix.listen
import platform.posix.recv
import platform.posix.send
import platform.posix.setsockopt
import platform.posix.sockaddr_in
import platform.posix.socket
import platform.posix.socklen_tVar
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The real Network.framework transport (#122) against a loopback server: it connects to the given address without
 * resolving the host name (`example.test` does not resolve), speaks HTTP over it, applies TLS whenever a server
 * name is given, and fails instead of waiting when nothing listens. Real time (`runBlocking`), not virtual time.
 */
@OptIn(ExperimentalForeignApi::class)
class NetworkPinnedTransportTest {
    private val loopback = IpAddress.parse("127.0.0.1")!!

    /** A one-connection server on 127.0.0.1 that records the request head and answers [response]. */
    private class OneShotServer(private val response: String) {
        private val fd = socket(AF_INET, SOCK_STREAM, 0).also { check(it >= 0) { "socket failed" } }
        val port: Int

        init {
            port = memScoped {
                val one = alloc<IntVar>().apply { value = 1 }
                setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, one.ptr, sizeOf<IntVar>().convert())
                val address = alloc<sockaddr_in>().apply {
                    sin_len = sizeOf<sockaddr_in>().convert()
                    sin_family = AF_INET.convert()
                    sin_port = 0u
                    sin_addr.s_addr = 0x0100007Fu // 127.0.0.1 in network byte order
                }
                check(bind(fd, address.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) == 0) { "bind failed" }
                check(listen(fd, 1) == 0) { "listen failed" }
                val length = alloc<socklen_tVar>().apply { value = sizeOf<sockaddr_in>().convert() }
                check(getsockname(fd, address.ptr.reinterpret(), length.ptr) == 0) { "getsockname failed" }
                val p = address.sin_port.toInt()
                ((p and 0xFF) shl 8) or ((p shr 8) and 0xFF)
            }
        }

        /** Blocks until one client connected, sent something and got [response]; returns what it sent first. */
        fun serveOnce(): String {
            val client = accept(fd, null, null)
            check(client >= 0) { "accept failed" }
            try {
                val received = StringBuilder()
                val buffer = ByteArray(4096)
                while (!received.contains("\r\n\r\n")) {
                    val n = buffer.usePinned { recv(client, it.addressOf(0), buffer.size.convert(), 0) }.toInt()
                    if (n <= 0) break
                    received.append(buffer.decodeToString(0, n))
                }
                val bytes = response.encodeToByteArray()
                bytes.usePinned { send(client, it.addressOf(0), bytes.size.convert(), 0) }
                return received.toString()
            } finally {
                platform.posix.close(client)
            }
        }

        fun shutdown() {
            platform.posix.close(fd)
        }
    }

    @Test fun fetchesOverHttpFromTheGivenAddressWithoutResolvingTheHost() = runBlocking<Unit> {
        val server = OneShotServer(
            "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nTransfer-Encoding: chunked\r\n\r\n" +
                "6\r\npinned\r\n3\r\n ok\r\n0\r\n\r\n",
        )
        try {
            val request = async(Dispatchers.IO) { server.serveOnce() }
            val response = withTimeout(20_000) {
                PinnedHttpFetcher(NetworkPinnedTransport)
                    .get(Url("http://example.test:${server.port}/page?q=1"), listOf(loopback), 1024)
            }
            assertEquals(200, response.status)
            assertEquals("pinned ok", response.body.decodeToString())
            val head = request.await()
            assertTrue(head.startsWith("GET /page?q=1 HTTP/1.1\r\nHost: example.test:${server.port}\r\n"), head)
        } finally {
            server.shutdown()
        }
    }

    @Test fun aServerNameMeansTlsAndAPlainServerIsRejected() = runBlocking<Unit> {
        val server = OneShotServer("HTTP/1.1 200 OK\r\nContent-Length: 7\r\n\r\nsecrets")
        try {
            val hello = async(Dispatchers.IO) { server.serveOnce() }
            assertFailsWith<Exception> {
                withTimeout(20_000) {
                    PinnedHttpFetcher(NetworkPinnedTransport)
                        .get(Url("https://example.test:${server.port}/"), listOf(loopback), 1024)
                }
            }
            // A TLS ClientHello starts with the handshake record type 0x16, never with an HTTP method.
            withTimeout(20_000) { hello.await() }.let { assertTrue(it.isEmpty() || it[0].code == 0x16, it.take(16)) }
        } finally {
            server.shutdown()
        }
    }

    @Test fun nothingListeningFailsInsteadOfWaiting() = runBlocking<Unit> {
        val closed = OneShotServer("").let { it.shutdown(); it.port }
        assertFailsWith<kotlinx.io.IOException> {
            withTimeout(20_000) {
                PinnedHttpFetcher(NetworkPinnedTransport).get(Url("http://example.test:$closed/"), listOf(loopback), 1024)
            }
        }
    }
}
