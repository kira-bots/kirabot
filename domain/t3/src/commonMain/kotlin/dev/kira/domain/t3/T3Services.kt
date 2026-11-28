package dev.kira.domain.t3

import dev.kira.core.common.KiraClock
import dev.kira.core.database.KiraStore
import dev.kira.core.database.db.T3_machine
import dev.kira.core.model.Effect
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.core.net.AllowedDestination
import dev.kira.core.net.DestinationPolicy
import dev.kira.core.net.EgressPurpose
import dev.kira.core.net.Origin
import dev.kira.core.secrets.SecretRef
import dev.kira.core.secrets.SecretStore
import dev.kira.domain.orchestrator.EffectClass
import dev.kira.domain.orchestrator.KiraTool
import dev.kira.domain.orchestrator.ToolContext
import dev.kira.domain.orchestrator.ToolOutcome
import dev.kira.domain.orchestrator.ToolRegistry
import dev.kira.domain.orchestrator.ToolScope
import dev.kira.domain.tools.effects.DispatchResult
import dev.kira.domain.tools.effects.EffectExecutor
import dev.kira.domain.tools.effects.EffectRequest
import dev.kira.domain.tools.effects.ReconcileResult
import dev.kira.domain.tools.effects.Reconciler
import dev.kira.domain.tools.effects.TaintSource
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

enum class T3ModeLimit(val wire: String, val headerValue: String, val rank: Int) {
    READ_ONLY("read_only", "read-only", 0),
    SUPERVISED("supervised", "approval-required", 1),
    FULL_ACCESS("full_access", "full-access", 2),
    ;

    fun allows(requestedRuntimeMode: String): Boolean {
        val reqRank = when (requestedRuntimeMode) {
            "read-only" -> 0
            "approval-required", "auto-accept-edits" -> 1
            "auto", "full-access" -> 2
            else -> 1
        }
        return reqRank <= rank
    }

    companion object {
        fun fromWire(wire: String): T3ModeLimit = entries.firstOrNull { it.wire == wire } ?: SUPERVISED
    }
}

enum class T3ConnectionStatus(val wire: String) {
    CONNECTED("connected"),
    SIGNED_OUT("signed_out"),
    UNREACHABLE("unreachable"),
    INCOMPATIBLE("incompatible"),
    IDENTITY_MISMATCH("identity_mismatch"),
}

data class T3MachineTarget(
    val machineId: String,
    val endpointUrl: String,
    val expectedEnvironmentId: String,
    val modeLimit: T3ModeLimit,
    val secretRef: SecretRef,
)

data class T3EnvironmentInfo(
    val environmentId: String,
    val label: String,
    val serverVersion: String,
)

data class T3ProjectDto(val projectId: String, val name: String, val workspaceRoot: String = "")

@Serializable
data class T3ThreadItem(
    val position: Long,
    val role: String,
    val text: String,
    val clientRequestId: String? = null,
    val at: Long = 0L,
)

data class T3ThreadDto(
    val threadId: String,
    val projectId: String?,
    val title: String,
    val status: String,
    val lastPosition: Long,
    val activeRunId: String? = null,
    val items: List<T3ThreadItem> = emptyList(),
)

data class T3MilestoneEvent(
    val eventId: String,
    val threadId: String,
    val kind: String, // e.g. "needs_input", "completed", "failed", "updated"
    val summary: String,
    val position: Long,
    val at: Long,
)

data class T3PollResult(
    val nextCursor: String?,
    val truncated: Boolean,
    val events: List<T3MilestoneEvent>,
)

