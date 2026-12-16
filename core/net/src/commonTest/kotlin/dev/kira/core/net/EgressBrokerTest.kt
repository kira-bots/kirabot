package dev.kira.core.net

import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class EgressBrokerTest {
    private val openai = Origin("https", "api.openai.com", 443)
    private val local = Origin("http", "localhost", 8080)
    private val requested = mutableListOf<String>()
    private val log = InMemoryEgressLog()

    private fun broker(
        policy: DestinationPolicy,
        guard: SsrfGuard = SsrfGuard({ throw HostResolutionException("no DNS in tests") }),
        handler: MockRequestHandler = { request ->
            requested += request.url.toString()
            respond("ok", HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, "2"))
        },
    ) = EgressBroker(policy, log, guard, EngineFactory { MockEngine(handler) }, nowMillis = { 42L })

    private fun policy(vararg entries: AllowedDestination) = DestinationPolicy(entries.toList())

    @Test fun allowsTheBoundDestinationAndLogsWithoutPathsOrBodies() = runTest {
        val b = broker(policy(AllowedDestination(openai, setOf(EgressPurpose.PROVIDER), label = "OpenAI")))
        val response = b.client(EgressPurpose.PROVIDER, openai).post("https://api.openai.com/v1/responses?key=secret") {
            setBody("prompt text")
        }
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(listOf("https://api.openai.com/v1/responses?key=secret"), requested)
        val entry = log.entries.value.single()
        assertEquals(EgressResult.COMPLETED, entry.result)
        assertEquals("https://api.openai.com:443", entry.origin)
        assertEquals(200, entry.status)
        assertTrue("secret" !in entry.toString() && "prompt" !in entry.toString())
    }

    @Test fun refusesOtherOriginsEvenWhenTheyAreAllowlisted() = runTest {
        val other = Origin("https", "api.anthropic.com", 443)
        val b = broker(
            policy(
                AllowedDestination(openai, setOf(EgressPurpose.PROVIDER), label = "OpenAI"),
                AllowedDestination(other, setOf(EgressPurpose.PROVIDER), label = "Anthropic"),
            ),
        )
        val e = assertFailsWith<EgressDeniedException> {
            b.client(EgressPurpose.PROVIDER, openai).get("https://api.anthropic.com/v1/messages")
        }
        assertEquals(DenialReason.BOUND_ORIGIN_MISMATCH, e.reason)
        assertIs<KiraError.Policy>(e.toKiraError())
        assertTrue(requested.isEmpty())
        assertEquals(EgressResult.BLOCKED, log.entries.value.single().result)
    }

    @Test fun revokingADestinationBlocksClientsAlreadyHandedOut() = runTest {
        val p = policy(AllowedDestination(openai, setOf(EgressPurpose.PROVIDER), label = "OpenAI"))
        val client = broker(p).client(EgressPurpose.PROVIDER, openai)
        client.get("https://api.openai.com/v1/models")
        p.replaceAll(emptyList())
        val e = assertFailsWith<EgressDeniedException> { client.get("https://api.openai.com/v1/models") }
        assertEquals(DenialReason.NOT_ALLOWLISTED, e.reason)
    }

    @Test fun enforcesPurposeAndCleartextRules() = runTest {
        val p = policy(
            AllowedDestination(openai, setOf(EgressPurpose.PROVIDER), label = "OpenAI"),
            AllowedDestination(local, setOf(EgressPurpose.PROVIDER), allowCleartext = false, label = "llama.cpp"),
        )
        val b = broker(p)
        assertEquals(
            DenialReason.PURPOSE_MISMATCH,
            assertFailsWith<EgressDeniedException> { b.client(EgressPurpose.MCP, openai).get("https://api.openai.com/") }.reason,
        )
        assertEquals(
            DenialReason.CLEARTEXT_NOT_ALLOWED,
            assertFailsWith<EgressDeniedException> { b.client(EgressPurpose.PROVIDER, local).get("http://localhost:8080/v1/models") }.reason,
        )
        p.replaceAll(listOf(AllowedDestination(local, setOf(EgressPurpose.PROVIDER), allowCleartext = true, label = "llama.cpp")))
        assertEquals(HttpStatusCode.OK, b.client(EgressPurpose.PROVIDER, local).get("http://localhost:8080/v1/models").status)
    }

    @Test fun webSocketHandshakeToTheBoundOriginIsAllowed() = runTest {
        val b = broker(policy(AllowedDestination(openai, setOf(EgressPurpose.VOICE), label = "OpenAI")))
        // MockEngine cannot upgrade; a plain request with the wss origin exercises the same policy path.
        b.client(EgressPurpose.VOICE, openai).get("wss://api.openai.com/v1/realtime")
        assertEquals(EgressResult.COMPLETED, log.entries.value.single().result)
    }

    @Test fun mapsHttpStatusesToKiraErrors() = runTest {
        val statuses = mapOf(
            401 to KiraError.Auth::class, 402 to KiraError.Quota::class, 429 to KiraError.RateLimit::class,
            400 to KiraError.InvalidRequest::class, 503 to KiraError.ProviderUnavailable::class,
        )
        for ((code, kind) in statuses) {
            val b = broker(policy(AllowedDestination(openai, setOf(EgressPurpose.PROVIDER), label = "OpenAI"))) {
                respond("", HttpStatusCode.fromValue(code), headersOf(HttpHeaders.RetryAfter, "3"))
            }
            val error = b.client(EgressPurpose.PROVIDER, openai).get("https://api.openai.com/").statusToKiraError()
            assertTrue(kind.isInstance(error), "$code -> $error")
            if (error is KiraError.RateLimit) assertEquals(3_000L, error.retryAfterMillis)
        }
    }

    @Test fun cachesClientsPerPurposeAndOriginAcrossRepeatedCalls() = runTest {
        val b = broker(policy(AllowedDestination(openai, setOf(EgressPurpose.PROVIDER), label = "OpenAI")))
        repeat(1_000) {
            val res = b.client(EgressPurpose.PROVIDER, openai).post("https://api.openai.com/v1/responses") {
                setBody("ok")
            }
            assertEquals(HttpStatusCode.OK, res.status)
        }
        assertEquals(1, b.cachedClientCount(), "broker must reuse one client per (purpose, origin)")
        b.close()
        assertEquals(0, b.cachedClientCount())
    }
}

