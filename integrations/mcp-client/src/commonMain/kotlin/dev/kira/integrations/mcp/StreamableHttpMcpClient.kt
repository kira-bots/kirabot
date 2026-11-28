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
import dev.kira.domain.providers.parseSseEvents
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * MCP Streamable HTTP (`2025-06-18`) client routed strictly through [EgressBroker] (T-R1-MCP-01, ADR-018).
 * - Never sends a browser `Origin` header.
 * - Tracks `Mcp-Session-Id` per server and re-initializes transparently if a restarted server returns HTTP 404.
 * - Supports both `application/json` and `text/event-stream` JSON-RPC 2.0 responses.
 * - Exposes [callExtension] for raw JSON-RPC methods such as T3's `events/poll`.
 */
class StreamableHttpMcpClient(
    private val broker: EgressBroker,
    private val secrets: SecretStore,
    private val purpose: EgressPurpose = EgressPurpose.MCP,
    private val stdioFallback: McpClientPort? = null,
) : McpClientPort {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val lock = SimpleLock()
    private val sessions = mutableMapOf<String, String>()
    private val clients = mutableMapOf<Origin, HttpClient>()
    private var nextId = 1L

    private fun clientFor(origin: Origin): HttpClient = run {
        lock.withLock { clients[origin] }?.let { return@run it }
        val created = broker.client(purpose, origin)
        lock.withLock { clients.getOrPut(origin) { created } }
    }

    override suspend fun initialize(server: McpServerEndpoint): Outcome<JsonObject> {
        if (server.transport == McpTransportKind.STDIO) {
            return stdioFallback?.initialize(server)
                ?: Outcome.Failure(KiraError.Policy("stdio MCP transport is only available on desktop"))
        }
        val params = buildJsonObject {
            put("protocolVersion", PROTOCOL_VERSION)
            put("capabilities", buildJsonObject {})
            put("clientInfo", buildJsonObject {
                put("name", "kira-bot")
                put("version", "1.0.0")
            })
        }
        return when (val res = rpc(server, "initialize", params, allowReinit = false)) {
            is Outcome.Failure -> res
            is Outcome.Success -> Outcome.Success(res.value as? JsonObject ?: JsonObject(emptyMap()))
        }
    }

    override suspend fun listTools(server: McpServerEndpoint): Outcome<List<McpToolSpec>> {
        if (server.transport == McpTransportKind.STDIO) {
            return stdioFallback?.listTools(server)
                ?: Outcome.Failure(KiraError.Policy("stdio MCP transport is only available on desktop"))
        }
        return when (val res = rpc(server, "tools/list", JsonObject(emptyMap()), allowReinit = true)) {
            is Outcome.Failure -> res
            is Outcome.Success -> {
                val obj = res.value as? JsonObject ?: return Outcome.Success(emptyList())
                val tools = obj["tools"]?.jsonArray.orEmpty().mapNotNull { el ->
                    val t = el as? JsonObject ?: return@mapNotNull null
                    val name = t["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    McpToolSpec(
                        name = name,
                        description = t["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        inputSchema = (t["inputSchema"] as? JsonObject) ?: JsonObject(emptyMap()),
                        annotations = (t["annotations"] as? JsonObject) ?: JsonObject(emptyMap()),
                    )
                }
                Outcome.Success(tools)
            }
        }
    }

    override suspend fun callTool(server: McpServerEndpoint, toolName: String, arguments: JsonObject): Outcome<McpCallResult> {
        if (server.transport == McpTransportKind.STDIO) {
            return stdioFallback?.callTool(server, toolName, arguments)
                ?: Outcome.Failure(KiraError.Policy("stdio MCP transport is only available on desktop"))
        }
        val params = buildJsonObject {
            put("name", toolName)
            put("arguments", arguments)
        }
        return when (val res = rpc(server, "tools/call", params, allowReinit = true)) {
            is Outcome.Failure -> res
            is Outcome.Success -> {
                val obj = res.value as? JsonObject ?: return Outcome.Success(McpCallResult(""))
                val isError = obj["isError"]?.jsonPrimitive?.booleanOrNull == true
                val contentText = obj["content"]?.jsonArray.orEmpty()
                    .mapNotNull { (it as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull }
                    .joinToString("\n")
                val structured = (obj["structuredContent"] as? JsonObject) ?: JsonObject(emptyMap())
                Outcome.Success(McpCallResult(text = contentText, structured = structured, isError = isError))
            }
        }
    }

    override suspend fun callExtension(server: McpServerEndpoint, method: String, params: JsonObject): Outcome<JsonElement> {
        if (server.transport == McpTransportKind.STDIO) {
            return stdioFallback?.callExtension(server, method, params)
                ?: Outcome.Failure(KiraError.Policy("stdio MCP transport is only available on desktop"))
        }
        return rpc(server, method, params, allowReinit = true)
    }

    private suspend fun rpc(
        server: McpServerEndpoint,
        method: String,
        params: JsonObject,
        allowReinit: Boolean,
    ): Outcome<JsonElement> {
        val origin = Origin.parse(server.endpoint)
            ?: return Outcome.Failure(KiraError.InvalidRequest("invalid MCP endpoint"))
        val token = server.secretRef?.let { secrets.get(it)?.decodeToString() }
        val reqId = lock.withLock { nextId++ }
        val sessionId = lock.withLock { sessions[server.serverId] }
        val payload = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", reqId)
            put("method", method)
            put("params", params)
        }.toString()

        val client = clientFor(origin)
        return try {
            val response = client.post(server.endpoint) {
                contentType(ContentType.Application.Json)
                header(HttpHeaders.Accept, "application/json, text/event-stream")
                header("MCP-Protocol-Version", PROTOCOL_VERSION)
                if (sessionId != null) header("Mcp-Session-Id", sessionId)
                if (token != null && server.authKind != McpAuthKind.NONE) {
                    header(HttpHeaders.Authorization, "Bearer $token")
                }
                server.extraHeaders.forEach { (k, v) -> header(k, v) }
                setBody(payload)
            }
            response.headers["Mcp-Session-Id"]?.let { newSid ->
                lock.withLock { sessions[server.serverId] = newSid }
            }
            val status = response.status.value
            if (status == 401 || status == 403) {
                val wwwAuth = response.headers[HttpHeaders.WWWAuthenticate].orEmpty()
                return Outcome.Failure(KiraError.Auth("HTTP $status $wwwAuth".trim()))
            }
            if (status == 404 && allowReinit && sessionId != null) {
                lock.withLock { sessions.remove(server.serverId) }
                val reinit = initialize(server)
                if (reinit is Outcome.Failure) return reinit
                return rpc(server, method, params, allowReinit = false)
            }
            if (status !in 200..299) {
                return Outcome.Failure(KiraError.ProviderUnavailable("MCP HTTP $status"))
            }
            val ct = response.headers[HttpHeaders.ContentType].orEmpty()
            val bodyJson: JsonObject? = if (ct.contains("text/event-stream", ignoreCase = true)) {
                val events = response.bodyAsChannel().parseSseEvents().toList()
                events.mapNotNull { ev ->
                    runCatching { json.parseToJsonElement(ev.data).jsonObject }.getOrNull()
                }.lastOrNull { it.containsKey("result") || it.containsKey("error") }
            } else {
                runCatching { json.parseToJsonElement(response.bodyAsText()).jsonObject }.getOrNull()
            }
            if (bodyJson == null) {
                return Outcome.Failure(KiraError.Unknown("invalid JSON-RPC response"))
            }
            val rpcError = bodyJson["error"] as? JsonObject
            if (rpcError != null) {
                val msg = rpcError["message"]?.jsonPrimitive?.contentOrNull ?: "JSON-RPC error"
                val code = rpcError["code"]?.jsonPrimitive?.contentOrNull.orEmpty()
                return Outcome.Failure(KiraError.InvalidRequest("MCP error $code: $msg"))
            }
            Outcome.Success(bodyJson["result"] ?: JsonObject(emptyMap()))
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Outcome.Failure(t.toKiraError())
        }
    }

    companion object {
        const val PROTOCOL_VERSION: String = "2025-06-18"
    }
}
