package dev.kira.integrations.t3code

import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.domain.mcp.toKiraOutcome
import dev.kira.mcp.core.McpAuthKind
import dev.kira.mcp.core.McpCallResult
import dev.kira.mcp.core.McpClientPort
import dev.kira.mcp.core.McpServerEndpoint
import dev.kira.mcp.core.McpTransportKind
import dev.kira.domain.t3.T3EnvironmentInfo
import dev.kira.domain.t3.T3MachineTarget
import dev.kira.domain.t3.T3MilestoneEvent
import dev.kira.domain.t3.T3ModelCatalog
import dev.kira.domain.t3.T3ModelDto
import dev.kira.domain.t3.T3ModelSelection
import dev.kira.domain.t3.T3PendingRequestDto
import dev.kira.domain.t3.T3PollResult
import dev.kira.domain.t3.T3ProviderModels
import dev.kira.domain.t3.T3ProjectDto
import dev.kira.domain.t3.T3RuntimeApprovalDto
import dev.kira.domain.t3.T3ThreadDiffDto
import dev.kira.domain.t3.T3ThreadDto
import dev.kira.domain.t3.T3ThreadItem
import dev.kira.domain.t3.T3TransportPort
import dev.kira.domain.t3.T3WaitResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * T3 Code MCP transport adapter implementing [T3TransportPort] over [McpClientPort] (T-R1-T3-02..05, ADR-017).
 * - Sends `T3-Mode-Limit` header on every request.
 * - Maps MCP `isError=true` to [Outcome.Failure] so failed remote writes are never reported as succeeded (Issue #26).
 * - Never invents missing `threadId` or `runId` values.
 * - Supports `t3_thread_wait`, `t3_pending_request`, and SEP-3415 `events/poll` in the per-request form (#59).
 */
class T3McpTransport(
    private val mcp: McpClientPort,
    private val wsBridge: T3WsRpcBridge? = null,
) : T3TransportPort {
    private val json = Json { ignoreUnknownKeys = true }

    private fun T3MachineTarget.toMcpEndpoint() = McpServerEndpoint(
        serverId = "t3:$machineId",
        transport = McpTransportKind.HTTP,
        endpoint = endpointUrl,
        authKind = McpAuthKind.OAUTH,
        secretRef = secretRef,
        extraHeaders = mapOf("T3-Mode-Limit" to modeLimit.headerValue),
    )

    private fun parseSuccessPayload(result: McpCallResult): Outcome<JsonObject> {
        if (result.isError) {
            val detail = result.text.ifBlank { result.structured.toString() }.ifBlank { "T3 tool returned isError=true" }
            return Outcome.Failure(classifyToolError(result, detail))
        }
        val obj = if (result.structured.isNotEmpty()) {
            result.structured
        } else {
            runCatching { json.parseToJsonElement(result.text).jsonObject }.getOrNull()
                ?: return Outcome.Failure(KiraError.Unknown("unparseable T3 MCP tool payload"))
        }
        return Outcome.Success(obj)
    }

    /**
     * T3 answers a refused call with an `OrchestratorMcpFailure` whose `code` says why. Every code except
     * `orchestration_error` is a refusal decided before T3 acts, so it is a definite failure ([KiraError.Policy]
     * for permission refusals, [KiraError.InvalidRequest] otherwise). Anything else stays a provider error, which
     * leaves a write's outcome unknown (#60).
     */
    private fun classifyToolError(result: McpCallResult, detail: String): KiraError {
        val failure = result.structured.takeIf { it.isNotEmpty() }
            ?: runCatching { json.parseToJsonElement(result.text) as? JsonObject }.getOrNull()
        val code = failure?.takeIf { (it["_tag"] as? JsonPrimitive)?.contentOrNull == "OrchestratorMcpFailure" }
            ?.get("code").let { (it as? JsonPrimitive)?.contentOrNull }
        return when (code) {
            in PERMISSION_REFUSALS -> KiraError.Policy(detail)
            null, "orchestration_error" -> KiraError.ProviderUnavailable(detail)
            else -> KiraError.InvalidRequest(detail)
        }
    }

    override suspend fun readEnvironment(target: T3MachineTarget): Outcome<T3EnvironmentInfo> =
        when (val res = mcp.callTool(target.toMcpEndpoint(), "t3_environment_read", JsonObject(emptyMap())).toKiraOutcome()) {
            is Outcome.Failure -> res
            is Outcome.Success -> when (val parsed = parseSuccessPayload(res.value)) {
                is Outcome.Failure -> parsed
                is Outcome.Success -> {
                    val obj = parsed.value
                    val envId = (obj["environmentId"] as? JsonPrimitive)?.contentOrNull
                        ?: return Outcome.Failure(KiraError.InvalidRequest("missing environmentId"))
                    Outcome.Success(
                        T3EnvironmentInfo(
                            environmentId = envId,
                            label = (obj["label"] as? JsonPrimitive)?.contentOrNull ?: envId,
                            serverVersion = ((obj["serverVersion"] ?: obj["version"]) as? JsonPrimitive)?.contentOrNull ?: "unknown",
                        ),
                    )
                }
            }
        }

    override suspend fun listProjects(target: T3MachineTarget): Outcome<List<T3ProjectDto>> =
        when (val res = mcp.callTool(target.toMcpEndpoint(), "t3_project_list", JsonObject(emptyMap())).toKiraOutcome()) {
            is Outcome.Failure -> res
            is Outcome.Success -> when (val parsed = parseSuccessPayload(res.value)) {
                is Outcome.Failure -> parsed
                is Outcome.Success -> {
                    val obj = parsed.value
                    val projects = (obj["projects"] as? JsonArray).orEmpty().mapNotNull { el ->
                        val p = el as? JsonObject ?: return@mapNotNull null
                        val id = (p["projectId"] as? JsonPrimitive)?.contentOrNull
                            ?: (p["id"] as? JsonPrimitive)?.contentOrNull
                            ?: return@mapNotNull null
                        T3ProjectDto(
                            projectId = id,
                            name = (p["title"] as? JsonPrimitive)?.contentOrNull
                                ?: (p["name"] as? JsonPrimitive)?.contentOrNull
                                ?: id,
                            workspaceRoot = (p["workspaceRoot"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                        )
                    }
                    Outcome.Success(projects)
                }
            }
        }

    override suspend fun listThreads(target: T3MachineTarget): Outcome<List<T3ThreadDto>> =
        when (val res = mcp.callTool(target.toMcpEndpoint(), "t3_thread_list", buildJsonObject { put("allProjects", true) }).toKiraOutcome()) {
            is Outcome.Failure -> res
            is Outcome.Success -> when (val parsed = parseSuccessPayload(res.value)) {
                is Outcome.Failure -> parsed
                is Outcome.Success -> {
                    val obj = parsed.value
                    val threads = (obj["threads"] as? JsonArray).orEmpty().mapNotNull { el ->
                        val t = el as? JsonObject ?: return@mapNotNull null
                        val id = (t["threadId"] as? JsonPrimitive)?.contentOrNull
                            ?: (t["id"] as? JsonPrimitive)?.contentOrNull
                            ?: return@mapNotNull null
                        T3ThreadDto(
                            threadId = id,
                            projectId = (t["projectId"] as? JsonPrimitive)?.contentOrNull,
                            title = (t["title"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                            status = (t["status"] as? JsonPrimitive)?.contentOrNull ?: "idle",
                            lastPosition = (t["lastPosition"] as? JsonPrimitive)?.longOrNull ?: 0L,
                            activeRunId = (t["activeRunId"] as? JsonPrimitive)?.contentOrNull,
                            clientRequestId = (t["clientRequestId"] as? JsonPrimitive)?.contentOrNull,
                            runStatus = (t["runStatus"] as? JsonPrimitive)?.contentOrNull,
                        )
                    }
                    Outcome.Success(threads)
                }
            }
        }

    /**
     * Who wrote a timeline item. T3 0.1.13 items carry a `type` (`user_message`, `assistant_message`, `reasoning`,
     * `command_execution`, ...) and `createdBy`; messages map to user and assistant, anything else keeps its type so
     * a tool call or a reasoning note is never mistaken for the agent's reply. `role`/`kind` are the older shape.
     */
    private fun itemRole(item: JsonObject): String {
        (item["role"] as? JsonPrimitive)?.contentOrNull?.let { return it }
        val type = (item["type"] as? JsonPrimitive)?.contentOrNull
            ?: (item["kind"] as? JsonPrimitive)?.contentOrNull
        return when (type) {
            "user_message" -> "user"
            "assistant_message" -> "assistant"
            null -> when ((item["createdBy"] as? JsonPrimitive)?.contentOrNull) {
                "user" -> "user"
                "agent" -> "assistant"
                else -> "system"
            }
            else -> type
        }
    }

    override suspend fun readThread(target: T3MachineTarget, threadId: String, afterPosition: Long): Outcome<T3ThreadDto> {
        val args = buildJsonObject {
            put("threadId", threadId)
            if (afterPosition >= 0) put("afterPosition", afterPosition)
        }
        return when (val res = mcp.callTool(target.toMcpEndpoint(), "t3_thread_read", args).toKiraOutcome()) {
            is Outcome.Failure -> res
            is Outcome.Success -> when (val parsed = parseSuccessPayload(res.value)) {
                is Outcome.Failure -> parsed
                is Outcome.Success -> {
                    val obj = parsed.value
                    // T3 0.1.13 (OrchestratorMcpThreadReadResult): `{thread, recentRuns, items, nextPosition}`. Older
                    // test fixtures put the thread fields at the top level, so those stay the fallback.
                    val thread = obj["thread"] as? JsonObject ?: obj
                    fun field(name: String) = ((thread[name] ?: obj[name]) as? JsonPrimitive)?.contentOrNull
                    val runs = (obj["recentRuns"] as? JsonArray).orEmpty().mapNotNull { el ->
                        val run = el as? JsonObject ?: return@mapNotNull null
                        val id = (run["runId"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                        val status = (run["status"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                        id to status
                    }.toMap()
                    val activeRunId = field("activeRunId")
                    val latestRunId = field("latestRunId")
                    val items = (obj["items"] as? JsonArray).orEmpty().mapIndexedNotNull { idx, el ->
                        val it = el as? JsonObject ?: return@mapIndexedNotNull null
                        T3ThreadItem(
                            position = (it["position"] as? JsonPrimitive)?.longOrNull ?: idx.toLong(),
                            role = itemRole(it),
                            text = (it["text"] as? JsonPrimitive)?.contentOrNull
                                ?: (it["title"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                            clientRequestId = (it["clientRequestId"] as? JsonPrimitive)?.contentOrNull,
                            at = parseTimestampMillis(it["createdAt"] ?: it["updatedAt"]),
                        )
                    }
                    Outcome.Success(
                        T3ThreadDto(
                            threadId = threadId,
                            projectId = field("projectId"),
                            title = field("title").orEmpty(),
                            status = field("status") ?: "idle",
                            lastPosition = (obj["nextPosition"] as? JsonPrimitive)?.longOrNull
                                ?: items.maxOfOrNull { it.position }
                                ?: afterPosition.coerceAtLeast(0L),
                            activeRunId = activeRunId,
                            items = items,
                            clientRequestId = field("clientRequestId"),
                            runStatus = (obj["runStatus"] as? JsonPrimitive)?.contentOrNull
                                ?: (activeRunId ?: latestRunId)?.let { runs[it] }
                                ?: runs.values.firstOrNull(),
                            runStatuses = runs,
                        ),
                    )
                }
            }
        }
    }

    /**
     * Polls T3's milestone events (SEP-3415). T3 serves `events/poll` only as a per-request `2026-07-28` call
     * naming one event type, so Kira polls each type it acts on and keeps one hub cursor per type, stored as a
     * single opaque JSON cursor (#59). A missing or unreadable cursor starts from now, as T3 does.
     */
    override suspend fun pollEvents(target: T3MachineTarget, cursor: String?): Outcome<T3PollResult> {
        val cursors = decodeCursors(cursor)
        val next = mutableMapOf<String, String>()
        val events = mutableListOf<T3MilestoneEvent>()
        var truncated = false
        for (name in POLLED_EVENTS) {
            val params = buildJsonObject {
                put("name", name)
                put("cursor", cursors[name]?.let { JsonPrimitive(it) } ?: JsonNull)
                put("maxEvents", MAX_EVENTS_PER_POLL)
            }
            val res = mcp.callStateless(target.toMcpEndpoint(), "events/poll", params, name = name, extensions = setOf(EVENTS_EXTENSION)).toKiraOutcome()
            val obj = when (res) {
                is Outcome.Failure -> return res
                is Outcome.Success -> res.value as? JsonObject
                    ?: return Outcome.Failure(KiraError.Unknown("invalid events/poll response"))
            }
            (obj["cursor"] as? JsonPrimitive)?.contentOrNull?.let { next[name] = it } ?: cursors[name]?.let { next[name] = it }
            if ((obj["truncated"] as? JsonPrimitive)?.booleanOrNull == true ||
                (obj["hasMore"] as? JsonPrimitive)?.booleanOrNull == true
            ) {
                truncated = true
            }
            (obj["events"] as? JsonArray).orEmpty().mapNotNullTo(events) { el -> milestoneOf(el as? JsonObject) }
        }
        return Outcome.Success(
            T3PollResult(
                nextCursor = JsonObject(next.mapValues { JsonPrimitive(it.value) }).toString(),
                truncated = truncated,
                events = events.sortedBy { it.at },
            ),
        )
    }

    private fun decodeCursors(cursor: String?): Map<String, String> {
        val obj = cursor?.let { runCatching { json.parseToJsonElement(it) as? JsonObject }.getOrNull() } ?: return emptyMap()
        return obj.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }.toMap()
    }

    /** One SEP-3415 occurrence `{eventId, timestamp, data}` whose data is a T3 milestone; null when not about a thread. */
    @OptIn(ExperimentalTime::class)
    private fun milestoneOf(occurrence: JsonObject?): T3MilestoneEvent? {
        val data = occurrence?.get("data") as? JsonObject ?: return null
        val threadId = (data["threadId"] as? JsonPrimitive)?.contentOrNull ?: return null
        val type = (data["type"] as? JsonPrimitive)?.contentOrNull ?: return null
        fun field(key: String) = (data[key] as? JsonPrimitive)?.contentOrNull
        val (kind, summary) = when (type) {
            "thread.run_settled" -> (field("outcome") ?: "updated") to "Run ${field("runId").orEmpty()} ${field("outcome") ?: "settled"}".trim()
            "thread.needs_input" -> "needs_input" to if (field("kind") == "approval") "Waiting for your approval" else "Waiting for your answer"
            "thread.input_resolved" -> "input_resolved" to "Request ${field("resolution") ?: "resolved"}"
            else -> type.substringAfter('.') to type
        }
        val timestamp = (occurrence["timestamp"] as? JsonPrimitive)?.contentOrNull ?: field("occurredAt")
        return T3MilestoneEvent(
            eventId = (occurrence["eventId"] as? JsonPrimitive)?.contentOrNull ?: field("id") ?: return null,
            threadId = threadId,
            kind = kind,
            summary = summary,
            position = 0L,
            at = timestamp?.let { runCatching { Instant.parse(it).toEpochMilliseconds() }.getOrNull() } ?: 0L,
        )
    }

    override suspend fun launchThread(
        target: T3MachineTarget,
        projectId: String?,
        title: String,
        message: String,
        runtimeMode: String,
        clientRequestId: String,
        modelSelection: T3ModelSelection?,
    ): Outcome<T3ThreadDto> {
        val args = buildJsonObject {
            if (projectId != null) put("projectId", projectId)
            put("title", title)
            put("message", message)
            put("runtimeMode", runtimeMode)
            put("clientRequestId", clientRequestId)
            if (modelSelection != null) {
                put("modelSelection", buildJsonObject {
                    put("instanceId", modelSelection.providerInstanceId)
                    put("model", modelSelection.model)
                })
            }
        }
        return when (val res = mcp.callTool(target.toMcpEndpoint(), "t3_thread_launch", args).toKiraOutcome()) {
            is Outcome.Failure -> res
            is Outcome.Success -> when (val parsed = parseSuccessPayload(res.value)) {
                is Outcome.Failure -> parsed
                is Outcome.Success -> {
                    val obj = parsed.value
                    val tid = (obj["threadId"] as? JsonPrimitive)?.contentOrNull
                        ?: (obj["id"] as? JsonPrimitive)?.contentOrNull
                        ?: return Outcome.Failure(KiraError.Unknown("t3_thread_launch response missing threadId"))
                    Outcome.Success(T3ThreadDto(tid, projectId, title, "starting", 0L, clientRequestId = clientRequestId))
                }
            }
        }
    }

    override suspend fun listModels(target: T3MachineTarget): Outcome<T3ModelCatalog> =
        when (val res = mcp.callTool(target.toMcpEndpoint(), "orchestrator_capabilities", JsonObject(emptyMap())).toKiraOutcome()) {
            is Outcome.Failure -> res
            is Outcome.Success -> when (val parsed = parseSuccessPayload(res.value)) {
                is Outcome.Failure -> parsed
                is Outcome.Success -> {
                    val obj = parsed.value
                    fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                    val providers = (obj["providers"] as? JsonArray).orEmpty().mapNotNull { el ->
                        val p = el as? JsonObject ?: return@mapNotNull null
                        val instanceId = p.text("providerInstanceId") ?: return@mapNotNull null
                        T3ProviderModels(
                            providerInstanceId = instanceId,
                            driverKind = p.text("driverKind").orEmpty(),
                            displayName = p.text("displayName") ?: instanceId,
                            models = (p["models"] as? JsonArray).orEmpty().mapNotNull { m ->
                                val model = m as? JsonObject ?: return@mapNotNull null
                                val id = model.text("id") ?: return@mapNotNull null
                                T3ModelDto(id, model.text("label") ?: id)
                            },
                        )
                    }
                    Outcome.Success(T3ModelCatalog(obj.text("inheritedProviderInstanceId"), obj.text("inheritedModel"), providers))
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
        return when (val res = mcp.callTool(target.toMcpEndpoint(), "t3_thread_send", args).toKiraOutcome()) {
            is Outcome.Failure -> res
            is Outcome.Success -> when (val parsed = parseSuccessPayload(res.value)) {
                is Outcome.Failure -> parsed
                is Outcome.Success -> {
                    val runId = (parsed.value["runId"] as? JsonPrimitive)?.contentOrNull
                        ?: return Outcome.Failure(KiraError.Unknown("t3_thread_send response missing runId"))
                    Outcome.Success(runId)
                }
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
        return when (val res = mcp.callTool(target.toMcpEndpoint(), "t3_thread_interrupt", args).toKiraOutcome()) {
            is Outcome.Failure -> res
            is Outcome.Success -> when (val parsed = parseSuccessPayload(res.value)) {
                is Outcome.Failure -> parsed
                is Outcome.Success -> Outcome.Success(Unit)
            }
        }
    }

    override suspend fun waitThread(
        target: T3MachineTarget,
        threadId: String,
        runId: String?,
        timeoutMs: Long,
    ): Outcome<T3WaitResult> {
        val args = buildJsonObject {
            put("threadId", threadId)
            if (runId != null) put("runId", runId)
            put("timeoutMs", timeoutMs)
        }
        return when (val res = mcp.callTool(target.toMcpEndpoint(), "t3_thread_wait", args).toKiraOutcome()) {
            is Outcome.Failure -> res
            is Outcome.Success -> when (val parsed = parseSuccessPayload(res.value)) {
                is Outcome.Failure -> parsed
                is Outcome.Success -> {
                    val obj = parsed.value
                    val status = (obj["status"] as? JsonPrimitive)?.contentOrNull ?: "unknown"
                    Outcome.Success(
                        T3WaitResult(
                            threadId = threadId,
                            runId = (obj["runId"] as? JsonPrimitive)?.contentOrNull ?: runId,
                            status = status,
                            completed = status in setOf("completed", "idle", "failed", "interrupted", "cancelled"),
                        ),
                    )
                }
            }
        }
    }

    override suspend fun listPendingRequests(
        target: T3MachineTarget,
        threadId: String,
    ): Outcome<List<T3PendingRequestDto>> {
        val args = buildJsonObject {
            put("action", "list")
            put("threadId", threadId)
        }
        return when (val res = mcp.callTool(target.toMcpEndpoint(), "t3_pending_request", args).toKiraOutcome()) {
            is Outcome.Failure -> res
            is Outcome.Success -> when (val parsed = parseSuccessPayload(res.value)) {
                is Outcome.Failure -> parsed
                is Outcome.Success -> {
                    val direct = (parsed.value["requests"] as? JsonArray).orEmpty().mapNotNull { el ->
                        parsePendingRequest(threadId, el as? JsonObject)
                    }
                    if (direct.isNotEmpty()) {
                        return Outcome.Success(direct)
                    }
                    // Real T3 Code `/mcp` returns `{ requestIds: [...] }`; hydrate up to 25 pending requests via action="read".
                    val ids = (parsed.value["requestIds"] as? JsonArray).orEmpty()
                        .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }
                        .take(MAX_PENDING_REQUEST_HYDRATION)
                    if (ids.isEmpty()) return Outcome.Success(emptyList())
                    val hydrated = mutableListOf<T3PendingRequestDto>()
                    for (reqId in ids) {
                        val readArgs = buildJsonObject {
                            put("action", "read")
                            put("threadId", threadId)
                            put("requestId", reqId)
                        }
                        val readRes = mcp.callTool(target.toMcpEndpoint(), "t3_pending_request", readArgs).toKiraOutcome()
                        if (readRes is Outcome.Failure && (readRes.error is KiraError.Auth || readRes.error is KiraError.Policy)) {
                            return readRes
                        }
                        val parsedRead = (readRes as? Outcome.Success)?.let { parseSuccessPayload(it.value) as? Outcome.Success }?.value
                        hydrated += parsePendingRequest(threadId, (parsedRead?.get("request") as? JsonObject) ?: parsedRead, fallbackId = reqId)
                            ?: T3PendingRequestDto(requestId = reqId, threadId = threadId, kind = "question", summary = reqId)
                    }
                    Outcome.Success(hydrated)
                }
            }
        }
    }

    override suspend fun respondPendingRequest(
        target: T3MachineTarget,
        threadId: String,
        requestId: String,
        answers: JsonObject,
    ): Outcome<Unit> {
        val args = buildJsonObject {
            put("action", "respond")
            put("threadId", threadId)
            put("requestId", requestId)
            put("answers", answers)
        }
        return when (val res = mcp.callTool(target.toMcpEndpoint(), "t3_pending_request", args).toKiraOutcome()) {
            is Outcome.Failure -> res
            is Outcome.Success -> when (val parsed = parseSuccessPayload(res.value)) {
                is Outcome.Failure -> parsed
                is Outcome.Success -> Outcome.Success(Unit)
            }
        }
    }

    override suspend fun getThreadDiff(
        target: T3MachineTarget,
        threadId: String,
        toTurnCount: Int?,
    ): Outcome<T3ThreadDiffDto> =
        wsBridge?.getThreadDiff(target, threadId, toTurnCount)
            ?: Outcome.Failure(KiraError.Policy("t3 WebSocket diff bridge not configured"))

    override suspend fun listRuntimeApprovals(
        target: T3MachineTarget,
        threadId: String,
    ): Outcome<List<T3RuntimeApprovalDto>> =
        wsBridge?.listRuntimeApprovals(target, threadId)
            ?: Outcome.Success(emptyList())

    override suspend fun respondRuntimeApproval(
        target: T3MachineTarget,
        threadId: String,
        requestId: String,
        decision: String,
        feedback: String?,
    ): Outcome<Unit> =
        wsBridge?.respondRuntimeApproval(target, threadId, requestId, decision, feedback)
            ?: Outcome.Failure(KiraError.Policy("t3 WebSocket runtime approval bridge not configured"))

    @OptIn(ExperimentalTime::class)
    private fun parseTimestampMillis(element: kotlinx.serialization.json.JsonElement?): Long {
        val prim = element as? JsonPrimitive ?: return 0L
        prim.longOrNull?.let { return it }
        val text = prim.contentOrNull?.takeIf { it.isNotBlank() } ?: return 0L
        return runCatching { Instant.parse(text).toEpochMilliseconds() }.getOrDefault(0L)
    }

    private fun parsePendingRequest(
        threadId: String,
        obj: JsonObject?,
        fallbackId: String? = null,
    ): T3PendingRequestDto? {
        if (obj == null) return null
        val id = (obj["requestId"] as? JsonPrimitive)?.contentOrNull
            ?: (obj["id"] as? JsonPrimitive)?.contentOrNull
            ?: fallbackId
            ?: return null
        val questionsSummary = (obj["questions"] as? JsonArray).orEmpty()
            .mapNotNull { ((it as? JsonObject)?.get("question") as? JsonPrimitive)?.contentOrNull }
            .joinToString("; ")
        val summary = (obj["summary"] as? JsonPrimitive)?.contentOrNull
            ?: (obj["question"] as? JsonPrimitive)?.contentOrNull
            ?: (obj["prompt"] as? JsonPrimitive)?.contentOrNull
            ?: questionsSummary
        return T3PendingRequestDto(
            requestId = id,
            threadId = threadId,
            kind = (obj["kind"] as? JsonPrimitive)?.contentOrNull ?: "question",
            summary = summary,
        )
    }

    private companion object {
        /** The milestone types Kira acts on: a run ended, an agent waits on the user, a wait was answered. */
        val POLLED_EVENTS = listOf("thread.run_settled", "thread.needs_input", "thread.input_resolved")
        const val MAX_EVENTS_PER_POLL = 100
        const val MAX_PENDING_REQUEST_HYDRATION = 25
        const val EVENTS_EXTENSION = "io.modelcontextprotocol/events"
        val PERMISSION_REFUSALS = setOf(
            "capability_denied",
            "runtime_mode_escalation_denied",
            "interaction_mode_escalation_denied",
            "thread_credential_required",
        )
    }
}
