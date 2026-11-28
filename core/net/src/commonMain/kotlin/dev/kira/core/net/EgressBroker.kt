package dev.kira.core.net

import dev.kira.core.common.SimpleLock
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.api.Send
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.http.HttpHeaders
import io.ktor.http.content.OutgoingContent
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/** Builds platform engines. Production code uses [PlatformEngines]; tests pass a mock engine. */
fun interface EngineFactory {
    /** [guard] is non-null for `url_read` engines, which must resolve through it and must not use a proxy. */
    fun create(guard: SsrfGuard?): HttpClientEngine
}

/** OkHttp on Android and the JVM, Darwin on Apple platforms. */
expect object PlatformEngines : EngineFactory {
    override fun create(guard: SsrfGuard?): HttpClientEngine
}

/**
 * The single egress choke point (T-R1-SEC-03, AT-SEC-19, AT-EGRESS-01). No other module constructs an
 * `HttpClient`; the build's `checkEgressChokePoint` rule enforces that.
 *
 * - [client] returns a client bound to one purpose and one origin. Every request, including each WebSocket
 *   handshake, is checked against the live [policy] and must target the bound origin.
 * - [urlReader] returns the SSRF-guarded reader for untrusted URLs.
 * - Every request is recorded in [log] without bodies.
 *
 * Redirects are never followed automatically. Only [UrlReader] follows them, re-checking each hop.
 */
@OptIn(ExperimentalTime::class)
class EgressBroker(
    private val policy: DestinationPolicy,
    private val log: EgressLogSink,
    private val guard: SsrfGuard = SsrfGuard(),
    private val engines: EngineFactory = PlatformEngines,
    private val nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) : AutoCloseable {
    private val allowlistedEngine by lazy { engines.create(guard = null) }
    private val guardedEngine by lazy { engines.create(guard = guard) }
    private val clients = mutableListOf<HttpClient>()
    private val lock = SimpleLock()

    /** A client for [purpose] that may only reach [destination]. Callers own and may reuse it. */
    fun client(purpose: EgressPurpose, destination: Origin): HttpClient {
        require(purpose != EgressPurpose.URL_READ) { "Use urlReader() for untrusted URLs" }
        val client = HttpClient(allowlistedEngine) {
            configureCommon()
            install(
                egressPlugin(purpose) { origin ->
                    if (origin != destination && !sameWebSocketOrigin(origin, destination)) {
                        EgressDecision.Denied(DenialReason.BOUND_ORIGIN_MISMATCH, "$origin != $destination")
                    } else {
                        policy.decide(purpose, destination)
                    }
                },
            )
        }
        synchronizedAdd(client)
        return client
    }

    /** The SSRF-guarded reader for the `url_read` tool. */
    fun urlReader(maxRedirects: Int = 5, maxBodyBytes: Long = 2L * 1024 * 1024): UrlReader {
        val client = HttpClient(guardedEngine) {
            configureCommon()
            install(
                egressPlugin(EgressPurpose.URL_READ) { origin ->
                    when (val r = guard.checkBlocking(origin)) {
                        is GuardResult.Allowed -> EgressDecision.Allowed
                        is GuardResult.Blocked -> EgressDecision.Denied(r.reason, r.detail)
                    }
                },
            )
        }
        synchronizedAdd(client)
        return UrlReader(client, maxRedirects, maxBodyBytes)
    }

    override fun close() {
        val toClose = lock.withLock { clients.toList().also { clients.clear() } }
        toClose.forEach { it.close() }
    }

    private fun synchronizedAdd(client: HttpClient) {
        lock.withLock { clients += client }
    }

    private fun io.ktor.client.HttpClientConfig<*>.configureCommon() {
        followRedirects = false
        expectSuccess = false
        install(HttpTimeout) {
            connectTimeoutMillis = 15_000
            socketTimeoutMillis = 60_000
        }
        install(WebSockets)
    }

    private fun egressPlugin(purpose: EgressPurpose, decide: (Origin) -> EgressDecision) =
        createClientPlugin("KiraEgress-$purpose") {
            on(Send) { request ->
                val method = request.method.value
                val origin = Origin.of(request.url.build())
                val decision = if (origin == null) {
                    EgressDecision.Denied(DenialReason.UNSUPPORTED_SCHEME, request.url.protocol.name)
                } else {
                    decide(origin)
                }
                val shownOrigin = origin?.toString() ?: request.url.protocol.name
                if (decision is EgressDecision.Denied) {
                    log.record(
                        EgressLogEntry(
                            nowMillis(), purpose, shownOrigin, method, EgressResult.BLOCKED,
                            denialReason = decision.reason,
                        ),
                    )
                    throw EgressDeniedException(decision.reason, decision.detail)
                }
                val requestBytes = (request.body as? OutgoingContent)?.contentLength
                val call = try {
                    proceed(request)
                } catch (t: Throwable) {
                    val denied = generateSequence(t) { it.cause }.filterIsInstance<EgressDeniedException>().firstOrNull()
                    log.record(
                        EgressLogEntry(
                            nowMillis(), purpose, shownOrigin, method,
                            if (denied != null) EgressResult.BLOCKED else EgressResult.FAILED,
                            requestBytes = requestBytes, denialReason = denied?.reason,
                        ),
                    )
                    throw t
                }
                log.record(
                    EgressLogEntry(
                        nowMillis(), purpose, shownOrigin, method, EgressResult.COMPLETED,
                        status = call.response.status.value,
                        requestBytes = requestBytes,
                        responseBytes = call.response.headers[HttpHeaders.ContentLength]?.toLongOrNull(),
                    ),
                )
                call
            }
        }

    /** `wss://host:443` is the WebSocket form of `https://host:443`; voice sessions use it. */
    private fun sameWebSocketOrigin(request: Origin, bound: Origin): Boolean {
        val upgraded = when (bound.scheme) {
            "https" -> "wss"
            "http" -> "ws"
            else -> return false
        }
        return request == bound.copy(scheme = upgraded)
    }
}
