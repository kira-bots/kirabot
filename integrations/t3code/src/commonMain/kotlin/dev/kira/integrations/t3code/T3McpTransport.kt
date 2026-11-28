package dev.kira.integrations.t3code

import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.domain.mcp.McpAuthKind
import dev.kira.domain.mcp.McpClientPort
import dev.kira.domain.mcp.McpServerEndpoint
import dev.kira.domain.mcp.McpTransportKind
import dev.kira.domain.t3.T3EnvironmentInfo
import dev.kira.domain.t3.T3MachineTarget
import dev.kira.domain.t3.T3MilestoneEvent
import dev.kira.domain.t3.T3PollResult
import dev.kira.domain.t3.T3ProjectDto
import dev.kira.domain.t3.T3ThreadDto
import dev.kira.domain.t3.T3ThreadItem
import dev.kira.domain.t3.T3TransportPort
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * T3 Code MCP transport adapter implementing [T3TransportPort] over [McpClientPort] (T-R1-T3-02..05, ADR-017).
 * Sends `T3-Mode-Limit` header on every request and calls `events/poll` via raw JSON-RPC extension.
 */
class T3McpTransport(private val mcp: McpClientPort) : T3TransportPort {
    private val json = Json { ignoreUnknownKeys = true }

    private fun T3MachineTarget.toMcpEndpoint() = McpServerEndpoint(
        serverId = "t3:$machineId",
        transport = McpTransportKind.HTTP,
        endpoint = endpointUrl,
        authKind = McpAuthKind.OAUTH,
        secretRef = secretRef,
        extraHeaders = mapOf("T3-Mode-Limit" to modeLimit.headerValue),
    )

    private fun parsePayload(text: String, structured: JsonObject): JsonObject =
        if (structured.isNotEmpty()) structured
        else runCatching { json.parseToJsonElement(text).jsonObject }.getOrDefault(JsonObject(emptyMap()))

    override suspend fun readEnvironment(target: T3MachineTarget): Outcome<T3EnvironmentInfo> =
        when (val res = mcp.callTool(target.toMcpEndpoint(), "t3_environment_read", JsonObject(emptyMap()))) {
            is Outcome.Failure -> res
            is Outcome.Success -> {
                val obj = parsePayload(res.value.text, res.value.structured)
                val envId = obj["environmentId"]?.jsonPrimitive?.contentOrNull
                    ?: return Outcome.Failure(KiraError.InvalidRequest("missing environmentId"))
                Outcome.Success(
                    T3EnvironmentInfo(
                        environmentId = envId,
                        label = obj["label"]?.jsonPrimitive?.contentOrNull ?: envId,
                        serverVersion = obj["version"]?.jsonPrimitive?.contentOrNull ?: "unknown",
                    ),
                )
            }
        }