/** Hexagonal transport port implemented by `integrations/t3code` over MCP Streamable HTTP (T-R1-T3-02..05). */
interface T3TransportPort {
    suspend fun readEnvironment(target: T3MachineTarget): Outcome<T3EnvironmentInfo>
    suspend fun listProjects(target: T3MachineTarget): Outcome<List<T3ProjectDto>>
    suspend fun listThreads(target: T3MachineTarget): Outcome<List<T3ThreadDto>>
    suspend fun readThread(target: T3MachineTarget, threadId: String, afterPosition: Long = -1L): Outcome<T3ThreadDto>
    suspend fun pollEvents(target: T3MachineTarget, cursor: String?): Outcome<T3PollResult>
    suspend fun launchThread(
        target: T3MachineTarget,
        projectId: String?,
        title: String,
        message: String,
        runtimeMode: String,
        clientRequestId: String,
    ): Outcome<T3ThreadDto>
    suspend fun sendMessage(
        target: T3MachineTarget,
        threadId: String,
        message: String,
        mode: String,
        clientRequestId: String,
    ): Outcome<String>
    suspend fun interruptRun(
        target: T3MachineTarget,
        threadId: String,
        runId: String,
        stop: Boolean,
        clientRequestId: String,
    ): Outcome<Unit>
}

/**
 * T3 machine connection manager: pairing/identity binding, `T3-Mode-Limit`, health check, and cleanup
 * (T-R1-T3-02, AT-T3-01/02/07).
 */
class MachineService(
    private val store: KiraStore,
    private val secrets: SecretStore,
    private val transport: T3TransportPort,
    private val egressPolicy: DestinationPolicy,
) {
    suspend fun pairMachine(
        label: String,
        endpointUrl: String,
        environmentId: String,
        oauthClientId: String,
        accessToken: String,
        modeLimit: T3ModeLimit = T3ModeLimit.SUPERVISED,
        confirmFullAccess: Boolean = false,
        tokenExpiresAt: Long? = null,
    ): Outcome<T3_machine> {
        val origin = Origin.parse(endpointUrl)
            ?: return Outcome.Failure(KiraError.InvalidRequest("invalid T3 endpoint URL"))
        if (origin.scheme != "https" && origin.host !in LOCAL_HOSTS) {
            return Outcome.Failure(KiraError.Policy("remote T3 machines require https"))
        }
        if (modeLimit == T3ModeLimit.FULL_ACCESS && !confirmFullAccess) {
            return Outcome.Failure(KiraError.Policy("full_access requires explicit confirmation"))
        }
        val id = store.newId()
        val secretRef = SecretRef("t3/$id")
        secrets.put(secretRef, accessToken.encodeToByteArray())
        val row = store.t3.addMachine(
            id = id,
            label = label,
            endpointUrl = endpointUrl,
            environmentId = environmentId,
            oauthClientId = oauthClientId,
            modeLimit = modeLimit.wire,
            secretRef = secretRef.value,
            tokenExpiresAt = tokenExpiresAt,
        )
        syncDestinations()
        return Outcome.Success(row)
    }

    fun setModeLimit(machineId: String, modeLimit: T3ModeLimit, confirmFullAccess: Boolean = false): Outcome<Unit> {
        if (modeLimit == T3ModeLimit.FULL_ACCESS && !confirmFullAccess) {
            return Outcome.Failure(KiraError.Policy("full_access requires explicit confirmation"))
        }
        store.t3.updateModeLimit(machineId, modeLimit.wire)
        return Outcome.Success(Unit)
    }

    /** Verifies bound `environmentId` on connect; flags `identity_mismatch` if a different host answers (AT-T3-02). */
    suspend fun checkHealth(machineId: String): Outcome<T3ConnectionStatus> {
        val m = store.t3.getMachine(machineId)
            ?: return Outcome.Failure(KiraError.InvalidRequest("unknown machine $machineId"))
        if (m.quarantined != 0L) {
            store.t3.updateStatus(machineId, T3ConnectionStatus.SIGNED_OUT.wire)
            return Outcome.Success(T3ConnectionStatus.SIGNED_OUT)
        }
        return when (val env = transport.readEnvironment(m.toTarget())) {
            is Outcome.Failure -> {
                val nextStatus = when (env.error) {
                    is KiraError.Auth -> T3ConnectionStatus.SIGNED_OUT
                    is KiraError.InvalidRequest -> T3ConnectionStatus.INCOMPATIBLE
                    else -> T3ConnectionStatus.UNREACHABLE
                }
                store.t3.updateStatus(machineId, nextStatus.wire)
                Outcome.Success(nextStatus)
            }
            is Outcome.Success -> {
                val status = if (env.value.environmentId != m.environment_id) {
                    T3ConnectionStatus.IDENTITY_MISMATCH
                } else {
                    T3ConnectionStatus.CONNECTED
                }
                store.t3.updateStatus(machineId, status.wire)
                Outcome.Success(status)
            }
        }
    }

    /** Removes machine, deletes its token from `SecretStore`, revokes egress, and wipes all cached data (AT-T3-07). */
    suspend fun removeMachine(machineId: String) {
        val m = store.t3.getMachine(machineId)
        m?.let { secrets.delete(SecretRef(it.secret_ref)) }
        store.t3.removeMachine(machineId)
        syncDestinations()
    }

    fun listMachines(): List<T3_machine> = store.t3.listMachines()

    fun targetFor(machineId: String): T3MachineTarget? = store.t3.getMachine(machineId)?.toTarget()

    fun syncDestinations() {
        val other = egressPolicy.destinations.value.filter { EgressPurpose.T3 !in it.purposes }
        val t3Entries = store.t3.listMachines()
            .filter { it.quarantined == 0L && it.status != T3ConnectionStatus.IDENTITY_MISMATCH.wire }
            .mapNotNull { m ->
                Origin.parse(m.endpoint_url)?.let { origin ->
                    AllowedDestination(origin, setOf(EgressPurpose.T3), label = m.label, allowCleartext = origin.isCleartext)
                }
            }
        egressPolicy.replaceAll(other + t3Entries)
    }

    internal fun T3_machine.toTarget() = T3MachineTarget(
        machineId = id,
        endpointUrl = endpoint_url,
        expectedEnvironmentId = environment_id,
        modeLimit = T3ModeLimit.fromWire(mode_limit),
        secretRef = SecretRef(secret_ref),
    )

    companion object {
        private val LOCAL_HOSTS = setOf("localhost", "127.0.0.1", "::1")
    }
}

