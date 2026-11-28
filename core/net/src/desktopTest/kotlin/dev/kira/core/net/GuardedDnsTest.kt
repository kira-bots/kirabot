package dev.kira.core.net

import com.sun.net.httpserver.HttpServer
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import kotlinx.coroutines.runBlocking
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** Exercises the real OkHttp engine against a loopback server. */
class GuardedDnsTest {
    private lateinit var server: HttpServer
    private var port = 0

    @BeforeTest fun start() {
        server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/") { exchange ->
            val body = "loopback secret".toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        port = server.address.port
    }

    @AfterTest fun stop() = server.stop(0)

    private fun reader(guard: SsrfGuard) = EgressBroker(DestinationPolicy(), InMemoryEgressLog(), guard).urlReader()

    @Test fun loopbackIsBlockedUnlessTheUserAllowsIt() = runBlocking {
        val blocked = reader(SsrfGuard()).read("http://127.0.0.1:$port/")
        assertIs<KiraError.Policy>((blocked as Outcome.Failure).error)

        val allowed = reader(SsrfGuard(allowedLocalHosts = { setOf("127.0.0.1") })).read("http://127.0.0.1:$port/")
        assertEquals("loopback secret", (allowed as Outcome.Success).value.body.decodeToString())
    }

    @Test fun dnsRebindingBetweenCheckAndConnectIsBlocked() = runBlocking {
        // First answer is public (passes the pre-connect check); the next answer flips to loopback.
        val lookups = AtomicInteger()
        val rebinding = HostResolver { _ ->
            val ip = if (lookups.getAndIncrement() == 0) "93.184.215.14" else "127.0.0.1"
            listOf(IpAddress.parse(ip)!!)
        }
        val result = reader(SsrfGuard(rebinding)).read("http://rebind.example.com:$port/")
        assertIs<Outcome.Failure>(result)
        assertIs<KiraError.Policy>(result.error)
        assertEquals(2, lookups.get()) // the connection-time lookup re-ran the guard and refused
    }
}
