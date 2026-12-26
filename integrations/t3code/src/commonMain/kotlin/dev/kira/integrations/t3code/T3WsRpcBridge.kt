package dev.kira.integrations.t3code

import dev.kira.core.common.SecureRandomSource
import dev.kira.core.common.SimpleLock
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.Origin
import dev.kira.core.net.toKiraError
import dev.kira.security.secrets.SecretStore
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
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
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

    internal fun nextCommandId(): String = "kira-rt-${randomHex(8)}-${allocateSeq()}"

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
                val diff = (obj["diff"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val turns = (obj["toTurnCount"] as? JsonPrimitive)?.intOrNull
                    ?: (obj["turnCount"] as? JsonPrimitive)?.intOrNull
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
        val cmdId = nextCommandId()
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
            withTimeoutOrNull(timeoutMillis) {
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
                        if (frame.data.size > MAX_WS_FRAME_BYTES) {
                            result = Outcome.Failure(
                                KiraError.Policy("T3 WS RPC frame exceeded $MAX_WS_FRAME_BYTES byte limit"),
                            )
                            break
                        }
                        val parsed = parseRpcExit(reqId, frame.readText(), json) ?: continue
                        result = parsed
                        break
                    }
                }
                result ?: Outcome.Failure(KiraError.ProviderUnavailable("T3 WS RPC closed before replying to $tag"))
            } ?: Outcome.Failure(KiraError.Network("T3 WS RPC timed out for $tag"))
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Outcome.Failure(t.toKiraError())
        }
    }

    companion object {
        private const val DEFAULT_TIMEOUT_MS = 15_000L
        private const val DEFAULT_MAX_TURNS = 200
        internal const val MAX_WS_FRAME_BYTES = 4 * 1024 * 1024

        private fun randomHex(byteLen: Int): String {
            val bytes = SecureRandomSource.random.nextBytes(byteLen)
            val hex = CharArray(bytes.size * 2)
            val digits = "0123456789abcdef"
            for (i in bytes.indices) {
                val v = bytes[i].toInt() and 0xFF
                hex[i * 2] = digits[v ushr 4]
                hex[i * 2 + 1] = digits[v and 0x0F]
            }
            return hex.concatToString()
        }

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
                if ((root["_tag"] as? JsonPrimitive)?.contentOrNull != "Exit") continue
                val respId = (root["requestId"] as? JsonPrimitive)?.contentOrNull
                    ?: (root["id"] as? JsonPrimitive)?.contentOrNull
                if (respId != requestId) continue
                val exit = root["exit"] as? JsonObject ?: return Outcome.Failure(KiraError.Unknown("missing exit payload"))
                return when ((exit["_tag"] as? JsonPrimitive)?.contentOrNull) {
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
                val id = (obj["requestId"] as? JsonPrimitive)?.contentOrNull
                    ?: (obj["id"] as? JsonPrimitive)?.contentOrNull
                    ?: return@mapNotNull null
                val status = (obj["status"] as? JsonPrimitive)?.contentOrNull ?: "pending"
                if (status != "pending" && status != "open") return@mapNotNull null
                val kind = (obj["kind"] as? JsonPrimitive)?.contentOrNull
                    ?: (obj["type"] as? JsonPrimitive)?.contentOrNull
                    ?: "approval_request"
                val nestedReq = obj["request"] as? JsonObject
                val toolName = (obj["toolName"] as? JsonPrimitive)?.contentOrNull
                    ?: (nestedReq?.get("toolName") as? JsonPrimitive)?.contentOrNull
                val summary = (obj["summary"] as? JsonPrimitive)?.contentOrNull
                    ?: (obj["message"] as? JsonPrimitive)?.contentOrNull
                    ?: (obj["detail"] as? JsonPrimitive)?.contentOrNull
                    ?: (nestedReq?.get("command") as? JsonPrimitive)?.contentOrNull
                    ?: (nestedReq?.get("reason") as? JsonPrimitive)?.contentOrNull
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
