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

    /**
     * Builds an engine that authenticates the TLS peer exclusively by constant-time leaf SPKI SHA-256 pin
     * matching [expectedSpkiSha256]. Test [EngineFactory] lambdas inherit the default delegation to [create].
     */
    fun createSpkiPinned(expectedSpkiSha256: String, streaming: Boolean = false): HttpClientEngine =
        create(guard = null)
}

/** OkHttp on Android and the JVM, Darwin on Apple platforms. */
expect object PlatformEngines : EngineFactory {
    override fun create(guard: SsrfGuard?): HttpClientEngine
    override fun createSpkiPinned(expectedSpkiSha256: String, streaming: Boolean): HttpClientEngine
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
    /**
     * Where the platform HTTP stack resolves names itself (Apple, #122), untrusted URLs are read over this
     * transport instead, connecting only to the addresses the guard approved for that hop. Test engines use none.
     */
    private val pinnedTransport: PinnedTransport? = if (engines === PlatformEngines) platformPinnedTransport() else null,
) : AutoCloseable {
    private data class SpkiClientKey(
        val purpose: EgressPurpose,
        val destination: Origin,
        val spkiSha256: String,
        val streaming: Boolean,
    )

    private var allowlistedEngineInstance: HttpClientEngine? = null
    private var guardedEngineInstance: HttpClientEngine? = null
    private val cachedClients = mutableMapOf<Pair<EgressPurpose, Origin>, HttpClient>()
    private val dedicatedOriginEngines = mutableMapOf<Pair<EgressPurpose, Origin>, HttpClientEngine>()
    private val cachedSpkiClients = mutableMapOf<SpkiClientKey, Pair<HttpClient, HttpClientEngine>>()
    private var cachedUrlReaderClient: HttpClient? = null
    private var cachedWebhookClient: HttpClient? = null
    private val lock = SimpleLock()

    private fun getOrCreateAllowlistedEngineLocked(): HttpClientEngine =
        allowlistedEngineInstance ?: engines.create(guard = null).also { allowlistedEngineInstance = it }

    private fun getOrCreateGuardedEngineLocked(): HttpClientEngine =
        guardedEngineInstance ?: engines.create(guard = guard).also { guardedEngineInstance = it }

    /**
     * Flushes cached allowlisted HTTP clients and recycles the underlying platform engine (e.g. Darwin
     * `NSURLSession`) so stale idle/keep-alive sockets after iOS backgrounding or TCP `ECONNRESET` (`-1005`)
     * are never reused. Safe to call on foreground resume and before pre-first-token stream retries.
     */
    fun resetAllowlistedConnections() {
        if (engines !== PlatformEngines) return
        val (clientsToClose, enginesToClose) = lock.withLock {
            val clients = cachedClients.values.toList()
            cachedClients.clear()
            val engs = mutableListOf<HttpClientEngine>()
            allowlistedEngineInstance?.let { engs += it }
            allowlistedEngineInstance = null
            engs += dedicatedOriginEngines.values
            dedicatedOriginEngines.clear()
            clients to engs
        }
        clientsToClose.forEach { runCatching { it.close() } }
        enginesToClose.forEach { runCatching { it.close() } }
    }

    /**
     * Recycles ONLY the cached client and gives [origin] a brand-new isolated platform engine (`NSURLSession`
     * on iOS / `OkHttpClient` on JVM/Android) without disrupting concurrent requests to other origins
     * (e.g. MCP, OpenCode, or companion daemon).
     */
    fun resetOriginConnections(origin: Origin) {
        if (engines !== PlatformEngines) return
        val (clientsToClose, enginesToClose) = lock.withLock {
            val matchingKeys = cachedClients.keys.filter { it.second == origin }
            val clients = matchingKeys.mapNotNull { cachedClients.remove(it) }
            val engs = matchingKeys.mapNotNull { dedicatedOriginEngines.remove(it) }
            // Pre-bind a fresh dedicated engine only for matching active keys (bounded to avoid unbounded leaks).
            matchingKeys.forEach { key ->
                dedicatedOriginEngines[key] = engines.create(guard = null)
            }
            clients to engs
        }
        clientsToClose.forEach { runCatching { it.close() } }
        enginesToClose.forEach { runCatching { it.close() } }
    }

    /**
     * Returns a cached client bound to [purpose] and [destination] (Issue #24: avoids leaking one
     * `HttpClient` per request). Callers must not close the returned client; [EgressBroker.close] owns it.
     */
    fun client(purpose: EgressPurpose, destination: Origin): HttpClient {
        require(purpose != EgressPurpose.URL_READ) { "Use urlReader() for untrusted URLs" }
        val key = purpose to destination
        return lock.withLock {
            val engine = dedicatedOriginEngines[key] ?: getOrCreateAllowlistedEngineLocked()
            cachedClients.getOrPut(key) {
                HttpClient(engine) {
                    configureCommon(streaming = true)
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
            }
        }
    }

    /**
     * Returns a cached client bound to [purpose] and [destination] whose TLS transport enforces leaf
     * SubjectPublicKeyInfo SHA-256 pinning against [spkiSha256].
     *
     * Unary calls use bounded connect/socket/request timeouts (15 s / 20 s / 25 s) so unreachable peers
     * fail promptly; [streaming] relaxes socket/request timeouts for long-lived streams.
     */
    fun spkiPinnedClient(
        purpose: EgressPurpose,
        destination: Origin,
        spkiSha256: String,
        streaming: Boolean = false,
    ): HttpClient {
        require(purpose != EgressPurpose.URL_READ) { "Use urlReader() for untrusted URLs" }
        val normalizedPin = spkiSha256.trim().lowercase()
        require(isValidSpkiSha256Hex(normalizedPin)) { "spkiSha256 must be a 64-character hex SHA-256 digest" }
        val key = SpkiClientKey(purpose, destination, normalizedPin, streaming)
        return lock.withLock {
            cachedSpkiClients.getOrPut(key) {
                val pinnedEngine = engines.createSpkiPinned(normalizedPin, streaming)
                val client = HttpClient(pinnedEngine) {
                    followRedirects = false
                    expectSuccess = false
                    install(HttpTimeout) {
                        connectTimeoutMillis = 15_000
                        socketTimeoutMillis = if (streaming) Long.MAX_VALUE else 20_000
                        requestTimeoutMillis = if (streaming) Long.MAX_VALUE else 25_000
                    }
                    install(WebSockets) {
                        if (platformPinnedTransport() == null) {
                            pingIntervalMillis = 20_000
                        }
                    }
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
                client to pinnedEngine
            }.first
        }
    }

    /**
     * Client for HITL-approved outgoing webhooks (`webhook_call`).
     *
     * Destinations explicitly allowlisted for [EgressPurpose.WEBHOOK] (for example a local test sink or
     * trusted LAN receiver) use the allowlisted client; all other HTTPS origins go through the SSRF-guarded
     * engine so cloud metadata and private networks stay unreachable even after user approval.
     */
    fun webhookClient(origin: Origin): HttpClient {
        if (policy.decide(EgressPurpose.WEBHOOK, origin) is EgressDecision.Allowed) {
            return client(EgressPurpose.WEBHOOK, origin)
        }
        return lock.withLock {
            cachedWebhookClient ?: HttpClient(getOrCreateGuardedEngineLocked()) {
                configureCommon(streaming = false)
                install(
                    egressPlugin(EgressPurpose.WEBHOOK) { target ->
                        if (target.isCleartext) {
                            EgressDecision.Denied(DenialReason.CLEARTEXT_NOT_ALLOWED, target.toString())
                        } else {
                            when (val r = guard.checkBlocking(target)) {
                                is GuardResult.Allowed -> EgressDecision.Allowed
                                is GuardResult.Blocked -> EgressDecision.Denied(r.reason, r.detail)
                            }
                        }
                    },
                )
            }.also { cachedWebhookClient = it }
        }
    }

    /**
     * Cross-platform SSRF-guarded HTTPS webhook sender. Uses [pinnedTransport] on iOS when the destination is not
     * allowlisted so non-allowlisted webhooks work without triggering iOS's fail-closed guarded Ktor engine (#122).
     */
    suspend fun sendWebhook(
        url: String,
        body: String?,
        contentType: String = "application/json",
        headers: Map<String, String> = emptyMap(),
        maxBodyBytes: Long = 512L * 1024L,
        method: String = "POST",
    ): dev.kira.core.model.Outcome<UrlReadResult> {
        val normalizedMethod = method.trim().uppercase()
        if (normalizedMethod !in setOf("GET", "POST", "PUT", "PATCH")) {
            return dev.kira.core.model.Outcome.Failure(dev.kira.core.model.KiraError.InvalidRequest("unsupported webhook HTTP method: $method"))
        }
        val origin = Origin.parse(url)
            ?: return dev.kira.core.model.Outcome.Failure(dev.kira.core.model.KiraError.InvalidRequest("malformed webhook URL"))
        val allowlisted = policy.decide(EgressPurpose.WEBHOOK, origin) is EgressDecision.Allowed
        if (!allowlisted && origin.isCleartext) {
            log.record(
                EgressLogEntry(
                    nowMillis(), EgressPurpose.WEBHOOK, origin.toString(), normalizedMethod,
                    EgressResult.BLOCKED, status = null, denialReason = DenialReason.CLEARTEXT_NOT_ALLOWED,
                ),
            )
            return dev.kira.core.model.Outcome.Failure(dev.kira.core.model.KiraError.Policy("${DenialReason.CLEARTEXT_NOT_ALLOWED}"))
        }
        if (!allowlisted && pinnedTransport != null) {
            val hops = UrlReader.PinnedHops(guard, PinnedHttpFetcher(pinnedTransport)) { orig, m, result, status, reason ->
                log.record(
                    EgressLogEntry(
                        nowMillis(), EgressPurpose.WEBHOOK, orig, m, result,
                        status = status, denialReason = reason,
                    ),
                )
            }
            return UrlReader(client = null, maxRedirects = 0, maxBodyBytes = maxBodyBytes, pinned = hops)
                .request(normalizedMethod, url, body = body, contentType = contentType, headers = headers)
        }
        val client = webhookClient(origin)
        return UrlReader(client = client, maxRedirects = 0, maxBodyBytes = maxBodyBytes)
            .request(normalizedMethod, url, body = body, contentType = contentType, headers = headers)
    }

    /** The SSRF-guarded reader for the `url_read` tool, reusing one shared guarded [HttpClient]. */
    fun urlReader(maxRedirects: Int = 5, maxBodyBytes: Long = 2L * 1024 * 1024): UrlReader {
        if (pinnedTransport != null) {
            val hops = UrlReader.PinnedHops(guard, PinnedHttpFetcher(pinnedTransport)) { origin, method, result, status, reason ->
                log.record(
                    EgressLogEntry(
                        nowMillis(), EgressPurpose.URL_READ, origin, method, result,
                        status = status, denialReason = reason,
                    ),
                )
            }
            return UrlReader(client = null, maxRedirects, maxBodyBytes, hops)
        }
        val client = lock.withLock {
            cachedUrlReaderClient ?: HttpClient(getOrCreateGuardedEngineLocked()) {
                configureCommon(streaming = false)
                install(
                    egressPlugin(EgressPurpose.URL_READ) { origin ->
                        when (val r = guard.checkBlocking(origin)) {
                            is GuardResult.Allowed -> EgressDecision.Allowed
                            is GuardResult.Blocked -> EgressDecision.Denied(r.reason, r.detail)
                        }
                    },
                )
            }.also { cachedUrlReaderClient = it }
        }
        return UrlReader(client, maxRedirects, maxBodyBytes)
    }

    internal fun cachedClientCount(): Int = lock.withLock {
        cachedClients.size +
            cachedSpkiClients.size +
            (if (cachedUrlReaderClient != null) 1 else 0) +
            (if (cachedWebhookClient != null) 1 else 0)
    }

    override fun close() {
        val (toClose, enginesToClose) = lock.withLock {
            val all = cachedClients.values.toMutableList()
            cachedClients.clear()
            val engs = mutableListOf<HttpClientEngine>()
            if (engines === PlatformEngines) {
                allowlistedEngineInstance?.let { engs += it }
                guardedEngineInstance?.let { engs += it }
                engs += dedicatedOriginEngines.values
            }
            allowlistedEngineInstance = null
            guardedEngineInstance = null
            dedicatedOriginEngines.clear()
            cachedSpkiClients.values.forEach { (client, engine) ->
                all += client
                if (engines === PlatformEngines) {
                    engs += engine
                }
            }
            cachedSpkiClients.clear()
            cachedUrlReaderClient?.let { all += it }
            cachedUrlReaderClient = null
            cachedWebhookClient?.let { all += it }
            cachedWebhookClient = null
            all to engs
        }
        toClose.forEach { it.close() }
        enginesToClose.forEach { it.close() }
    }

    private fun io.ktor.client.HttpClientConfig<*>.configureCommon(streaming: Boolean) {
        followRedirects = false
        expectSuccess = false
        install(HttpTimeout) {
            connectTimeoutMillis = 15_000
            // Streaming SSE / reasoning models / WebSockets must not be cut off by a 60 s socket timeout (Issue #24).
            socketTimeoutMillis = if (streaming) Long.MAX_VALUE else 30_000
            requestTimeoutMillis = if (streaming) Long.MAX_VALUE else 60_000
        }
        install(WebSockets) {
            // Avoid Ktor Darwin's ping-on-close race (KTOR-9639) that can abort iOS apps when a WebSocket closes.
            if (platformPinnedTransport() == null) {
                pingIntervalMillis = 20_000
            }
        }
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