    override suspend fun listProjects(target: T3MachineTarget): Outcome<List<T3ProjectDto>> =
        when (val res = mcp.callTool(target.toMcpEndpoint(), "t3_project_list", JsonObject(emptyMap()))) {
            is Outcome.Failure -> res
            is Outcome.Success -> {
                val obj = parsePayload(res.value.text, res.value.structured)
                val projects = obj["projects"]?.jsonArray.orEmpty().mapNotNull { el ->
                    val p = el as? JsonObject ?: return@mapNotNull null
                    val id = p["projectId"]?.jsonPrimitive?.contentOrNull ?: p["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    T3ProjectDto(
                        projectId = id,
                        name = p["title"]?.jsonPrimitive?.contentOrNull ?: p["name"]?.jsonPrimitive?.contentOrNull ?: id,
                        workspaceRoot = p["workspaceRoot"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    )
                }
                Outcome.Success(projects)
            }
        }

    override suspend fun listThreads(target: T3MachineTarget): Outcome<List<T3ThreadDto>> =
        when (val res = mcp.callTool(target.toMcpEndpoint(), "t3_thread_list", buildJsonObject { put("allProjects", true) })) {
            is Outcome.Failure -> res
            is Outcome.Success -> {
                val obj = parsePayload(res.value.text, res.value.structured)
                val threads = obj["threads"]?.jsonArray.orEmpty().mapNotNull { el ->
                    val t = el as? JsonObject ?: return@mapNotNull null
                    val id = t["threadId"]?.jsonPrimitive?.contentOrNull ?: t["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    T3ThreadDto(
                        threadId = id,
                        projectId = t["projectId"]?.jsonPrimitive?.contentOrNull,
                        title = t["title"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        status = t["status"]?.jsonPrimitive?.contentOrNull ?: "idle",
                        lastPosition = t["lastPosition"]?.jsonPrimitive?.longOrNull ?: 0L,
                        activeRunId = t["activeRunId"]?.jsonPrimitive?.contentOrNull,
                    )
                }
                Outcome.Success(threads)
            }
        }

    override suspend fun readThread(target: T3MachineTarget, threadId: String, afterPosition: Long): Outcome<T3ThreadDto> {
        val args = buildJsonObject {
            put("threadId", threadId)
            if (afterPosition >= 0) put("afterPosition", afterPosition)
        }
        return when (val res = mcp.callTool(target.toMcpEndpoint(), "t3_thread_read", args)) {
            is Outcome.Failure -> res
            is Outcome.Success -> {
                val obj = parsePayload(res.value.text, res.value.structured)
                val items = obj["items"]?.jsonArray.orEmpty().mapIndexedNotNull { idx, el ->
                    val it = el as? JsonObject ?: return@mapIndexedNotNull null
                    T3ThreadItem(
                        position = it["position"]?.jsonPrimitive?.longOrNull ?: idx.toLong(),
                        role = it["role"]?.jsonPrimitive?.contentOrNull ?: it["kind"]?.jsonPrimitive?.contentOrNull ?: "assistant",
                        text = it["text"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        clientRequestId = it["clientRequestId"]?.jsonPrimitive?.contentOrNull,
                        at = it["createdAt"]?.jsonPrimitive?.longOrNull ?: 0L,
                    )
                }
                Outcome.Success(
                    T3ThreadDto(
                        threadId = threadId,
                        projectId = obj["projectId"]?.jsonPrimitive?.contentOrNull,
                        title = obj["title"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        status = obj["status"]?.jsonPrimitive?.contentOrNull ?: "idle",
                        lastPosition = obj["nextPosition"]?.jsonPrimitive?.longOrNull ?: items.maxOfOrNull { it.position } ?: 0L,
                        activeRunId = obj["activeRunId"]?.jsonPrimitive?.contentOrNull,
                        items = items,
                    ),
                )
            }
        }
    }

    override suspend fun pollEvents(target: T3MachineTarget, cursor: String?): Outcome<T3PollResult> {
        val params = buildJsonObject {
            if (cursor != null) put("cursor", cursor)
        }
        return when (val res = mcp.callExtension(target.toMcpEndpoint(), "events/poll", params)) {
            is Outcome.Failure -> res
            is Outcome.Success -> {
                val obj = res.value as? JsonObject ?: JsonObject(emptyMap())
                val events = obj["events"]?.jsonArray.orEmpty().mapNotNull { el ->
                    val ev = el as? JsonObject ?: return@mapNotNull null
                    val tid = ev["threadId"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    T3MilestoneEvent(
                        eventId = ev["id"]?.jsonPrimitive?.contentOrNull ?: "${tid}:${ev["position"]}",
                        threadId = tid,
                        kind = ev["kind"]?.jsonPrimitive?.contentOrNull ?: ev["type"]?.jsonPrimitive?.contentOrNull ?: "updated",
                        summary = ev["summary"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        position = ev["position"]?.jsonPrimitive?.longOrNull ?: 0L,
                        at = ev["at"]?.jsonPrimitive?.longOrNull ?: 0L,
                    )
                }
                Outcome.Success(
                    T3PollResult(
                        nextCursor = obj["cursor"]?.jsonPrimitive?.contentOrNull ?: obj["nextCursor"]?.jsonPrimitive?.contentOrNull,
                        truncated = obj["truncated"]?.jsonPrimitive?.booleanOrNull == true,
                        events = events,
                    ),
                )
            }
        }
    }

    override suspend fun launchThread(
        target: T3MachineTarget,
        projectId: String?,
        title: String,
        message: String,
        runtimeMode: String,
        clientRequestId: String,
    ): Outcome<T3ThreadDto> {
        val args = buildJsonObject {
            if (projectId != null) put("projectId", projectId)
            put("title", title)
            put("message", message)
            put("runtimeMode", runtimeMode)
            put("clientRequestId", clientRequestId)
        }
        return when (val res = mcp.callTool(target.toMcpEndpoint(), "t3_thread_launch", args)) {
            is Outcome.Failure -> res
            is Outcome.Success -> {
                val obj = parsePayload(res.value.text, res.value.structured)
                val tid = obj["threadId"]?.jsonPrimitive?.contentOrNull ?: obj["id"]?.jsonPrimitive?.contentOrNull ?: "unknown"
                Outcome.Success(T3ThreadDto(tid, projectId, title, "starting", 0L))
            }
        }
    }

    override suspend fun sendMessage(
        target: T3MachineTarget,
        threadId: String,
        message: String,
        mode: String,
        clientRequestId: String,
    ): Outcome<String> {
        val args = buildJsonObject {
            put("threadId", threadId)
            put("message", message)
            put("mode", mode)
            put("clientRequestId", clientRequestId)
        }
        return when (val res = mcp.callTool(target.toMcpEndpoint(), "t3_thread_send", args)) {
            is Outcome.Failure -> res
            is Outcome.Success -> {
                val obj = parsePayload(res.value.text, res.value.structured)
                Outcome.Success(obj["runId"]?.jsonPrimitive?.contentOrNull ?: clientRequestId)
            }
        }
    }

    override suspend fun interruptRun(
        target: T3MachineTarget,
        threadId: String,
        runId: String,
        stop: Boolean,
        clientRequestId: String,
    ): Outcome<Unit> {
        val args = buildJsonObject {
            put("threadId", threadId)
            put("runId", runId)
            put("stop", stop)
            put("clientRequestId", clientRequestId)
        }
        return when (val res = mcp.callTool(target.toMcpEndpoint(), "t3_thread_interrupt", args)) {
            is Outcome.Failure -> res
            is Outcome.Success -> Outcome.Success(Unit)
        }
    }
}
