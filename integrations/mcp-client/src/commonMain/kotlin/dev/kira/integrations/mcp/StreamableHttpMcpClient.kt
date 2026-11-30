package dev.kira.integrations.mcp

import dev.kira.core.common.SimpleLock
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.net.EgressBroker
import dev.kira.core.net.EgressPurpose
import dev.kira.core.net.Origin
import dev.kira.core.net.toKiraError
import dev.kira.core.secrets.SecretStore
import dev.kira.domain.mcp.McpAuthKind
import dev.kira.domain.mcp.McpCallResult
import dev.kira.domain.mcp.McpClientPort
import dev.kira.domain.mcp.McpServerEndpoint
import dev.kira.domain.mcp.McpToolSpec
import dev.kira.domain.mcp.McpTransportKind
import io.ktor.client.HttpClient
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.io.Buffer
import kotlinx.io.readByteArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * MCP Streamable HTTP (`2025-06-18`) client routed strictly through [EgressBroker] (T-R1-MCP-01, ADR-018, Issue #27).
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
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val lock = SimpleLock()
    private val sessions = mutableMapOf<String, String>()
    private val negotiatedVersions = mutableMapOf<String, String>()
    private var nextId = 1L
    private val initMutex = Mutex()

    private fun clientFor(origin: Origin): HttpClient = broker.client(purpose, origin)

    override suspend fun initialize(server: McpServerEndpoint): Outcome<JsonObject> {
        if (server.transport == McpTransportKind.STDIO) {
            return stdioFallback?.initialize(server)
                ?: Outcome.Failure(KiraError.Policy("stdio MCP transport is only available on desktop"))
        }
        val params = buildJsonObject {
            put("protocolVersion", PROTOCOL_VERSION)
            put("capabilities", buildJsonObject {})
            put("clientInfo", buildJsonObject {
                put("name", CLIENT_NAME)
                put("version", CLIENT_VERSION)
            })
        }
        return when (val res = rpc(server, "initialize", params, allowReinit = false)) {
            is Outcome.Failure -> res
            is Outcome.Success -> {
                val obj = res.value as? JsonObject ?: JsonObject(emptyMap())
                val serverVersion = obj["protocolVersion"]?.jsonPrimitive?.contentOrNull
                if (serverVersion != null && serverVersion !in SUPPORTED_PROTOCOL_VERSIONS) {
                    return Outcome.Failure(KiraError.InvalidRequest("unsupported MCP protocolVersion: $serverVersion"))
                }
                val negotiated = serverVersion ?: PROTOCOL_VERSION
                lock.withLock { negotiatedVersions[server.serverId] = negotiated }
                // MCP lifecycle requires sending `notifications/initialized` once initialize succeeds (Issue #27).
                sendNotification(server, "notifications/initialized", JsonObject(emptyMap()))
                Outcome.Success(obj)
            }
        }
    }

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
                    obj["tools"]?.jsonArray.orEmpty().forEach { el ->
                        val t = el as? JsonObject ?: return@forEach
                        val name = t["name"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                        allTools += McpToolSpec(
                            name = name,
                            description = t["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                            inputSchema = (t["inputSchema"] as? JsonObject) ?: JsonObject(emptyMap()),
                            annotations = (t["annotations"] as? JsonObject) ?: JsonObject(emptyMap()),
                        )
                    }
                    val next = obj["nextCursor"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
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
                val obj = res.value as? JsonObject ?: return Outcome.Success(McpCallResult(""))
                val isError = obj["isError"]?.jsonPrimitive?.booleanOrNull == true
                val structured = (obj["structuredContent"] as? JsonObject) ?: JsonObject(emptyMap())
                val parts = obj["content"]?.jsonArray.orEmpty().mapNotNull { el ->
                    val item = el as? JsonObject ?: return@mapNotNull null
                    when (item["type"]?.jsonPrimitive?.contentOrNull) {
                        "text", null -> item["text"]?.jsonPrimitive?.contentOrNull
                        "image" -> {
                            val mime = item["mimeType"]?.jsonPrimitive?.contentOrNull ?: "image/*"
                            val bytes = item["data"]?.jsonPrimitive?.contentOrNull?.length ?: 0
                            "[image content: $mime, $bytes base64 chars]"
                        }
                        "audio" -> {
                            val mime = item["mimeType"]?.jsonPrimitive?.contentOrNull ?: "audio/*"
                            "[audio content: $mime]"
                        }
                        "resource" -> {
                            val r = item["resource"] as? JsonObject
                            val uri = r?.get("uri")?.jsonPrimitive?.contentOrNull ?: "resource"
                            val txt = r?.get("text")?.jsonPrimitive?.contentOrNull
                            if (!txt.isNullOrBlank()) "[$uri]\n$txt" else "[resource: $uri]"
                        }
                        "resource_link" -> {
                            val uri = item["uri"]?.jsonPrimitive?.contentOrNull ?: ""
                            val name = item["name"]?.jsonPrimitive?.contentOrNull ?: uri
                            "[resource_link: $name ($uri)]"
                        }
                        else -> item["text"]?.jsonPrimitive?.contentOrNull ?: item.toString()
                    }
                }
                val contentText = parts.joinToString("\n").ifBlank {
                    if (structured.isNotEmpty()) structured.toString() else ""
                }
                Outcome.Success(McpCallResult(text = contentText, structured = structured, isError = isError))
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
        return initMutex.withLock {
            if (lock.withLock { server.serverId in negotiatedVersions }) {
                null
            } else {
                initialize(server) as? Outcome.Failure
            }
        }
    }

    private suspend fun sendNotification(server: McpServerEndpoint, method: String, params: JsonObject) {
        val origin = Origin.parse(server.endpoint) ?: return
        val token = server.secretRef?.let { secrets.get(it)?.decodeToString() }
        val sessionId = lock.withLock { sessions[server.serverId] }
        val protocolVersion = lock.withLock { negotiatedVersions[server.serverId] } ?: PROTOCOL_VERSION
        val payload = buildJsonObject {
            put("jsonrpc", "2.0")
            put("method", method)
            put("params", params)
        }.toString()
        runCatching {
            clientFor(origin).preparePost(server.endpoint) {
                contentType(ContentType.Application.Json)
                header(HttpHeaders.Accept, "application/json, text/event-stream")
                header("MCP-Protocol-Version", protocolVersion)
                if (sessionId != null) header("Mcp-Session-Id", sessionId)
                if (token != null && server.authKind != McpAuthKind.NONE) {
                    header(HttpHeaders.Authorization, "Bearer $token")
                }
                server.extraHeaders.forEach { (k, v) -> header(k, v) }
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
    ): Outcome<JsonElement> {
        val origin = Origin.parse(server.endpoint)
            ?: return Outcome.Failure(KiraError.InvalidRequest("invalid MCP endpoint"))
        val token = server.secretRef?.let { secrets.get(it)?.decodeToString() }
        val reqId = lock.withLock { nextId++ }
        val sessionId = if (stateless != null) null else lock.withLock { sessions[server.serverId] }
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
        return try {
            var needsReinit = false
            val outcome: Outcome<JsonElement> = client.preparePost(server.endpoint) {
                contentType(ContentType.Application.Json)
                header(HttpHeaders.Accept, "application/json, text/event-stream")
                header("MCP-Protocol-Version", protocolVersion)
                if (sessionId != null) header("Mcp-Session-Id", sessionId)
                if (stateless != null) {
                    header("Mcp-Method", method)
                    stateless.name?.let { header("Mcp-Name", it) }
                }
                if (token != null && server.authKind != McpAuthKind.NONE) {
                    header(HttpHeaders.Authorization, "Bearer $token")
                }
                server.extraHeaders.forEach { (k, v) -> header(k, v) }
                setBody(payload)
            }.execute { response ->
                if (stateless == null) {
                    response.headers["Mcp-Session-Id"]?.let { newSid ->
                        lock.withLock { sessions[server.serverId] = newSid }
                    }
                }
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
                    return@execute Outcome.Failure(KiraError.ProviderUnavailable("MCP HTTP $status"))
                }
                val rawBytes = when (val read = readBoundedBody(response, maxResponseBytes)) {
                    is Outcome.Failure -> return@execute read
                    is Outcome.Success -> read.value
                }
                val bodyText = rawBytes.decodeToString()
                val ct = response.headers[HttpHeaders.ContentType].orEmpty()
                val bodyJson: JsonObject? = if (ct.contains("text/event-stream", ignoreCase = true)) {
                    parseLastJsonRpcFromSse(bodyText)
                } else {
                    runCatching { json.parseToJsonElement(bodyText).jsonObject }.getOrNull()
                }
                if (bodyJson == null) {
                    return@execute Outcome.Failure(KiraError.Unknown("invalid JSON-RPC response"))
                }
                val rpcError = bodyJson["error"] as? JsonObject
                if (rpcError != null) {
                    val msg = rpcError["message"]?.jsonPrimitive?.contentOrNull ?: "JSON-RPC error"
                    val code = rpcError["code"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    return@execute Outcome.Failure(KiraError.ProviderUnavailable("MCP error $code: $msg"))
                }
                Outcome.Success(bodyJson["result"] ?: JsonObject(emptyMap()))
            }
            if (needsReinit) {
                lock.withLock { sessions.remove(server.serverId) }
                val reinit = initialize(server)
                if (reinit is Outcome.Failure) return reinit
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
                return Outcome.Failure(KiraError.Policy("MCP response exceeded $maxBytes byte limit"))
            }
            out.write(buf, 0, n)
        }
        return Outcome.Success(out.readByteArray())
    }

    private fun parseLastJsonRpcFromSse(sseText: String): JsonObject? {
        var last: JsonObject? = null
        val dataLines = mutableListOf<String>()
        fun flush() {
            if (dataLines.isEmpty()) return
            val raw = dataLines.joinToString("\n").trim()
            dataLines.clear()
            val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return
            if (obj.containsKey("result") || obj.containsKey("error")) last = obj
        }
        for (rawLine in sseText.lines()) {
            val line = rawLine.trimEnd('\r')
            if (line.isEmpty()) {
                flush()
            } else if (line.startsWith("data:")) {
                dataLines += line.removePrefix("data:").trimStart()
            }
        }
        flush()
        return last
    }

    companion object {
        const val PROTOCOL_VERSION: String = "2025-06-18"

        /** The per-request protocol version, used only by [callStateless] (#59). */
        const val STATELESS_PROTOCOL_VERSION: String = "2026-07-28"
        const val EVENTS_EXTENSION: String = "io.modelcontextprotocol/events"
        private const val CLIENT_NAME = "kira-bot"
        private const val CLIENT_VERSION = "1.0.0"
        val SUPPORTED_PROTOCOL_VERSIONS: Set<String> = setOf("2025-06-18", "2025-03-26", "2024-11-05")
        const val MAX_RESPONSE_BYTES: Long = 512L * 1024L
        const val MAX_LIST_PAGES: Int = 20
    }
}
