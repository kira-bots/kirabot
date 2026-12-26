package dev.kira.integrations.mcp

import dev.kira.core.common.SimpleLock
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.Origin
import dev.kira.core.net.toKiraError
import dev.kira.security.secrets.SecretStore
import dev.kira.domain.mcp.McpAuthKind
import dev.kira.domain.mcp.McpCallResult
import dev.kira.domain.mcp.McpClientPort
import dev.kira.domain.mcp.McpServerEndpoint
import dev.kira.domain.mcp.McpToolSpec
import dev.kira.domain.mcp.McpTransportKind
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.io.Buffer
import kotlinx.io.readByteArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * MCP Streamable HTTP (`2025-11-25`, negotiating down to `2024-11-05`) client routed strictly through [EgressBroker] (T-R1-MCP-01, ADR-018, Issue #27).
 * - Never sends a browser `Origin` header.
 * - Sends `notifications/initialized` after `initialize`, stores and validates the negotiated `protocolVersion`.
 * - Follows `nextCursor` pagination on `tools/list` (bounded at [MAX_LIST_PAGES]).
 * - Streams both JSON and SSE responses with a hard byte limit ([MAX_RESPONSE_BYTES]).
 * - Formats non-text and `structuredContent` tool outputs safely.
 */
class StreamableHttpMcpClient(
    private val broker: EgressBroker,
    private val secrets: SecretStore,
    private val purpose: EgressPurpose = EgressPurpose.MCP,
    private val stdioFallback: McpClientPort? = null,
    private val maxResponseBytes: Long = MAX_RESPONSE_BYTES,
) : McpClientPort {
    private sealed interface InitFlightOutcome {
        class Done(val outcome: Outcome<JsonObject>) : InitFlightOutcome
        data object LeaderCancelled : InitFlightOutcome
    }

    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val lock = SimpleLock()
    private val sessions = mutableMapOf<String, String>()
    private val negotiatedVersions = mutableMapOf<String, String>()
    private val generations = mutableMapOf<String, Long>()
    private val inFlightInit = mutableMapOf<String, kotlinx.coroutines.CompletableDeferred<InitFlightOutcome>>()
    private val initFailedUntil = mutableMapOf<String, kotlin.time.TimeSource.Monotonic.ValueTimeMark>()
    private var nextId = 1L

    private fun clientFor(origin: Origin): HttpClient = broker.client(purpose, origin)

    override val supportsStdio: Boolean get() = stdioFallback?.supportsStdio == true

    override fun release(serverId: String) {
        lock.withLock {
            generations[serverId] = (generations[serverId] ?: 0L) + 1L
            sessions.remove(serverId)
            negotiatedVersions.remove(serverId)
            initFailedUntil.remove(serverId)
        }
        stdioFallback?.release(serverId)
    }

    override suspend fun initialize(server: McpServerEndpoint): Outcome<JsonObject> {
        if (server.transport == McpTransportKind.STDIO) {
            return stdioFallback?.initialize(server)
                ?: Outcome.Failure(KiraError.Policy("stdio MCP transport is only available on desktop"))
        }
        // Single-flight initialize per serverId without any global cross-server mutex: parallel calls to the
        // same server coalesce, and cancelling the leader lets active followers retry cleanly instead of cancelling them.
        while (true) {
            val (existingFlight, ownFlight, recentFailure, startGen) = lock.withLock {
                val active = inFlightInit[server.serverId]
                if (active != null) {
                    Quad(active, null, false, 0L)
                } else {
                    val blockedUntil = initFailedUntil[server.serverId]
                    if (blockedUntil != null && blockedUntil.hasNotPassedNow()) {
                        Quad(null, null, true, 0L)
                    } else {
                        val created = kotlinx.coroutines.CompletableDeferred<InitFlightOutcome>()
                        inFlightInit[server.serverId] = created
                        Quad(null, created, false, generations[server.serverId] ?: 0L)
                    }
                }
            }
            if (existingFlight != null) {
                when (val awaited = existingFlight.await()) {
                    is InitFlightOutcome.Done -> return awaited.outcome
                    InitFlightOutcome.LeaderCancelled -> continue
                }
            }
            if (recentFailure) {
                return Outcome.Failure(KiraError.ProviderUnavailable("MCP server initialization recently failed; backing off briefly"))
            }
            val flight = ownFlight!!
            val result: Outcome<JsonObject> = try {
                val params = buildJsonObject {
                    put("protocolVersion", PROTOCOL_VERSION)
                    put("capabilities", buildJsonObject {})
                    put("clientInfo", buildJsonObject {
                        put("name", CLIENT_NAME)
                        put("version", CLIENT_VERSION)
                    })
                }
                var pendingSessionId: String? = null
                when (
                    val res = rpc(
                        server = server,
                        method = "initialize",
                        params = params,
                        allowReinit = false,
                        requestTimeoutMs = INIT_TIMEOUT_MS,
                        expectedGen = startGen,
                        onSessionId = { pendingSessionId = it },
                    )
                ) {
                    is Outcome.Failure -> {
                        if (res.error is KiraError.ProviderUnavailable || res.error is KiraError.Network) {
                            val until = kotlin.time.TimeSource.Monotonic.markNow() +
                                kotlin.time.Duration.parse("${INIT_FAIL_COOLDOWN_MS}ms")
                            lock.withLock {
                                if ((generations[server.serverId] ?: 0L) == startGen) {
                                    initFailedUntil[server.serverId] = until
                                }
                            }
                        }
                        res
                    }
                    is Outcome.Success -> {
                        val obj = res.value as? JsonObject ?: JsonObject(emptyMap())
                        val serverVersion = (obj["protocolVersion"] as? JsonPrimitive)?.contentOrNull
                        if (serverVersion != null && serverVersion !in SUPPORTED_PROTOCOL_VERSIONS) {
                            Outcome.Failure(KiraError.InvalidRequest("unsupported MCP protocolVersion: $serverVersion"))
                        } else {
                            val negotiated = serverVersion ?: PROTOCOL_VERSION
                            val stillCurrent = lock.withLock {
                                if ((generations[server.serverId] ?: 0L) == startGen) {
                                    pendingSessionId?.let { sessions[server.serverId] = it }
                                    negotiatedVersions[server.serverId] = negotiated
                                    initFailedUntil.remove(server.serverId)
                                    true
                                } else {
                                    false
                                }
                            }
                            if (stillCurrent) {
                                // MCP lifecycle requires sending `notifications/initialized` once initialize succeeds (Issue #27).
                                sendNotification(server, "notifications/initialized", JsonObject(emptyMap()))
                            }
                            Outcome.Success(obj)
                        }
                    }
                }
            } catch (e: CancellationException) {
                lock.withLock {
                    if (inFlightInit[server.serverId] === flight) inFlightInit.remove(server.serverId)
                }
                flight.complete(InitFlightOutcome.LeaderCancelled)
                throw e
            } catch (t: Throwable) {
                Outcome.Failure(t.toKiraError())
            }
            lock.withLock {
                if (inFlightInit[server.serverId] === flight) inFlightInit.remove(server.serverId)
            }
            flight.complete(InitFlightOutcome.Done(result))
            return result
        }
    }

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    override suspend fun listTools(server: McpServerEndpoint): Outcome<List<McpToolSpec>> {
        if (server.transport == McpTransportKind.STDIO) {
            return stdioFallback?.listTools(server)
                ?: Outcome.Failure(KiraError.Policy("stdio MCP transport is only available on desktop"))
        }
        ensureInitialized(server)?.let { return it }
        val allTools = mutableListOf<McpToolSpec>()
        var cursor: String? = null
        val seenCursors = mutableSetOf<String>()
        for (page in 0 until MAX_LIST_PAGES) {
            val params = if (cursor == null) JsonObject(emptyMap()) else buildJsonObject { put("cursor", cursor) }
            when (val res = rpc(server, "tools/list", params, allowReinit = page == 0)) {
                is Outcome.Failure -> return res
                is Outcome.Success -> {
                    val obj = res.value as? JsonObject ?: break
                    allTools += McpResults.tools(obj)
                    val next = McpResults.nextCursor(obj)
                    if (next == null || !seenCursors.add(next)) break
                    cursor = next
                }
            }
        }
        return Outcome.Success(allTools)
    }

    override suspend fun callTool(server: McpServerEndpoint, toolName: String, arguments: JsonObject): Outcome<McpCallResult> {
        if (server.transport == McpTransportKind.STDIO) {
            return stdioFallback?.callTool(server, toolName, arguments)
                ?: Outcome.Failure(KiraError.Policy("stdio MCP transport is only available on desktop"))
        }
        ensureInitialized(server)?.let { return it }
        val params = buildJsonObject {
            put("name", toolName)
            put("arguments", arguments)
        }
        return when (val res = rpc(server, "tools/call", params, allowReinit = true)) {
            is Outcome.Failure -> res
            is Outcome.Success -> {
                Outcome.Success(McpResults.callResult(res.value as? JsonObject))
            }
        }
    }

    override suspend fun callExtension(server: McpServerEndpoint, method: String, params: JsonObject): Outcome<JsonElement> {
        if (server.transport == McpTransportKind.STDIO) {
            return stdioFallback?.callExtension(server, method, params)
                ?: Outcome.Failure(KiraError.Policy("stdio MCP transport is only available on desktop"))
        }
        ensureInitialized(server)?.let { return it }
        return rpc(server, method, params, allowReinit = true)
    }

    override suspend fun callStateless(
        server: McpServerEndpoint,
        method: String,
        params: JsonObject,
        name: String?,
        extensions: Set<String>,
    ): Outcome<JsonElement> {
        if (server.transport == McpTransportKind.STDIO) {
            return Outcome.Failure(KiraError.Policy("stateless MCP requests need the HTTP transport"))
        }
        return rpc(server, method, params, allowReinit = false, stateless = StatelessForm(name, extensions))
    }

    /**
     * MCP lifecycle: a session must be initialized before any other request (#54). Runs `initialize` once per
     * server the first time it is used; a later 404 (expired session) re-initializes inside [rpc].
     * Returns the failure to hand back to the caller, or null when the server is ready.
     */
    private suspend fun ensureInitialized(server: McpServerEndpoint): Outcome.Failure? {
        if (lock.withLock { server.serverId in negotiatedVersions }) return null
        return initialize(server) as? Outcome.Failure
    }

    private suspend fun readSecretToken(server: McpServerEndpoint): String? {
        val raw = server.secretRef?.let { secrets.get(it) } ?: return null
        return try {
            raw.decodeToString()
        } finally {
            raw.fill(0)
        }
    }

    private suspend fun sendNotification(server: McpServerEndpoint, method: String, params: JsonObject) {
        val origin = Origin.parse(server.endpoint) ?: return
        val token = readSecretToken(server)
        val sessionId = lock.withLock { sessions[server.serverId] }
        val protocolVersion = lock.withLock { negotiatedVersions[server.serverId] } ?: PROTOCOL_VERSION
        val payload = buildJsonObject {
            put("jsonrpc", "2.0")
            put("method", method)
            put("params", params)
        }.toString()
        val hasAuthHeader = token != null && server.authKind != McpAuthKind.NONE
        runCatching {
            clientFor(origin).preparePost(server.endpoint) {
                timeout {
                    requestTimeoutMillis = NOTIFY_TIMEOUT_MS
                    socketTimeoutMillis = NOTIFY_TIMEOUT_MS
                }
                contentType(ContentType.Application.Json)
                header(HttpHeaders.Accept, "application/json, text/event-stream")
                header("MCP-Protocol-Version", protocolVersion)
                if (sessionId != null) header("Mcp-Session-Id", sessionId)
                if (hasAuthHeader) {
                    header(HttpHeaders.Authorization, "Bearer $token")
                }
                server.extraHeaders.forEach { (k, v) ->
                    if (k.equals(HttpHeaders.Origin, ignoreCase = true)) return@forEach
                    if (hasAuthHeader && k.equals(HttpHeaders.Authorization, ignoreCase = true)) return@forEach
                    header(k, v)
                }
                setBody(payload)
            }.execute { /* best-effort 202/204 notification acknowledgement */ }
        }
    }

    /** The per-request (`2026-07-28`) form of one request: no session, metadata in `_meta` and headers (#59). */
    private class StatelessForm(val name: String?, val extensions: Set<String>)

    private suspend fun rpc(
        server: McpServerEndpoint,
        method: String,
        params: JsonObject,
        allowReinit: Boolean,
        stateless: StatelessForm? = null,
        requestTimeoutMs: Long = RPC_TIMEOUT_MS,
        expectedGen: Long? = null,
        onSessionId: ((String) -> Unit)? = null,
    ): Outcome<JsonElement> {
        val origin = Origin.parse(server.endpoint)
            ?: return Outcome.Failure(KiraError.InvalidRequest("invalid MCP endpoint"))
        val token = readSecretToken(server)
        val reqId = lock.withLock { nextId++ }
        val genAtStart = expectedGen ?: lock.withLock { generations[server.serverId] ?: 0L }
        val isInitialize = method == "initialize"
        val sessionId = if (stateless != null || isInitialize) null else lock.withLock { sessions[server.serverId] }
        val protocolVersion = if (stateless != null) {
            STATELESS_PROTOCOL_VERSION
        } else {
            lock.withLock { negotiatedVersions[server.serverId] } ?: PROTOCOL_VERSION
        }
        val sentParams = if (stateless == null) params else statelessParams(params, stateless)
        val payload = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", reqId)
            put("method", method)
            put("params", sentParams)
        }.toString()

        val client = clientFor(origin)
        val hasAuthHeader = token != null && server.authKind != McpAuthKind.NONE
        return try {
            var needsReinit = false
            val outcome: Outcome<JsonElement> = client.preparePost(server.endpoint) {
                timeout {
                    requestTimeoutMillis = requestTimeoutMs
                    socketTimeoutMillis = requestTimeoutMs
                }
                contentType(ContentType.Application.Json)
                header(HttpHeaders.Accept, "application/json, text/event-stream")
                header("MCP-Protocol-Version", protocolVersion)
                if (sessionId != null) header("Mcp-Session-Id", sessionId)
                if (stateless != null) {
                    header("Mcp-Method", method)
                    stateless.name?.let { header("Mcp-Name", it) }
                }
                if (hasAuthHeader) {
                    header(HttpHeaders.Authorization, "Bearer $token")
                }
                server.extraHeaders.forEach { (k, v) ->
                    if (k.equals(HttpHeaders.Origin, ignoreCase = true)) return@forEach
                    if (hasAuthHeader && k.equals(HttpHeaders.Authorization, ignoreCase = true)) return@forEach
                    header(k, v)
                }
                setBody(payload)
            }.execute { response ->
                val responseSessionId = if (stateless == null) response.headers["Mcp-Session-Id"] else null
                val status = response.status.value
                if (status == 401 || status == 403) {
                    val wwwAuth = response.headers[HttpHeaders.WWWAuthenticate].orEmpty()
                    return@execute Outcome.Failure(KiraError.Auth("HTTP $status $wwwAuth".trim()))
                }
                if (status == 404 && allowReinit && sessionId != null) {
                    needsReinit = true
                    return@execute Outcome.Failure(KiraError.Network("session expired"))
                }
                if (status !in 200..299) {
                    val errText = runCatching {
                        when (val read = readBoundedBody(response, 16_384L)) {
                            is Outcome.Success -> read.value.decodeToString().trim().take(500)
                            is Outcome.Failure -> ""
                        }
                    }.getOrDefault("")
                    val detail = if (errText.isNotEmpty()) "MCP HTTP $status: $errText" else "MCP HTTP $status"
                    return@execute if (status == 400 || status == 422) {
                        Outcome.Failure(KiraError.InvalidRequest(detail))
                    } else {
                        Outcome.Failure(KiraError.ProviderUnavailable(detail))
                    }
                }
                val ct = response.headers[HttpHeaders.ContentType].orEmpty()
                val bodyJson: JsonObject? = if (ct.contains("text/event-stream", ignoreCase = true)) {
                    when (val sse = readSseJsonRpc(response, reqId, maxResponseBytes)) {
                        is Outcome.Failure -> return@execute sse
                        is Outcome.Success -> sse.value
                    }
                } else {
                    val rawBytes = when (val read = readBoundedBody(response, maxResponseBytes)) {
                        is Outcome.Failure -> return@execute read
                        is Outcome.Success -> read.value
                    }
                    runCatching { json.parseToJsonElement(rawBytes.decodeToString()) as? JsonObject }.getOrNull()
                }
                if (bodyJson == null) {
                    return@execute Outcome.Failure(KiraError.Unknown("invalid JSON-RPC response"))
                }
                val rpcError = bodyJson["error"] as? JsonObject
                if (rpcError != null) {
                    val msg = (rpcError["message"] as? JsonPrimitive)?.contentOrNull ?: "JSON-RPC error"
                    val code = (rpcError["code"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                    val dataSnippet = rpcError["data"]?.toString()?.trim()?.takeIf { it.isNotEmpty() && it != "null" }?.take(600)
                    val fullDetail = buildString {
                        append("MCP error ")
                        append(code)
                        append(": ")
                        append(msg)
                        if (dataSnippet != null) {
                            append(" — ")
                            append(dataSnippet)
                        }
                    }
                    val codeInt = code.toIntOrNull()
                    return@execute if (codeInt == -32602 || codeInt == -32600 || codeInt == -32601) {
                        Outcome.Failure(KiraError.InvalidRequest(fullDetail))
                    } else {
                        Outcome.Failure(KiraError.ProviderUnavailable(fullDetail))
                    }
                }
                if (responseSessionId != null) {
                    if (onSessionId != null) {
                        onSessionId(responseSessionId)
                    } else {
                        lock.withLock {
                            if ((generations[server.serverId] ?: 0L) == genAtStart) {
                                sessions[server.serverId] = responseSessionId
                            }
                        }
                    }
                }
                Outcome.Success(bodyJson["result"] ?: JsonObject(emptyMap()))
            }
            if (needsReinit) {
                lock.withLock {
                    if (sessions[server.serverId] == sessionId) {
                        sessions.remove(server.serverId)
                    }
                }
                val reinit = initialize(server)
                if (reinit is Outcome.Failure) {
                    lock.withLock {
                        if (sessions[server.serverId] == null) {
                            negotiatedVersions.remove(server.serverId)
                        }
                    }
                    return reinit
                }
                return rpc(server, method, params, allowReinit = false)
            }
            outcome
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Outcome.Failure(t.toKiraError())
        }
    }

    private fun statelessParams(params: JsonObject, form: StatelessForm): JsonObject = JsonObject(
        params + (
            "_meta" to buildJsonObject {
                (params["_meta"] as? JsonObject)?.forEach { (k, v) -> put(k, v) }
                put("io.modelcontextprotocol/protocolVersion", STATELESS_PROTOCOL_VERSION)
                put("io.modelcontextprotocol/clientCapabilities", buildJsonObject {
                    put("extensions", buildJsonObject { form.extensions.forEach { put(it, buildJsonObject {}) } })
                })
                put("io.modelcontextprotocol/clientInfo", buildJsonObject {
                    put("name", CLIENT_NAME)
                    put("version", CLIENT_VERSION)
                })
            }
            ),
    )

    private suspend fun readBoundedBody(response: HttpResponse, maxBytes: Long): Outcome<ByteArray> {
        val channel = response.bodyAsChannel()
        val buf = ByteArray(8 * 1024)
        val out = Buffer()
        while (true) {
            val n = channel.readAvailable(buf, 0, buf.size)
            if (n == -1) break
            if (out.size + n > maxBytes) {
                channel.cancel(null)
                return Outcome.Failure(KiraError.Policy("MCP response exceeded $maxBytes byte limit"))
            }
            out.write(buf, 0, n)
        }
        return Outcome.Success(out.readByteArray())
    }

    private suspend fun readSseJsonRpc(
        response: HttpResponse,
        expectedId: Long,
        maxBytes: Long,
    ): Outcome<JsonObject?> {
        val channel = response.bodyAsChannel()
        val buf = ByteArray(8 * 1024)
        val lineBuf = Buffer()
        var totalBytes = 0L
        var fallback: JsonObject? = null
        val dataLines = mutableListOf<String>()

        fun flushEvent(): JsonObject? {
            if (dataLines.isEmpty()) return null
            val raw = dataLines.joinToString("\n").trim()
            dataLines.clear()
            val obj = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
            if (obj.containsKey("result") || obj.containsKey("error")) {
                val idVal = (obj["id"] as? JsonPrimitive)?.longOrNull
                if (idVal == expectedId) {
                    return obj
                } else {
                    fallback = obj
                }
            }
            return null
        }

        fun processLine(rawLine: String): JsonObject? {
            val line = rawLine.trimEnd('\r')
            return when {
                line.isEmpty() -> flushEvent()
                line.startsWith("data:") -> {
                    val value = line.removePrefix("data:")
                    dataLines += if (value.startsWith(" ")) value.substring(1) else value
                    null
                }
                else -> null
            }
        }

        while (true) {
            val remaining = maxBytes - totalBytes
            val toRead = minOf(buf.size.toLong(), remaining + 1L).toInt().coerceAtLeast(1)
            val n = channel.readAvailable(buf, 0, toRead)
            if (n == -1) break
            var start = 0
            for (i in 0 until n) {
                totalBytes++
                if (totalBytes > maxBytes) {
                    channel.cancel(null)
                    return Outcome.Failure(KiraError.Policy("MCP response exceeded $maxBytes byte limit"))
                }
                if (buf[i] == '\n'.code.toByte()) {
                    if (i > start) {
                        lineBuf.write(buf, startIndex = start, endIndex = i)
                    }
                    val lineStr = lineBuf.readByteArray().decodeToString()
                    val matched = processLine(lineStr)
                    if (matched != null) {
                        channel.cancel(null)
                        return Outcome.Success(matched)
                    }
                    start = i + 1
                }
            }
            if (start < n) {
                lineBuf.write(buf, startIndex = start, endIndex = n)
            }
        }
        if (lineBuf.size > 0L) {
            val matched = processLine(lineBuf.readByteArray().decodeToString())
            if (matched != null) return Outcome.Success(matched)
        }
        val finalMatched = flushEvent()
        return Outcome.Success(finalMatched ?: fallback)
    }

    companion object {
        /**
         * The revision proposed in `initialize`: the latest ADR-018 names. A server that supports only an older one
         * answers with it, and that negotiated revision is sent on every later request (Issue #123).
         */
        const val PROTOCOL_VERSION: String = "2025-11-25"

        /** The per-request protocol version, used only by [callStateless] (#59). */
        const val STATELESS_PROTOCOL_VERSION: String = "2026-07-28"
        const val EVENTS_EXTENSION: String = "io.modelcontextprotocol/events"
        internal const val CLIENT_NAME = "kira-bot"
        internal const val CLIENT_VERSION = "1.0.0"
        /** The session revisions ADR-018 selects for R1. */
        val SUPPORTED_PROTOCOL_VERSIONS: Set<String> = setOf("2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05")
        const val MAX_RESPONSE_BYTES: Long = 512L * 1024L
        const val MAX_LIST_PAGES: Int = 20
        private const val INIT_FAIL_COOLDOWN_MS: Long = 2_000L
        private const val INIT_TIMEOUT_MS: Long = 30_000L
        private const val NOTIFY_TIMEOUT_MS: Long = 5_000L
        private const val RPC_TIMEOUT_MS: Long = 90_000L
    }
}