/**
 * T3 read model, bounded cache, and `events/poll` cursor with automatic truncation resync (T-R1-T3-03, AT-T3-03/09).
 */
class T3Projection(
    private val store: KiraStore,
    private val machines: MachineService,
    private val transport: T3TransportPort,
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun refreshMachine(machineId: String): Outcome<List<T3ThreadDto>> {
        val target = machines.targetFor(machineId)
            ?: return Outcome.Failure(KiraError.InvalidRequest("unknown machine $machineId"))
        when (val projects = transport.listProjects(target)) {
            is Outcome.Success -> projects.value.forEach { p ->
                store.t3.upsertProject(machineId, p.projectId, p.name, p.workspaceRoot)
            }
            is Outcome.Failure -> return projects
        }
        return when (val threads = transport.listThreads(target)) {
            is Outcome.Failure -> threads
            is Outcome.Success -> {
                threads.value.forEach { t ->
                    val existing = store.t3.getThread(machineId, t.threadId)
                    store.t3.upsertThread(
                        machineId = machineId,
                        threadId = t.threadId,
                        projectId = t.projectId,
                        title = t.title,
                        status = t.status,
                        lastPosition = t.lastPosition,
                        lastSeenPosition = existing?.last_seen_position ?: 0L,
                        itemsJson = json.encodeToString(t.items.takeLast(MAX_CACHED_ITEMS)),
                    )
                }
                Outcome.Success(threads.value)
            }
        }
    }

    suspend fun syncThread(machineId: String, threadId: String): Outcome<T3ThreadDto> {
        val target = machines.targetFor(machineId)
            ?: return Outcome.Failure(KiraError.InvalidRequest("unknown machine $machineId"))
        val existing = store.t3.getThread(machineId, threadId)
        val existingItems = existing?.items_json?.let {
            runCatching { json.decodeFromString<List<T3ThreadItem>>(it) }.getOrDefault(emptyList())
        }.orEmpty()
        val afterPos = existing?.last_position ?: -1L
        return when (val fetched = transport.readThread(target, threadId, afterPosition = afterPos)) {
            is Outcome.Failure -> fetched
            is Outcome.Success -> {
                val merged = (existingItems + fetched.value.items)
                    .associateBy { it.position }
                    .values
                    .sortedBy { it.position }
                    .takeLast(MAX_CACHED_ITEMS)
                val maxPos = maxOf(fetched.value.lastPosition, merged.maxOfOrNull { it.position } ?: 0L)
                store.t3.upsertThread(
                    machineId = machineId,
                    threadId = threadId,
                    projectId = fetched.value.projectId,
                    title = fetched.value.title,
                    status = fetched.value.status,
                    lastPosition = maxPos,
                    lastSeenPosition = existing?.last_seen_position ?: 0L,
                    itemsJson = json.encodeToString(merged),
                )
                Outcome.Success(fetched.value.copy(lastPosition = maxPos, items = merged))
            }
        }
    }

    /** Polls `events/poll` from the saved cursor; on buffer truncation (`truncated=true`), performs a full resync. */
    suspend fun pollOnce(machineId: String): Outcome<T3PollResult> {
        val row = store.t3.getMachine(machineId)
            ?: return Outcome.Failure(KiraError.InvalidRequest("unknown machine $machineId"))
        val target = machines.targetFor(machineId)!!
        return when (val polled = transport.pollEvents(target, row.event_cursor)) {
            is Outcome.Failure -> polled
            is Outcome.Success -> {
                if (polled.value.truncated) {
                    refreshMachine(machineId)
                }
                store.t3.updateCursor(machineId, polled.value.nextCursor)
                Outcome.Success(polled.value)
            }
        }
    }

    fun cachedItems(machineId: String, threadId: String): List<T3ThreadItem> {
        val raw = store.t3.getThread(machineId, threadId)?.items_json ?: return emptyList()
        return runCatching { json.decodeFromString<List<T3ThreadItem>>(raw) }.getOrDefault(emptyList())
    }

    companion object {
        const val MAX_CACHED_ITEMS: Int = 200
    }
}

