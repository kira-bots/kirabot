package dev.kira.core.net

import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Untrusted URL reads where the HTTP stack cannot pin addresses (iOS, #122): every hop is checked by the guard and
 * the connection goes only to an address the guard approved for that hop, so DNS rebinding cannot reach a private
 * address between the check and the connection.
 */
class PinnedUrlReaderTest {
    private class Opened(val address: String, val port: Int, val tlsServerName: String?, val request: StringBuilder)

    /** Answers by address with a scripted raw HTTP response, delivered in small pieces. */
    private class RecordingTransport(private val responses: Map<String, String>) : PinnedTransport {
        val opened = mutableListOf<Opened>()

        override suspend fun open(address: IpAddress, port: Int, tlsServerName: String?): PinnedConnection {
            val request = StringBuilder()
            opened += Opened(address.toString(), port, tlsServerName, request)
            val response = responses[address.toString()] ?: throw IOException("connection refused")
            var bytes = response.encodeToByteArray()
            return object : PinnedConnection {
                override suspend fun write(bytes: ByteArray) {
                    request.append(bytes.decodeToString())
                }

                override suspend fun read(max: Int): ByteArray? {
                    if (bytes.isEmpty()) return null
                    val n = minOf(max, 7, bytes.size)
                    return bytes.copyOfRange(0, n).also { bytes = bytes.copyOfRange(n, bytes.size) }
                }

                override fun close() = Unit
            }
        }
    }

    private val log = InMemoryEgressLog()

    private fun reader(transport: PinnedTransport, resolver: HostResolver, maxBody: Long = 1024) =
        EgressBroker(
            DestinationPolicy(),
            log,
            SsrfGuard(resolver),
            EngineFactory { error("untrusted reads must not use the platform HTTP stack here") },
            pinnedTransport = transport,
        ).urlReader(maxBodyBytes = maxBody)

    @Test fun aRebindingHostIsReachedOnlyAtTheAddressTheGuardApproved() = runTest {
        // The first lookup answers a public address; any later lookup would answer loopback.
        var lookups = 0
        val resolver = HostResolver { host ->
            check(host == "example.com")
            lookups++
            listOf(IpAddress.parse(if (lookups == 1) "93.184.215.14" else "127.0.0.1")!!)
        }
        val transport = RecordingTransport(
            mapOf(
                "93.184.215.14" to "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: 5\r\n\r\nhello",
                "127.0.0.1" to "HTTP/1.1 200 OK\r\nContent-Length: 7\r\n\r\nsecrets",
            ),
        )
        val r = reader(transport, resolver).read("https://example.com/page?q=1")
        assertIs<Outcome.Success<UrlReadResult>>(r)
        assertEquals("hello", r.value.body.decodeToString())
        assertEquals("text/plain", r.value.contentType)
        assertEquals(1, lookups, "the name is looked up once per hop, by the guard only")
        val only = transport.opened.single()
        assertEquals("93.184.215.14", only.address)
        assertEquals(443, only.port)
        assertEquals("example.com", only.tlsServerName, "TLS still checks the certificate for the host name")
        assertTrue(only.request.startsWith("GET /page?q=1 HTTP/1.1\r\nHost: example.com\r\n"), only.request.toString())
        assertEquals(EgressResult.COMPLETED, log.entries.value.single().result)
        assertEquals(200, log.entries.value.single().status)
    }

    @Test fun everyRedirectHopIsCheckedAndAPrivateHopIsNeverConnected() = runTest {
        val dns = mapOf("example.com" to "93.184.215.14", "a.example.com" to "93.184.215.15", "evil.example.com" to "10.0.0.5")
        val resolver = HostResolver { host -> listOf(IpAddress.parse(dns[host] ?: throw HostResolutionException(host))!!) }
        val transport = RecordingTransport(
            mapOf(
                "93.184.215.14" to "HTTP/1.1 302 Found\r\nLocation: http://a.example.com/x\r\nContent-Length: 0\r\n\r\n",
                "93.184.215.15" to "HTTP/1.1 301 Moved\r\nLocation: http://evil.example.com/admin\r\nContent-Length: 0\r\n\r\n",
                "10.0.0.5" to "HTTP/1.1 200 OK\r\nContent-Length: 7\r\n\r\nsecrets",
            ),
        )
        val r = reader(transport, resolver).read("https://example.com/")
        assertIs<Outcome.Failure>(r)
        assertIs<KiraError.Policy>(r.error)
        assertEquals(listOf("93.184.215.14", "93.184.215.15"), transport.opened.map { it.address })
        assertEquals(listOf("example.com", null), transport.opened.map { it.tlsServerName }, "plain HTTP has no TLS name")
        assertEquals(80, transport.opened[1].port)
        assertEquals(
            listOf(EgressResult.COMPLETED, EgressResult.COMPLETED, EgressResult.BLOCKED),
            log.entries.value.map { it.result },
        )
    }

    @Test fun chunkedBodiesAreDecodedAndCappedAndTheNextApprovedAddressIsTried() = runTest {
        val resolver = HostResolver { listOf(IpAddress.parse("93.184.215.20")!!, IpAddress.parse("93.184.215.21")!!) }
        val transport = RecordingTransport(
            mapOf(
                // The first address refuses; the second is approved too and answers.
                "93.184.215.21" to "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n" +
                    "5\r\nhello\r\n7;ext=1\r\n, world\r\n0\r\n\r\n",
            ),
        )
        val full = reader(transport, resolver).read("https://example.com/")
        assertIs<Outcome.Success<UrlReadResult>>(full)
        assertEquals("hello, world", full.value.body.decodeToString())
        assertEquals(false, full.value.truncated)
        assertEquals(listOf("93.184.215.20", "93.184.215.21"), transport.opened.map { it.address })

        val capped = reader(transport, resolver, maxBody = 8).read("https://example.com/")
        assertIs<Outcome.Success<UrlReadResult>>(capped)
        assertEquals("hello, w", capped.value.body.decodeToString())
        assertTrue(capped.value.truncated)
    }

    @Test fun aFailedConnectionIsLoggedAndReportedWithoutFallingBack() = runTest {
        val resolver = HostResolver { listOf(IpAddress.parse("93.184.215.30")!!) }
        val transport = RecordingTransport(emptyMap())
        val r = reader(transport, resolver).read("https://example.com/")
        assertIs<Outcome.Failure>(r)
        assertEquals(EgressResult.FAILED, log.entries.value.single().result)
        assertNull(log.entries.value.single().status)
    }

    @Test fun aMalformedResponseIsAFailureNotABody() = runTest {
        val resolver = HostResolver { listOf(IpAddress.parse("93.184.215.31")!!) }
        val transport = RecordingTransport(mapOf("93.184.215.31" to "SSH-2.0-OpenSSH\r\n\r\n"))
        val r = reader(transport, resolver).read("http://example.com/")
        assertIs<Outcome.Failure>(r)
        assertEquals("93.184.215.31", transport.opened.single().address)
    }

    @Test fun postSendsHeadersAndBodyInSingleWriteLogsPostAndRetriesOnConnectException() = runTest {
        val resolver = HostResolver { listOf(IpAddress.parse("93.184.215.40")!!, IpAddress.parse("93.184.215.41")!!) }
        val writeCounts = mutableMapOf<String, Int>()
        val requests = mutableMapOf<String, String>()
        val transport = PinnedTransport { address, _, _ ->
            val addr = address.toString()
            var responseBytes = "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: 2\r\n\r\nok".encodeToByteArray()
            object : PinnedConnection {
                override suspend fun write(bytes: ByteArray) {
                    writeCounts[addr] = (writeCounts[addr] ?: 0) + 1
                    if (addr == "93.184.215.40") throw PinnedConnectException("ipv6 unreachable")
                    requests[addr] = (requests[addr] ?: "") + bytes.decodeToString()
                }

                override suspend fun read(max: Int): ByteArray? {
                    if (responseBytes.isEmpty()) return null
                    val out = responseBytes
                    responseBytes = ByteArray(0)
                    return out
                }

                override fun close() = Unit
            }
        }
        val res = reader(transport, resolver).post("https://example.com/search", "q=iphone", "application/x-www-form-urlencoded")
        assertIs<Outcome.Success<UrlReadResult>>(res)
        assertEquals("ok", res.value.body.decodeToString())
        assertEquals(1, writeCounts["93.184.215.41"], "POST headers and body must be sent in a single write call")
        val rawReq = requests["93.184.215.41"]!!
        assertTrue(rawReq.startsWith("POST /search HTTP/1.1\r\n"), rawReq)
        assertTrue(rawReq.endsWith("\r\n\r\nq=iphone"), rawReq)
        assertEquals("POST", log.entries.value.single().method)
        assertEquals(EgressResult.COMPLETED, log.entries.value.single().result)
    }

    @Test fun stripsCredentialsOnCrossOriginRedirectHandles100ContinueAndRejectsCrlfContentType() = runTest {
        val resolver = HostResolver { host ->
            when (host) {
                "a.example" -> listOf(IpAddress.parse("93.184.215.50")!!)
                "b.example" -> listOf(IpAddress.parse("93.184.215.51")!!)
                else -> emptyList()
            }
        }
        val received = mutableMapOf<String, String>()
        val transport = PinnedTransport { address, _, _ ->
            val addr = address.toString()
            var responseBytes = when (addr) {
                "93.184.215.50" ->
                    "HTTP/1.1 302 Found\r\nLocation: https://b.example/final\r\nContent-Length: 0\r\n\r\n".encodeToByteArray()
                else ->
                    "HTTP/1.1 100 Continue\r\n\r\nHTTP/1.1 200 OK\r\nContent-Length: 4\r\n\r\ndone".encodeToByteArray()
            }
            object : PinnedConnection {
                override suspend fun write(bytes: ByteArray) {
                    received[addr] = (received[addr] ?: "") + bytes.decodeToString()
                }

                override suspend fun read(max: Int): ByteArray? {
                    if (responseBytes.isEmpty()) return null
                    val out = responseBytes
                    responseBytes = ByteArray(0)
                    return out
                }

                override fun close() = Unit
            }
        }
        val res = reader(transport, resolver).read(
            "https://a.example/start",
            headers = mapOf(
                "Authorization" to "Bearer top-secret",
                "X-Subscription-Token" to "brave-secret",
                "X-Safe" to "keep-me",
            ),
        )
        val ok = assertIs<Outcome.Success<UrlReadResult>>(res).value
        assertEquals(200, ok.status)
        assertEquals("done", ok.body.decodeToString())
        val firstReq = received["93.184.215.50"]!!
        val secondReq = received["93.184.215.51"]!!
        assertTrue("Authorization: Bearer top-secret" in firstReq)
        assertTrue("Authorization" !in secondReq, "cross-origin redirect must strip Authorization")
        assertTrue("X-Subscription-Token" !in secondReq, "cross-origin redirect must strip X-Subscription-Token")
        assertTrue("X-Safe: keep-me" in secondReq)

        // CRLF in contentType must be rejected before writing raw HTTP/1.1 headers.
        val crlf = reader(transport, resolver).post("https://b.example/x", "a=1", "text/plain\r\nX-Injected: yes")
        assertIs<Outcome.Failure>(crlf)
    }

    @Test fun sendWebhookUsesPinnedTransportOnIosWithoutGuardedEngine() = runTest {
        val resolver = HostResolver { listOf(IpAddress.parse("93.184.215.60")!!) }
        var sentBody = ""
        val transport = PinnedTransport { _, _, _ ->
            var responseBytes = "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok".encodeToByteArray()
            object : PinnedConnection {
                override suspend fun write(bytes: ByteArray) {
                    sentBody += bytes.decodeToString()
                }

                override suspend fun read(max: Int): ByteArray? {
                    if (responseBytes.isEmpty()) return null
                    val out = responseBytes
                    responseBytes = ByteArray(0)
                    return out
                }

                override fun close() = Unit
            }
        }
        val broker = EgressBroker(
            policy = DestinationPolicy(),
            log = log,
            guard = SsrfGuard(resolver),
            engines = EngineFactory { guard ->
                check(guard == null) { "untrusted URLs must use pinnedTransport on iOS" }
                error("should not allocate allowlisted engine for non-allowlisted webhook")
            },
            pinnedTransport = transport,
        )
        val res = broker.sendWebhook("https://hooks.example.com/notify", """{"ok":true}""")
        val ok = assertIs<Outcome.Success<UrlReadResult>>(res).value
        assertEquals(200, ok.status)
        assertTrue("""{"ok":true}""" in sentBody)
        // PUT / PATCH / GET webhook methods also route over pinnedTransport cleanly.
        sentBody = ""
        val putRes = broker.sendWebhook("https://hooks.example.com/notify", """{"v":2}""", method = "PUT")
        assertIs<Outcome.Success<UrlReadResult>>(putRes)
        assertTrue(sentBody.startsWith("PUT /notify HTTP/1.1\r\n"), sentBody)
        // Cleartext non-allowlisted webhook must be blocked.
        assertIs<Outcome.Failure>(broker.sendWebhook("http://hooks.example.com/notify", "{}"))
        broker.close()
    }

    @Test fun pinnedHttpRejectsNegativeChunkSizeInvalidHeaderNamesAndBlocksTransferEncoding() = runTest {
        val resolver = HostResolver { listOf(IpAddress.parse("93.184.215.61")!!) }
        // 1. Negative hex chunk size must be rejected as malformed.
        val negChunkTransport = RecordingTransport(
            mapOf(
                "93.184.215.61" to "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n-5\r\nhello\r\n0\r\n\r\n",
            ),
        )
        assertIs<Outcome.Failure>(reader(negChunkTransport, resolver).read("https://example.com/neg"))

        // 2. Non-RFC-7230 header name (containing space) must be rejected before writing.
        val okTransport = RecordingTransport(
            mapOf("93.184.215.61" to "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok"),
        )
        assertIs<Outcome.Failure>(
            reader(okTransport, resolver).read("https://example.com/hdr", headers = mapOf("Bad Header" to "val")),
        )

        // 3. Transfer-Encoding header passed by caller must be blocked from outbound request.
        val clean = assertIs<Outcome.Success<UrlReadResult>>(
            reader(okTransport, resolver).read(
                "https://example.com/te",
                headers = mapOf("Transfer-Encoding" to "chunked", "X-Custom" to "ok"),
            ),
        )
        assertEquals(200, clean.value.status)
        val wireReq = okTransport.opened.last().request.toString()
        assertTrue("Transfer-Encoding" !in wireReq, "Transfer-Encoding must never be forwarded: $wireReq")
        assertTrue("X-Custom: ok" in wireReq, wireReq)
    }
}
