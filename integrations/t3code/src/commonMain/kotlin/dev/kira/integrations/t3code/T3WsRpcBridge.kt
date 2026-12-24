package dev.kira.integrations.t3code

import dev.kira.core.common.SimpleLock
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.net.EgressBroker
import dev.kira.core.net.EgressPurpose
import dev.kira.core.net.Origin
import dev.kira.core.net.toKiraError
import dev.kira.core.secrets.SecretStore
import dev.kira.domain.t3.T3MachineTarget
import dev.kira.domain.t3.T3RuntimeApprovalDto
import dev.kira.domain.t3.T3ThreadDiffDto
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.Url
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Direct T3 Code WebSocket Effect-RPC bridge (Phase 2C).
 *
 * Opens a short-lived authenticated WebSocket to `<origin>/ws` strictly through [EgressBroker]
 * (`EgressPurpose.T3`), speaking T3 Code's Effect RPC JSON wire format (`_tag: "Request"` ->
 * `_tag: "Exit"`) for capabilities that are not exposed over `/mcp`:
 * - `orchestration.getFullThreadDiff`
 * - `orchestration.getThreadProjection` (pending runtime approvals / permission requests)
 * - `orchestration.dispatchCommand` (`runtime-request.respond`)
 */
class T3WsRpcBridge(
    private val broker: EgressBroker,
    private val secrets: SecretStore,
    private val timeoutMillis: Long = DEFAULT_TIMEOUT_MS,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val seqLock = SimpleLock()
    private var nextSeq: Long = 1L

    private fun allocateSeq(): Long = seqLock.withLock { nextSeq++ }

    suspend fun getThreadDiff(
        target: T3MachineTarget,
        threadId: String,
        toTurnCount: Int? = null,
    ): Outcome<T3ThreadDiffDto> {
        val payload = buildJsonObject {
            put("threadId", threadId)
            put("toTurnCount", toTurnCount ?: DEFAULT_MAX_TURNS)
        }
        return when (val res = rpcCall(target, "orchestration.getFullThreadDiff", payload)) {
            is Outcome.Failure -> res
            is Outcome.Success -> {
                val obj = res.value as? JsonObject
                    ?: return Outcome.Failure(KiraError.Unknown("unexpected diff RPC payload"))
                val diff = obj["diff"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val turns = obj["toTurnCount"]?.jsonPrimitive?.intOrNull
                    ?: obj["turnCount"]?.jsonPrimitive?.intOrNull
                    ?: toTurnCount
                    ?: 0
                Outcome.Success(T3ThreadDiffDto(threadId = threadId, diff = diff, turnCount = turns))
            }
        }
    }

    suspend fun listRuntimeApprovals(
        target: T3MachineTarget,
        threadId: String,
    ): Outcome<List<T3RuntimeApprovalDto>> {
        val payload = buildJsonObject { put("threadId", threadId) }
        return when (val res = rpcCall(target, "orchestration.getThreadProjection", payload)) {
            is Outcome.Failure -> res
            is Outcome.Success -> {
                val obj = res.value as? JsonObject
                    ?: return Outcome.Failure(KiraError.Unknown("unexpected thread projection RPC payload"))
                Outcome.Success(parseRuntimeRequests(threadId, obj))
            }
        }
    }

    suspend fun respondRuntimeApproval(
        target: T3MachineTarget,
        threadId: String,
        requestId: String,
        decision: String,
        feedback: String? = null,
    ): Outcome<Unit> {
        val cmdId = "kira-rt-${allocateSeq()}"
        val payload = buildJsonObject {
            put(
                "command",
                buildJsonObject {
                    put("type", "runtime-request.respond")
                    put("commandId", cmdId)
                    put("threadId", threadId)
                    put("requestId", requestId)
                    put("decision", decision)
                    if (!feedback.isNullOrBlank()) put("feedback", feedback)
                },
            )
        }
        return when (val res = rpcCall(target, "orchestration.dispatchCommand", payload)) {
            is Outcome.Failure -> res
            is Outcome.Success -> Outcome.Success(Unit)
        }
    }

    private suspend fun rpcCall(
        target: T3MachineTarget,
        tag: String,
        payload: JsonObject,
    ): Outcome<JsonElement> {
        val wsUrl = wsUrlFor(target.endpointUrl)
            ?: return Outcome.Failure(KiraError.InvalidRequest("invalid T3 endpoint URL for WS RPC"))
        val origin = Origin.parse(target.endpointUrl)
            ?: return Outcome.Failure(KiraError.InvalidRequest("invalid T3 origin"))
        val tokenBytes = secrets.get(target.secretRef)
        val token = try {
            tokenBytes?.decodeToString()?.takeIf { it.isNotBlank() }
        } finally {
            tokenBytes?.fill(0)
        }
        val reqId = "kira-rpc-${allocateSeq()}"
        val frameText = encodeRpcRequest(reqId, tag, payload)

        return try {
            withTimeout(timeoutMillis) {
                var result: Outcome<JsonElement>? = null
                broker.client(EgressPurpose.T3, origin).webSocket(
                    urlString = wsUrl,
                    request = {
                        if (token != null) header(HttpHeaders.Authorization, "Bearer $token")
                        header("T3-Mode-Limit", target.modeLimit.headerValue)
                    },
                ) {
                    send(Frame.Text(frameText))
                    for (frame in incoming) {
                        if (frame !is Frame.Text) continue
                        val parsed = parseRpcExit(reqId, frame.readText(), json) ?: continue
                        result = parsed
                        break
                    }
                }
                result ?: Outcome.Failure(KiraError.ProviderUnavailable("T3 WS RPC closed before replying to $tag"))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Outcome.Failure(t.toKiraError())
        }
    }

    companion object {
        private const val DEFAULT_TIMEOUT_MS = 15_000L
        private const val DEFAULT_MAX_TURNS = 200

        /** Derives `<ws|wss>://<host[:port]>/ws` from a T3 MCP endpoint URL (e.g. `https://host/mcp`). */
        internal fun wsUrlFor(endpointUrl: String): String? {
            val trimmed = endpointUrl.trim()
            val parsed = runCatching { Url(trimmed) }.getOrNull() ?: return null
            val scheme = when (parsed.protocol.name.lowercase()) {
                "https", "wss" -> "wss://"
                "http", "ws" -> "ws://"
                else -> return null
            }
            val host = parsed.host.takeIf { it.isNotBlank() } ?: return null
            val formattedHost = if (':' in host && !host.startsWith("[")) "[$host]" else host
            val defaultPort = if (scheme == "wss://") 443 else 80
            val portPart = if (parsed.specifiedPort != 0 && parsed.port != defaultPort) ":${parsed.port}" else ""
            val cleanPath = parsed.encodedPath.trimEnd('/')
            val withoutMcp = if (cleanPath.endsWith("/mcp", ignoreCase = true)) {
                cleanPath.dropLast(4).trimEnd('/')
            } else {
                cleanPath
            }
            val wsPath = if (withoutMcp.endsWith("/ws", ignoreCase = true)) withoutMcp else "$withoutMcp/ws"
            return "$scheme$formattedHost$portPart$wsPath"
        }

        internal fun encodeRpcRequest(requestId: String, tag: String, payload: JsonObject): String =
            buildJsonObject {
                put("_tag", "Request")
                put("id", requestId)
                put("tag", tag)
                put("payload", payload)
                put("headers", JsonArray(emptyList()))
            }.toString()

        /** Parses an Effect RPC `Exit` frame matching [requestId]; returns null for unrelated stream/ping frames. */
        internal fun parseRpcExit(
            requestId: String,
            rawText: String,
            json: Json = Json { ignoreUnknownKeys = true },
        ): Outcome<JsonElement>? {
            val parsed = runCatching { json.parseToJsonElement(rawText) }.getOrNull() ?: return null
            val candidates: List<JsonObject> = when (parsed) {
                is JsonObject -> listOf(parsed)
                is JsonArray -> parsed.mapNotNull { it as? JsonObject }
                else -> return null
            }
            for (root in candidates) {
                if (root["_tag"]?.jsonPrimitive?.contentOrNull != "Exit") continue
                val respId = root["requestId"]?.jsonPrimitive?.contentOrNull ?: root["id"]?.jsonPrimitive?.contentOrNull
                if (respId != requestId) continue
                val exit = root["exit"] as? JsonObject ?: return Outcome.Failure(KiraError.Unknown("missing exit payload"))
                return when (exit["_tag"]?.jsonPrimitive?.contentOrNull) {
                    "Success" -> Outcome.Success(exit["value"] ?: JsonObject(emptyMap()))
                    "Failure" -> {
                        val cause = exit["cause"]?.toString().orEmpty().take(300)
                        val lower = cause.lowercase()
                        val err = when {
                            "unauthorized" in lower || "forbidden" in lower -> KiraError.Auth(cause)
                            "denied" in lower || "policy" in lower -> KiraError.Policy(cause)
                            else -> KiraError.ProviderUnavailable(cause.ifBlank { "T3 WS RPC failure" })
                        }
                        Outcome.Failure(err)
                    }
                    else -> Outcome.Failure(KiraError.Unknown("unrecognized Effect RPC exit tag"))
                }
            }
            return null
        }

        internal fun parseRuntimeRequests(threadId: String, projection: JsonObject): List<T3RuntimeApprovalDto> {
            val container = (projection["thread"] as? JsonObject) ?: projection
            val raw = (container["runtimeRequests"] ?: projection["runtimeRequests"]) as? JsonArray ?: return emptyList()
            return raw.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val id = obj["requestId"]?.jsonPrimitive?.contentOrNull
                    ?: obj["id"]?.jsonPrimitive?.contentOrNull
                    ?: return@mapNotNull null
                val status = obj["status"]?.jsonPrimitive?.contentOrNull ?: "pending"
                if (status != "pending" && status != "open") return@mapNotNull null
                val kind = obj["kind"]?.jsonPrimitive?.contentOrNull
                    ?: obj["type"]?.jsonPrimitive?.contentOrNull
                    ?: "approval_request"
                val toolName = obj["toolName"]?.jsonPrimitive?.contentOrNull
                    ?: (obj["request"] as? JsonObject)?.get("toolName")?.jsonPrimitive?.contentOrNull
                val summary = obj["summary"]?.jsonPrimitive?.contentOrNull
                    ?: obj["message"]?.jsonPrimitive?.contentOrNull
                    ?: obj["detail"]?.jsonPrimitive?.contentOrNull
                    ?: (obj["request"] as? JsonObject)?.get("command")?.jsonPrimitive?.contentOrNull
                    ?: (obj["request"] as? JsonObject)?.get("reason")?.jsonPrimitive?.contentOrNull
                    ?: toolName
                    ?: kind
                T3RuntimeApprovalDto(
                    requestId = id,
                    threadId = threadId,
                    kind = kind,
                    toolName = toolName,
                    summary = summary,
                    status = status,
                )
            }
        }
    }
}