data class DeltaSummary(
    val machineId: String,
    val threadId: String,
    val fromPosition: Long,
    val toPosition: Long,
    val citedBullets: List<String>,
    val citations: List<Long>,
)

/**
 * Incremental cited "What changed" summarizer with checkpoints and multi-machine status table (T-R1-T3-04, AT-T3-03).
 * Outputs stay tainted ([TaintSource.T3_TRANSCRIPT]) for downstream tool escalation.
 */
class T3Summarizer(
    private val store: KiraStore,
    private val projection: T3Projection,
) {
    private val json = Json { ignoreUnknownKeys = true }

    fun summarizeChanges(machineId: String, threadId: String): DeltaSummary {
        val checkpoint = store.t3.getCheckpoint(machineId, threadId)
        val fromPos = checkpoint?.up_to_position ?: 0L
        val items = projection.cachedItems(machineId, threadId).filter { it.position > fromPos }
        if (items.isEmpty()) {
            val prevBullets = checkpoint?.summary_text?.lines()?.filter { it.isNotBlank() }.orEmpty()
            return DeltaSummary(machineId, threadId, fromPos, fromPos, prevBullets, emptyList())
        }
        val bullets = items.map { item ->
            val snippet = item.text.replace('\n', ' ').trim().take(160)
            "- [pos:${item.position}] (${item.role}): $snippet"
        }
        // Only keep bullets that carry an explicit [pos:N] citation
        val verified = bullets.filter { CITATION_REGEX.containsMatchIn(it) }
        val positions = items.map { it.position }
        val toPos = positions.max()
        val combinedSummary = buildString {
            if (!checkpoint?.summary_text.isNullOrBlank()) {
                appendLine(checkpoint!!.summary_text.trim())
            }
            verified.forEach { appendLine(it) }
        }.trim()
        store.t3.upsertCheckpoint(
            machineId = machineId,
            threadId = threadId,
            upToPosition = toPos,
            summaryText = combinedSummary.takeLast(8_000),
            citationsJson = JsonArray(positions.map(::JsonPrimitive)).toString(),
        )
        return DeltaSummary(machineId, threadId, fromPos, toPos, verified, positions)
    }

    /** Deterministic multi-machine status table for `t3_status` (AT-T3-03, AT-T3-09). */
    fun statusTableMarkdown(): String {
        val allMachines = store.t3.listMachines()
        if (allMachines.isEmpty()) return "No T3 machines connected."
        return buildString {
            appendLine("| Machine | Status | Mode Limit | Threads | Active |")
            appendLine("| --- | --- | --- | --- | --- |")
            for (m in allMachines) {
                val threads = store.t3.listThreads(m.id)
                val active = threads.count { it.status in ACTIVE_STATES }
                appendLine("| ${m.label} | ${m.status} | ${m.mode_limit} | ${threads.size} | $active |")
            }
        }.trimEnd()
    }

    companion object {
        private val CITATION_REGEX = Regex("""\[pos:\d+]""")
        private val ACTIVE_STATES = setOf("running", "starting", "waiting", "queued", "preparing")
    }
}