class UrlReaderTest {
    private val dns = mapOf(
        "example.com" to "93.184.215.14",
        "a.example.com" to "93.184.215.15",
        "evil.example.com" to "127.0.0.1",
    )
    private val guard = SsrfGuard({ host -> listOf(IpAddress.parse(dns[host] ?: throw HostResolutionException(host))!!) })
    private val log = InMemoryEgressLog()

    private fun reader(maxBody: Long = 1024, handler: MockRequestHandler) =
        EgressBroker(DestinationPolicy(), log, guard, EngineFactory { MockEngine(handler) }).urlReader(maxBodyBytes = maxBody)

    @Test fun readsPublicPagesAndTruncatesLargeBodies() = runTest {
        val r = reader(maxBody = 5) { respond("hello world", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/plain")) }
            .read("https://example.com/page")
        assertIs<Outcome.Success<UrlReadResult>>(r)
        assertEquals("hello", r.value.body.decodeToString())
        assertTrue(r.value.truncated)
    }

    @Test fun reChecksEveryRedirectHop() = runTest {
        val seen = mutableListOf<String>()
        val r = reader { request ->
            seen += request.url.host
            when (request.url.host) {
                "example.com" -> respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://a.example.com/x"))
                "a.example.com" -> respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "http://evil.example.com/admin"))
                else -> respond("internal secrets", HttpStatusCode.OK)
            }
        }.read("https://example.com/")
        assertIs<Outcome.Failure>(r)
        assertIs<KiraError.Policy>(r.error)
        assertEquals(listOf("example.com", "a.example.com"), seen) // the loopback hop never reached the engine
        assertEquals(EgressResult.BLOCKED, log.entries.value.last().result)
    }

    @Test fun stopsAfterTooManyRedirects() = runTest {
        var n = 0
        val r = reader { respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://example.com/${n++}")) }
            .read("https://example.com/")
        assertIs<Outcome.Failure>(r)
        assertEquals(KiraError.Policy("TOO_MANY_REDIRECTS"), r.error)
        assertEquals(6, n) // the first request plus five redirects
    }

    @Test fun rejectsCredentialsAndBlockedTargetsUpFront() = runTest {
        val r1 = reader { error("must not be called") }.read("https://user:pass@example.com/")
        assertEquals(KiraError.Policy("credentials in URL"), (r1 as Outcome.Failure).error)
        val r2 = reader { error("must not be called") }.read("http://169.254.169.254/latest/meta-data/")
        assertIs<KiraError.Policy>((r2 as Outcome.Failure).error)
        val r3 = reader { error("must not be called") }.read("file:///etc/passwd")
        assertIs<KiraError.Policy>((r3 as Outcome.Failure).error)
    }

    @Test fun replaceForPurposesPreservesOtherSubsystems() {
        val policy = DestinationPolicy(
            listOf(
                AllowedDestination(Origin.parse("https://api.openai.com")!!, setOf(EgressPurpose.PROVIDER, EgressPurpose.VOICE), label = "OpenAI"),
                AllowedDestination(Origin.parse("https://mcp.example.com")!!, setOf(EgressPurpose.MCP), label = "MCP"),
                AllowedDestination(Origin.parse("https://t3.example.com")!!, setOf(EgressPurpose.T3), label = "T3"),
            ),
        )
        policy.replaceForPurposes(
            setOf(EgressPurpose.PROVIDER, EgressPurpose.VOICE),
            listOf(AllowedDestination(Origin.parse("https://api.anthropic.com")!!, setOf(EgressPurpose.PROVIDER), label = "Anthropic")),
        )
        assertEquals(EgressDecision.Allowed, policy.decide(EgressPurpose.PROVIDER, Origin.parse("https://api.anthropic.com")!!))
        assertIs<EgressDecision.Denied>(policy.decide(EgressPurpose.PROVIDER, Origin.parse("https://api.openai.com")!!))
        assertEquals(EgressDecision.Allowed, policy.decide(EgressPurpose.MCP, Origin.parse("https://mcp.example.com")!!))
        assertEquals(EgressDecision.Allowed, policy.decide(EgressPurpose.T3, Origin.parse("https://t3.example.com")!!))
    }
}