/**
 * T3 control effect executor and `outcome_unknown` reconciler (T-R1-T3-05, AT-T3-04/05).
 * Enforces `T3-Mode-Limit`, passes `effect.clientRequestId` for target-side dedupe, and reconciles
 * crashed dispatches by inspecting the target thread's items for `clientRequestId`.
 */
class T3EffectAdapter(
    private val machines: MachineService,
    private val transport: T3TransportPort,
) : EffectExecutor, Reconciler {
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun execute(effect: Effect): DispatchResult {
        val ceo = json.parseToJsonElement(effect.ceoJson).jsonObject
        val args = ceo["args"]?.jsonObject ?: return DispatchResult.Failed("missing args")
        val machineId = args["machine_id"]?.jsonPrimitive?.contentOrNull
            ?: return DispatchResult.Failed("missing machine_id")
        val target = machines.targetFor(machineId)
            ?: return DispatchResult.Failed("unknown machine $machineId")
        val reqId = effect.clientRequestId

        return when (effect.kind) {
            KIND_LAUNCH -> {
                val runtimeMode = args["runtime_mode"]?.jsonPrimitive?.contentOrNull ?: "approval-required"
                if (!target.modeLimit.allows(runtimeMode)) {
                    return DispatchResult.Failed("runtime_mode $runtimeMode exceeds machine limit ${target.modeLimit.wire}")
                }
                val title = args["title"]?.jsonPrimitive?.contentOrNull ?: "Untitled"
                val message = args["message"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val projectId = args["project_id"]?.jsonPrimitive?.contentOrNull
                when (val res = transport.launchThread(target, projectId, title, message, runtimeMode, reqId)) {
                    is Outcome.Success -> DispatchResult.Succeeded("thread:${res.value.threadId}")
                    is Outcome.Failure -> mapFailure(res.error)
                }
            }
            KIND_SEND -> {
                if (target.modeLimit == T3ModeLimit.READ_ONLY) {
                    return DispatchResult.Failed("machine is read_only")
                }
                val threadId = args["thread_id"]?.jsonPrimitive?.contentOrNull
                    ?: return DispatchResult.Failed("missing thread_id")
                val message = args["message"]?.jsonPrimitive?.contentOrNull
                    ?: return DispatchResult.Failed("missing message")
                val mode = args["mode"]?.jsonPrimitive?.contentOrNull ?: "auto"
                when (val res = transport.sendMessage(target, threadId, message, mode, reqId)) {
                    is Outcome.Success -> DispatchResult.Succeeded("run:${res.value}")
                    is Outcome.Failure -> mapFailure(res.error)
                }
            }
            KIND_INTERRUPT -> {
                if (target.modeLimit == T3ModeLimit.READ_ONLY) {
                    return DispatchResult.Failed("machine is read_only")
                }
                val threadId = args["thread_id"]?.jsonPrimitive?.contentOrNull
                    ?: return DispatchResult.Failed("missing thread_id")
                val runId = args["run_id"]?.jsonPrimitive?.contentOrNull
                    ?: return DispatchResult.Failed("t3.interrupt requires explicit run_id")
                val stop = args["stop"]?.jsonPrimitive?.booleanOrNull ?: false
                when (val res = transport.interruptRun(target, threadId, runId, stop, reqId)) {
                    is Outcome.Success -> DispatchResult.Succeeded("interrupted:$runId")
                    is Outcome.Failure -> mapFailure(res.error)
                }
            }
            else -> DispatchResult.Failed("unsupported T3 effect kind ${effect.kind}")
        }
    }

    override fun handles(kind: String): Boolean = kind == KIND_LAUNCH || kind == KIND_SEND || kind == KIND_INTERRUPT

    override suspend fun reconcile(effect: Effect): ReconcileResult {
        val ceo = json.parseToJsonElement(effect.ceoJson).jsonObject
        val args = ceo["args"]?.jsonObject ?: return ReconcileResult.UNKNOWN
        val machineId = args["machine_id"]?.jsonPrimitive?.contentOrNull ?: return ReconcileResult.UNKNOWN
        val target = machines.targetFor(machineId) ?: return ReconcileResult.FAILED
        return when (effect.kind) {
            KIND_SEND -> {
                val threadId = args["thread_id"]?.jsonPrimitive?.contentOrNull ?: return ReconcileResult.UNKNOWN
                when (val thread = transport.readThread(target, threadId)) {
                    is Outcome.Success -> {
                        if (thread.value.items.any { it.clientRequestId == effect.clientRequestId }) {
                            ReconcileResult.SUCCEEDED
                        } else {
                            ReconcileResult.UNKNOWN
                        }
                    }
                    is Outcome.Failure -> ReconcileResult.UNKNOWN
                }
            }
            KIND_INTERRUPT -> {
                val threadId = args["thread_id"]?.jsonPrimitive?.contentOrNull ?: return ReconcileResult.UNKNOWN
                val runId = args["run_id"]?.jsonPrimitive?.contentOrNull ?: return ReconcileResult.UNKNOWN
                when (val thread = transport.readThread(target, threadId)) {
                    is Outcome.Success -> {
                        if (thread.value.activeRunId != runId) ReconcileResult.SUCCEEDED else ReconcileResult.UNKNOWN
                    }
                    is Outcome.Failure -> ReconcileResult.UNKNOWN
                }
            }
            KIND_LAUNCH -> {
                val title = args["title"]?.jsonPrimitive?.contentOrNull ?: return ReconcileResult.UNKNOWN
                when (val list = transport.listThreads(target)) {
                    is Outcome.Success -> {
                        if (list.value.any { it.title == title }) ReconcileResult.SUCCEEDED else ReconcileResult.UNKNOWN
                    }
                    is Outcome.Failure -> ReconcileResult.UNKNOWN
                }
            }
            else -> ReconcileResult.UNKNOWN
        }
    }

    private fun mapFailure(error: KiraError): DispatchResult = when (error) {
        is KiraError.Network -> DispatchResult.Unknown(error.detail ?: "transport error")
        else -> DispatchResult.Failed(error.detail ?: "rejected")
    }

    companion object {
        const val KIND_LAUNCH = "t3.launch"
        const val KIND_SEND = "t3.send"
        const val KIND_INTERRUPT = "t3.interrupt"
    }
}

/**
 * T3 watcher & milestone-to-inbox monitor with persisted watch set and deduplication (T-R1-T3-06, AT-T3-06).
 */
class T3Monitor(
    private val store: KiraStore,
    private val projection: T3Projection,
    private val clock: KiraClock = KiraClock.System,
) {
    fun watch(machineId: String, threadId: String, spaceId: SpaceId) {
        store.t3.upsertWatch(machineId, threadId, spaceId.value)
    }

    fun unwatch(machineId: String, threadId: String) {
        store.t3.removeWatch(machineId, threadId)
    }

    /** Polls all watched machines and posts deduplicated inbox items (high priority for `needs_input`). */
    suspend fun pollWatchedMachines(): Int {
        val watches = store.t3.listWatches()
        val byMachine = watches.groupBy { it.machine_id }
        var posted = 0
        for ((machineId, machineWatches) in byMachine) {
            val watchByThread = machineWatches.associateBy { it.thread_id }
            val polled = projection.pollOnce(machineId)
            if (polled !is Outcome.Success) continue
            for (ev in polled.value.events) {
                val watch = watchByThread[ev.threadId] ?: continue
                if (ev.kind !in NOTIFIABLE_MILESTONES) continue
                val dedupeKey = "t3:$machineId:${ev.threadId}:${ev.eventId}"
                val priority = if (ev.kind == "needs_input") "high" else "normal"
                val title = when (ev.kind) {
                    "needs_input" -> "T3 thread needs your input"
                    "failed" -> "T3 run failed"
                    else -> "T3 run completed"
                }
                val inserted = store.notifications.postInboxItem(
                    spaceId = watch.space_id,
                    kind = "t3_milestone",
                    title = title,
                    body = ev.summary.take(200),
                    deepLink = "kira://machines/$machineId/threads/${ev.threadId}",
                    dedupeKey = dedupeKey,
                    priority = priority,
                )
                if (inserted) {
                    store.t3.upsertWatch(machineId, ev.threadId, watch.space_id, lastMilestone = ev.eventId)
                    store.notifications.logNotification(
                        category = "t3_milestone",
                        dedupeKey = dedupeKey,
                        scheduledAt = clock.nowMillis(),
                        deliveredAt = clock.nowMillis(),
                        redactedTitle = title,
                        deepLink = "kira://machines/$machineId/threads/${ev.threadId}",
                    )
                    posted++
                }
            }
        }
        return posted
    }

    companion object {
        private val NOTIFIABLE_MILESTONES = setOf("needs_input", "completed", "failed")
    }
}

/** Registers T3 read and control tools into [ToolRegistry] (T-R1-T3-04 & T-R1-T3-05). */
fun registerT3Tools(
    registry: ToolRegistry,
    summarizer: T3Summarizer,
    projection: T3Projection,
) {
    registry.register(object : KiraTool {
        override val name = "t3_status"
        override val description = "Get a multi-machine status table of connected T3 Code machines and threads."
        override val effectClass = EffectClass.EXTERNAL_READ
        override val scope = ToolScope.T3
        override val inputSchema = buildJsonObject { put("type", "object"); put("properties", buildJsonObject {}) }
        override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
            val table = summarizer.statusTableMarkdown()
            return ToolOutcome.Result(
                data = buildJsonObject { put("markdown", table) },
                displayText = table,
                tainted = true,
                taintSource = TaintSource.T3_TRANSCRIPT,
            )
        }
    })

    registry.register(object : KiraTool {
        override val name = "t3_read_changes"
        override val description = "Read incremental changes since the last checkpoint on a T3 thread with citations."
        override val effectClass = EffectClass.EXTERNAL_READ
        override val scope = ToolScope.T3
        override val inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("machine_id", buildJsonObject { put("type", "string") })
                put("thread_id", buildJsonObject { put("type", "string") })
            })
            put("required", JsonArray(listOf(JsonPrimitive("machine_id"), JsonPrimitive("thread_id"))))
        }
        override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
            val mid = args["machine_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val tid = args["thread_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (mid.isEmpty() || tid.isEmpty()) return ToolOutcome.Error("invalid_args", "machine_id and thread_id required")
            projection.syncThread(mid, tid)
            val delta = summarizer.summarizeChanges(mid, tid)
            return ToolOutcome.Result(
                data = buildJsonObject {
                    put("from_position", delta.fromPosition)
                    put("to_position", delta.toPosition)
                    put("bullets", JsonArray(delta.citedBullets.map(::JsonPrimitive)))
                },
                displayText = delta.citedBullets.ifEmpty { listOf("No new changes.") }.joinToString("\n"),
                tainted = true,
                taintSource = TaintSource.T3_TRANSCRIPT,
                provenanceRefs = delta.citations.map { "t3:$mid/$tid#$it" },
            )
        }
    })

    registry.register(object : KiraTool {
        override val name = "t3_launch"
        override val description = "Propose launching a new coding thread on a T3 machine (requires user approval)."
        override val effectClass = EffectClass.EXTERNAL_WRITE
        override val scope = ToolScope.T3
        override val inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("machine_id", buildJsonObject { put("type", "string") })
                put("project_id", buildJsonObject { put("type", "string") })
                put("title", buildJsonObject { put("type", "string") })
                put("message", buildJsonObject { put("type", "string") })
                put("runtime_mode", buildJsonObject { put("type", "string") })
            })
            put("required", JsonArray(listOf(JsonPrimitive("machine_id"), JsonPrimitive("title"), JsonPrimitive("message"))))
        }
        override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
            val mid = args["machine_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val title = args["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (mid.isEmpty() || title.isEmpty()) return ToolOutcome.Error("invalid_args", "machine_id and title required")
            return ToolOutcome.ProposedEffect(
                EffectRequest(ctx.spaceId, ctx.runId, T3EffectAdapter.KIND_LAUNCH, name, "$mid/$title", args),
                displaySummary = "Launch T3 thread \"$title\" on machine $mid",
            )
        }
    })

    registry.register(object : KiraTool {
        override val name = "t3_send"
        override val description = "Propose sending a message to an existing T3 thread (requires user approval)."
        override val effectClass = EffectClass.EXTERNAL_WRITE
        override val scope = ToolScope.T3
        override val inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("machine_id", buildJsonObject { put("type", "string") })
                put("thread_id", buildJsonObject { put("type", "string") })
                put("message", buildJsonObject { put("type", "string") })
                put("mode", buildJsonObject { put("type", "string") })
            })
            put("required", JsonArray(listOf(JsonPrimitive("machine_id"), JsonPrimitive("thread_id"), JsonPrimitive("message"))))
        }
        override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
            val mid = args["machine_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val tid = args["thread_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (mid.isEmpty() || tid.isEmpty()) return ToolOutcome.Error("invalid_args", "machine_id and thread_id required")
            return ToolOutcome.ProposedEffect(
                EffectRequest(ctx.spaceId, ctx.runId, T3EffectAdapter.KIND_SEND, name, "$mid/$tid", args),
                displaySummary = "Send message to T3 thread $tid on machine $mid",
            )
        }
    })

    registry.register(object : KiraTool {
        override val name = "t3_interrupt"
        override val description = "Propose interrupting a specific running runId on a T3 thread (requires user approval)."
        override val effectClass = EffectClass.EXTERNAL_WRITE
        override val scope = ToolScope.T3
        override val inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("machine_id", buildJsonObject { put("type", "string") })
                put("thread_id", buildJsonObject { put("type", "string") })
                put("run_id", buildJsonObject { put("type", "string") })
                put("stop", buildJsonObject { put("type", "boolean") })
            })
            put("required", JsonArray(listOf(JsonPrimitive("machine_id"), JsonPrimitive("thread_id"), JsonPrimitive("run_id"))))
        }
        override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
            val mid = args["machine_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val tid = args["thread_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val rid = args["run_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (mid.isEmpty() || tid.isEmpty() || rid.isEmpty()) {
                return ToolOutcome.Error("invalid_args", "machine_id, thread_id, and run_id are required")
            }
            return ToolOutcome.ProposedEffect(
                EffectRequest(ctx.spaceId, ctx.runId, T3EffectAdapter.KIND_INTERRUPT, name, "$mid/$tid/$rid", args),
                displaySummary = "Interrupt T3 run $rid on thread $tid",
            )
        }
    })
}
