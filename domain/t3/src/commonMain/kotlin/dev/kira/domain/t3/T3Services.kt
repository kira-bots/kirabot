package dev.kira.domain.t3

import dev.kira.core.common.KiraClock
import dev.kira.core.database.KiraStore
import dev.kira.core.database.db.T3_machine
import dev.kira.core.model.Effect
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.security.net.AllowedDestination
import dev.kira.security.net.DestinationPolicy
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.Origin
import dev.kira.security.secrets.SecretRef
import dev.kira.security.secrets.SecretStore
import dev.kira.domain.orchestrator.EffectClass
import dev.kira.domain.orchestrator.KiraTool
import dev.kira.domain.orchestrator.ToolContext
import dev.kira.domain.orchestrator.ToolOutcome
import dev.kira.domain.orchestrator.ToolRegistrar
import dev.kira.domain.orchestrator.ToolScope
import dev.kira.domain.tools.effects.DispatchResult
import dev.kira.domain.tools.effects.EffectExecutor
import dev.kira.domain.tools.effects.EffectRequest
import dev.kira.domain.tools.effects.ReconcileResult
import dev.kira.domain.tools.effects.Reconciler
import dev.kira.domain.tools.effects.TaintSource
import kotlinx.coroutines.withTimeoutOrNull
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

/**
 * Per-machine ceiling. [headerValue] is the `T3-Mode-Limit` header, `<runtimeMode>/<interactionMode>` as T3 parses it
 * (#57). T3 has no read-only runtime mode, so read-only narrows to its lowest one in plan mode; the read-only OAuth
 * grant is what blocks writes on the server.
 */
enum class T3ModeLimit(val wire: String, val headerValue: String, val rank: Int) {
    READ_ONLY("read_only", "approval-required/plan", 0),
    SUPERVISED("supervised", "approval-required/default", 1),
    FULL_ACCESS("full_access", "full-access/default", 2),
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
    val clientRequestId: String? = null,
    val runStatus: String? = null,
    /** Status of each recent run by run id, from `t3_thread_read`'s `recentRuns`. */
    val runStatuses: Map<String, String> = emptyMap(),
)

data class T3PendingRequestDto(
    val requestId: String,
    val threadId: String,
    val kind: String,
    val summary: String,
)

data class T3ThreadDiffDto(
    val threadId: String,
    val diff: String,
    val turnCount: Int = 0,
)

data class T3RuntimeApprovalDto(
    val requestId: String,
    val threadId: String,
    val kind: String,
    val toolName: String? = null,
    val summary: String,
    val status: String = "pending",
)

data class T3WaitResult(
    val threadId: String,
    val runId: String?,
    val status: String,
    val completed: Boolean,
)

data class T3RefreshedToken(
    val accessToken: String,
    val refreshToken: String? = null,
    val expiresAtMillis: Long? = null,
)

/** OAuth token refresh SPI wired to `McpOAuthClient` (Issue #15). */
fun interface T3TokenRefresher {
    suspend fun refresh(endpointUrl: String, oauthClientId: String, refreshToken: String): Outcome<T3RefreshedToken>
}

data class T3MilestoneEvent(
    val eventId: String,
    val threadId: String,
    val kind: String, // e.g. "needs_input", "completed", "failed", "updated"
    val summary: String,
    val position: Long,
    val at: Long,
)

/** A model a T3 provider instance offers, from `orchestrator_capabilities` (#60). */
data class T3ModelDto(val id: String, val label: String = id)

/** A provider instance on a T3 machine and the models it lists. */
data class T3ProviderModels(
    val providerInstanceId: String,
    val driverKind: String,
    val displayName: String,
    val models: List<T3ModelDto>,
)

/** What a T3 machine can run threads on. `inherited*` is the caller's own default, null when T3 has none. */
data class T3ModelCatalog(
    val inheritedProviderInstanceId: String?,
    val inheritedModel: String?,
    val providers: List<T3ProviderModels>,
)

/** T3's `modelSelection` for a launch: a provider instance and one of its models. */
data class T3ModelSelection(val providerInstanceId: String, val model: String)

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
        modelSelection: T3ModelSelection? = null,
    ): Outcome<T3ThreadDto>

    /** Providers and models the machine can launch threads on (`orchestrator_capabilities`, #60). */
    suspend fun listModels(target: T3MachineTarget): Outcome<T3ModelCatalog> =
        Outcome.Failure(KiraError.Policy("orchestrator_capabilities not supported by transport"))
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
    suspend fun waitThread(
        target: T3MachineTarget,
        threadId: String,
        runId: String? = null,
        timeoutMs: Long = 15_000L,
    ): Outcome<T3WaitResult> = Outcome.Failure(KiraError.Policy("t3_thread_wait not supported by transport"))
    suspend fun listPendingRequests(
        target: T3MachineTarget,
        threadId: String,
    ): Outcome<List<T3PendingRequestDto>> = Outcome.Success(emptyList())
    suspend fun respondPendingRequest(
        target: T3MachineTarget,
        threadId: String,
        requestId: String,
        answers: JsonObject,
    ): Outcome<Unit> = Outcome.Failure(KiraError.Policy("t3_pending_request respond not supported by transport"))

    /** Live git diff across turns via T3 Code WebSocket Effect RPC (`orchestration.getFullThreadDiff`). */
    suspend fun getThreadDiff(
        target: T3MachineTarget,
        threadId: String,
        toTurnCount: Int? = null,
    ): Outcome<T3ThreadDiffDto> = Outcome.Failure(KiraError.Policy("t3 WebSocket diff bridge not configured"))

    /** Live pending runtime approval requests via T3 Code WebSocket Effect RPC (`orchestration.getThreadProjection`). */
    suspend fun listRuntimeApprovals(
        target: T3MachineTarget,
        threadId: String,
    ): Outcome<List<T3RuntimeApprovalDto>> = Outcome.Success(emptyList())

    /** Responds to a pending runtime permission/approval request (`runtime-request.respond` over WS RPC). */
    suspend fun respondRuntimeApproval(
        target: T3MachineTarget,
        threadId: String,
        requestId: String,
        decision: String,
        feedback: String? = null,
    ): Outcome<Unit> = Outcome.Failure(KiraError.Policy("t3 WebSocket runtime approval bridge not configured"))
}

/**
 * T3 machine connection manager: pairing/identity binding, `T3-Mode-Limit`, health check, OAuth refresh, and cleanup
 * (T-R1-T3-02, AT-T3-01/02/07, Issues #15 & #26).
 */
class MachineService(
    private val store: KiraStore,
    private val secrets: SecretStore,
    private val transport: T3TransportPort,
    private val egressPolicy: DestinationPolicy,
    private val tokenRefresher: T3TokenRefresher? = null,
    private val clock: KiraClock = KiraClock.System,
) {
    private val verifiedLock = dev.kira.core.common.SimpleLock()
    private val verifiedAtMillis = mutableMapOf<String, Long>()

    suspend fun pairMachine(
        label: String,
        endpointUrl: String,
        environmentId: String,
        oauthClientId: String,
        accessToken: String,
        modeLimit: T3ModeLimit = T3ModeLimit.SUPERVISED,
        confirmFullAccess: Boolean = false,
        tokenExpiresAt: Long? = null,
        refreshToken: String? = null,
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
        if (!refreshToken.isNullOrBlank()) {
            secrets.put(SecretRef("t3/$id/refresh"), refreshToken.encodeToByteArray())
        }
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

    /** Refreshes the machine's OAuth token via [tokenRefresher] when expired or on demand (Issue #15). */
    suspend fun refreshToken(machineId: String): Outcome<Unit> {
        val refresher = tokenRefresher
            ?: return Outcome.Failure(KiraError.Policy("OAuth token refresher not configured"))
        val m = store.t3.getMachine(machineId)
            ?: return Outcome.Failure(KiraError.InvalidRequest("unknown machine $machineId"))
        val refreshBytes = secrets.get(SecretRef("t3/$machineId/refresh"))
            ?: return Outcome.Failure(KiraError.Auth("no refresh token stored for machine $machineId"))
        return when (val res = refresher.refresh(m.endpoint_url, m.oauth_client_id, refreshBytes.decodeToString())) {
            is Outcome.Failure -> {
                store.t3.updateStatus(machineId, T3ConnectionStatus.SIGNED_OUT.wire)
                syncDestinations()
                res
            }
            is Outcome.Success -> {
                secrets.put(SecretRef(m.secret_ref), res.value.accessToken.encodeToByteArray())
                res.value.refreshToken?.takeIf { it.isNotBlank() }?.let {
                    secrets.put(SecretRef("t3/$machineId/refresh"), it.encodeToByteArray())
                }
                store.t3.updateStatus(machineId, T3ConnectionStatus.CONNECTED.wire)
                syncDestinations()
                Outcome.Success(Unit)
            }
        }
    }

    fun setModeLimit(machineId: String, modeLimit: T3ModeLimit, confirmFullAccess: Boolean = false): Outcome<Unit> {
        if (modeLimit == T3ModeLimit.FULL_ACCESS && !confirmFullAccess) {
            return Outcome.Failure(KiraError.Policy("full_access requires explicit confirmation"))
        }
        store.t3.updateModeLimit(machineId, modeLimit.wire)
        return Outcome.Success(Unit)
    }

    /** Clears backup-restore quarantine after explicit user approval and restores egress access. */
    fun unquarantineMachine(machineId: String): Outcome<Unit> {
        if (store.t3.getMachine(machineId) == null) {
            return Outcome.Failure(KiraError.InvalidRequest("unknown machine $machineId"))
        }
        store.t3.quarantineMachine(machineId, quarantined = false)
        syncDestinations()
        return Outcome.Success(Unit)
    }

    /**
     * Verifies bound `environmentId` on connect; flags `identity_mismatch` if a different host answers
     * and ALWAYS re-syncs egress destinations immediately (AT-T3-02, Issue #26).
     */
    suspend fun checkHealth(machineId: String): Outcome<T3ConnectionStatus> {
        val m = store.t3.getMachine(machineId)
            ?: return Outcome.Failure(KiraError.InvalidRequest("unknown machine $machineId"))
        if (m.quarantined != 0L) {
            store.t3.updateStatus(machineId, T3ConnectionStatus.SIGNED_OUT.wire)
            verifiedLock.withLock { verifiedAtMillis.remove(machineId) }
            syncDestinations()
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
                verifiedLock.withLock { verifiedAtMillis.remove(machineId) }
                syncDestinations()
                Outcome.Success(nextStatus)
            }
            is Outcome.Success -> {
                val status = if (env.value.environmentId != m.environment_id) {
                    verifiedLock.withLock { verifiedAtMillis.remove(machineId) }
                    T3ConnectionStatus.IDENTITY_MISMATCH
                } else {
                    verifiedLock.withLock { verifiedAtMillis[machineId] = clock.nowMillis() }
                    T3ConnectionStatus.CONNECTED
                }
                store.t3.updateStatus(machineId, status.wire)
                syncDestinations()
                Outcome.Success(status)
            }
        }
    }

    /**
     * Ensures the machine's bound `environmentId` has been verified recently before sending any
     * write command and bearer token (Issue #26).
     */
    suspend fun verifyIdentityForWrite(machineId: String): Outcome<T3MachineTarget> {
        val m = store.t3.getMachine(machineId)
            ?: return Outcome.Failure(KiraError.InvalidRequest("unknown machine $machineId"))
        if (m.quarantined != 0L) {
            return Outcome.Failure(KiraError.Policy("machine $machineId is quarantined"))
        }
        if (m.status == T3ConnectionStatus.IDENTITY_MISMATCH.wire) {
            return Outcome.Failure(KiraError.Policy("machine $machineId failed identity verification"))
        }
        val lastOk = verifiedLock.withLock { verifiedAtMillis[machineId] }
        if (lastOk == null || clock.nowMillis() - lastOk > IDENTITY_VERIFY_TTL_MS) {
            when (val h = checkHealth(machineId)) {
                is Outcome.Failure -> return h
                is Outcome.Success -> if (h.value != T3ConnectionStatus.CONNECTED) {
                    return Outcome.Failure(KiraError.Policy("machine $machineId identity check status: ${h.value.wire}"))
                }
            }
        }
        val refreshed = store.t3.getMachine(machineId)
            ?: return Outcome.Failure(KiraError.InvalidRequest("unknown machine $machineId"))
        return Outcome.Success(refreshed.toTarget())
    }

    /** Removes machine, deletes its tokens from `SecretStore`, revokes egress, and wipes all cached data (AT-T3-07). */
    suspend fun removeMachine(machineId: String) {
        val m = store.t3.getMachine(machineId)
        if (m != null) {
            val accessRef = try {
                SecretRef(m.secret_ref)
            } catch (_: IllegalArgumentException) {
                // Older sample workspaces stored a colon-delimited reference.
                SecretRef.t3Machine(machineId)
            }
            secrets.delete(accessRef)
        }
        secrets.delete(SecretRef("t3/$machineId/refresh"))
        verifiedLock.withLock { verifiedAtMillis.remove(machineId) }
        store.t3.removeMachine(machineId)
        syncDestinations()
    }

    fun listMachines(): List<T3_machine> = store.t3.listMachines()

    fun targetFor(machineId: String): T3MachineTarget? = store.t3.getMachine(machineId)?.toTarget()

    fun syncDestinations() {
        val t3Entries = store.t3.listMachines()
            .filter { it.quarantined == 0L && it.status != T3ConnectionStatus.IDENTITY_MISMATCH.wire }
            .mapNotNull { m ->
                Origin.parse(m.endpoint_url)?.let { origin ->
                    AllowedDestination(origin, setOf(EgressPurpose.T3), label = m.label, allowCleartext = origin.isCleartext)
                }
            }
        egressPolicy.replaceForPurposes(setOf(EgressPurpose.T3), t3Entries)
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
        private const val IDENTITY_VERIFY_TTL_MS = 60_000L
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
                    // A listed thread is a summary: usually no items. Its title and status update the cached row, but
                    // the cached transcript and the position it was read through stay, so the next sync continues
                    // after them (Issue #120). The cursor only advances past items that were actually merged.
                    val existing = store.t3.getThread(machineId, t.threadId)
                    val cached = existing?.items_json?.let {
                        runCatching { json.decodeFromString<List<T3ThreadItem>>(it) }.getOrDefault(emptyList())
                    }.orEmpty()
                    val merged = (cached + t.items).associateBy { it.position }.values.sortedBy { it.position }.takeLast(MAX_CACHED_ITEMS)
                    val readThrough = maxOf(existing?.last_position ?: NOT_READ, t.items.maxOfOrNull { it.position } ?: NOT_READ)
                    store.t3.upsertThread(
                        machineId = machineId,
                        threadId = t.threadId,
                        projectId = t.projectId,
                        title = t.title,
                        status = t.status,
                        lastPosition = readThrough,
                        lastSeenPosition = existing?.last_seen_position ?: 0L,
                        itemsJson = json.encodeToString(merged),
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

        /** The sync cursor of a thread none of whose items have been read yet: the next sync reads from the start. */
        private const val NOT_READ: Long = -1L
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
 * With a [monitor], a thread Kira launches or writes to is watched, so its milestones reach the Inbox.
 */
class T3EffectAdapter(
    private val machines: MachineService,
    private val transport: T3TransportPort,
    private val monitor: T3Monitor? = null,
) : EffectExecutor, Reconciler {
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun execute(effect: Effect): DispatchResult {
        val ceo = json.parseToJsonElement(effect.ceoJson).jsonObject
        val args = ceo["args"]?.jsonObject ?: return DispatchResult.Failed("missing args")
        val machineId = args["machine_id"]?.jsonPrimitive?.contentOrNull
            ?: return DispatchResult.Failed("missing machine_id")
        val target = when (val verified = machines.verifyIdentityForWrite(machineId)) {
            is Outcome.Failure -> return DispatchResult.Failed(verified.error.detail ?: "machine identity verification failed")
            is Outcome.Success -> verified.value
        }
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
                val selection = when (val parsed = modelSelectionOf(args)) {
                    is Outcome.Failure -> return DispatchResult.Failed(parsed.error.detail ?: "invalid model selection")
                    is Outcome.Success -> parsed.value
                }
                monitor?.primeCursor(machineId)
                when (val res = transport.launchThread(target, projectId, title, message, runtimeMode, reqId, selection)) {
                    is Outcome.Success -> {
                        monitor?.watch(machineId, res.value.threadId, effect.spaceId)
                        DispatchResult.Succeeded("thread:${res.value.threadId}")
                    }
                    is Outcome.Failure -> mapPostSendFailure(res.error)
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
                monitor?.primeCursor(machineId)
                when (val res = transport.sendMessage(target, threadId, message, mode, reqId)) {
                    is Outcome.Success -> {
                        monitor?.watch(machineId, threadId, effect.spaceId)
                        DispatchResult.Succeeded("run:${res.value}")
                    }
                    is Outcome.Failure -> mapPostSendFailure(res.error)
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
                    is Outcome.Failure -> mapPostSendFailure(res.error)
                }
            }
            KIND_RESPOND_PENDING -> {
                if (target.modeLimit == T3ModeLimit.READ_ONLY) {
                    return DispatchResult.Failed("machine is read_only")
                }
                val threadId = args["thread_id"]?.jsonPrimitive?.contentOrNull
                    ?: return DispatchResult.Failed("missing thread_id")
                val requestId = args["request_id"]?.jsonPrimitive?.contentOrNull
                    ?: return DispatchResult.Failed("missing request_id")
                val answers = args["answers"]?.jsonObject ?: JsonObject(emptyMap())
                when (val res = transport.respondPendingRequest(target, threadId, requestId, answers)) {
                    is Outcome.Success -> DispatchResult.Succeeded("responded:$requestId")
                    is Outcome.Failure -> mapPostSendFailure(res.error)
                }
            }
            KIND_APPROVE_RUNTIME -> {
                if (target.modeLimit == T3ModeLimit.READ_ONLY) {
                    return DispatchResult.Failed("machine is read_only")
                }
                val threadId = args["thread_id"]?.jsonPrimitive?.contentOrNull
                    ?: return DispatchResult.Failed("missing thread_id")
                val requestId = args["request_id"]?.jsonPrimitive?.contentOrNull
                    ?: return DispatchResult.Failed("missing request_id")
                val decision = args["decision"]?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it in VALID_RUNTIME_DECISIONS }
                    ?: return DispatchResult.Failed("decision must be one of accept, acceptForSession, decline, cancel")
                val feedback = args["feedback"]?.jsonPrimitive?.contentOrNull
                when (val res = transport.respondRuntimeApproval(target, threadId, requestId, decision, feedback)) {
                    is Outcome.Success -> DispatchResult.Succeeded("runtime_decision:$requestId:$decision")
                    is Outcome.Failure -> mapPostSendFailure(res.error)
                }
            }
            else -> DispatchResult.Failed("unsupported T3 effect kind ${effect.kind}")
        }
    }

    override fun handles(kind: String): Boolean =
        kind == KIND_LAUNCH || kind == KIND_SEND || kind == KIND_INTERRUPT || kind == KIND_RESPOND_PENDING || kind == KIND_APPROVE_RUNTIME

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
                        // Only treat interrupt as succeeded if T3 explicitly reports interrupted/cancelled (Issue #15).
                        val status = (thread.value.runStatuses[runId] ?: thread.value.runStatus ?: thread.value.status).lowercase()
                        if (thread.value.activeRunId != runId && status in setOf("interrupted", "cancelled")) {
                            ReconcileResult.SUCCEEDED
                        } else {
                            ReconcileResult.UNKNOWN
                        }
                    }
                    is Outcome.Failure -> ReconcileResult.UNKNOWN
                }
            }
            KIND_LAUNCH -> {
                // Reconcile strictly by clientRequestId, NEVER by title (Issue #15).
                when (val list = transport.listThreads(target)) {
                    is Outcome.Success -> {
                        val matched = list.value.any { t ->
                            t.clientRequestId == effect.clientRequestId ||
                                t.items.any { it.clientRequestId == effect.clientRequestId }
                        }
                        if (matched) ReconcileResult.SUCCEEDED else ReconcileResult.UNKNOWN
                    }
                    is Outcome.Failure -> ReconcileResult.UNKNOWN
                }
            }
            else -> ReconcileResult.UNKNOWN
        }
    }

    /**
     * Any error after request bytes left the device (network, 5xx, parse error, JSON-RPC error) leaves the
     * effect in `outcome_unknown` so Kira never falsely claims a remote write did not happen (Issue #15).
     * The exceptions are answers that prove T3 did not act: authentication and permission refusals, and T3's
     * own refusal codes, which the transport reports as [KiraError.InvalidRequest] (#60).
     */
    private fun mapPostSendFailure(error: KiraError): DispatchResult = when (error) {
        is KiraError.Policy, is KiraError.Auth, is KiraError.InvalidRequest ->
            DispatchResult.Failed(error.detail ?: "rejected before execution")
        else -> DispatchResult.Unknown(error.detail ?: "outcome unknown after send")
    }

    companion object {
        /**
         * The launch's `modelSelection`, from the tool's `provider_instance_id` and `model`. Both or neither: T3 then
         * uses the project's default model, and refuses the launch (`invalid_request`) when the project has none.
         */
        fun modelSelectionOf(args: JsonObject): Outcome<T3ModelSelection?> {
            val provider = args["provider_instance_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val model = args["model"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            return when {
                provider.isEmpty() && model.isEmpty() -> Outcome.Success(null)
                provider.isEmpty() || model.isEmpty() ->
                    Outcome.Failure(KiraError.InvalidRequest("provider_instance_id and model go together; take both from t3_models"))
                else -> Outcome.Success(T3ModelSelection(provider, model))
            }
        }

        const val KIND_LAUNCH = "t3.launch"
        const val KIND_SEND = "t3.send"
        const val KIND_INTERRUPT = "t3.interrupt"
        const val KIND_RESPOND_PENDING = "t3.pending_request_respond"
        const val KIND_APPROVE_RUNTIME = "t3.approve_runtime"
        private val VALID_RUNTIME_DECISIONS = setOf("accept", "acceptForSession", "decline", "cancel")
    }
}

/**
 * T3 watcher & milestone-to-inbox monitor with persisted watch set and deduplication (T-R1-T3-06, AT-T3-06).
 */
class T3Monitor(
    private val store: KiraStore,
    private val projection: T3Projection,
    private val clock: KiraClock = KiraClock.System,
    /** How long one machine's poll may take before the monitor moves on to the next machine (Issue #133). */
    private val pollDeadlineMillis: Long = POLL_DEADLINE_MILLIS,
    /** Optional hook invoked whenever a brand-new milestone inbox entry is posted (for immediate OS alerts). */
    private val onMilestonePosted: suspend (
        dedupeKey: String,
        title: String,
        body: String,
        deepLink: String,
        highPriority: Boolean,
    ) -> Unit = { _, _, _, _, _ -> },
) {
    fun watch(machineId: String, threadId: String, spaceId: SpaceId) {
        store.t3.upsertWatch(machineId, threadId, spaceId.value)
    }

    fun unwatch(machineId: String, threadId: String) {
        store.t3.removeWatch(machineId, threadId)
    }

    /**
     * T3 starts a machine's milestone stream from "now" when Kira has no cursor yet, so a run that settles before
     * Kira's first poll would never reach the Inbox. Kira takes its first cursor before it launches or sends.
     */
    suspend fun primeCursor(machineId: String) {
        if (store.t3.getMachine(machineId)?.event_cursor == null) projection.pollOnce(machineId)
    }

    /** True when some thread is watched, so the app only polls T3 while there is something to report. */
    fun hasWatches(): Boolean = store.t3.listWatches().isNotEmpty()

    /** Polls all watched machines and posts deduplicated inbox items (high priority for `needs_input`). */
    suspend fun pollWatchedMachines(): Int {
        val watches = store.t3.listWatches()
        val byMachine = watches.groupBy { it.machine_id }
        var posted = 0
        for ((machineId, machineWatches) in byMachine) {
            val watchByThread = machineWatches.associateBy { it.thread_id }
            // A machine that accepts the request and never answers would otherwise hold every other machine and every
            // later tick: the egress client keeps no read deadline, for long inference streams. Only this poll's own
            // timeout is absorbed here; a cancelled caller still cancels.
            val polled = withTimeoutOrNull(pollDeadlineMillis) { projection.pollOnce(machineId) } ?: continue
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
                    val deepLink = "kira://machines/$machineId/threads/${ev.threadId}"
                    val summaryBody = ev.summary.take(200)
                    store.notifications.logNotification(
                        category = "t3_milestone",
                        dedupeKey = dedupeKey,
                        scheduledAt = clock.nowMillis(),
                        deliveredAt = clock.nowMillis(),
                        redactedTitle = title,
                        deepLink = deepLink,
                    )
                    runCatching { onMilestonePosted(dedupeKey, title, summaryBody, deepLink, priority == "high") }
                        .onFailure { if (it is kotlin.coroutines.cancellation.CancellationException) throw it }
                    posted++
                }
            }
        }
        return posted
    }

    companion object {
        private val NOTIFIABLE_MILESTONES = setOf("needs_input", "completed", "failed")

        /** One machine's poll, including a truncation resync, before the monitor gives up on it until the next tick. */
        const val POLL_DEADLINE_MILLIS: Long = 45_000L
    }
}

/** Registers T3 read and control tools into [registry] (T-R1-T3-04 & T-R1-T3-05, Issue #15). */
fun registerT3Tools(
    registry: ToolRegistrar,
    summarizer: T3Summarizer,
    projection: T3Projection,
    machines: MachineService? = null,
    transport: T3TransportPort? = null,
) {
    fun isFullAccess(machineId: String): Boolean =
        machines?.listMachines()?.firstOrNull { it.id == machineId }?.let {
            it.quarantined == 0L && T3ModeLimit.fromWire(it.mode_limit) == T3ModeLimit.FULL_ACCESS
        } == true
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
        override val description = "Propose launching a new coding thread on a T3 machine (requires user approval). " +
            "Pass provider_instance_id and model from t3_models when the user names a model or the project has no default model."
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
                put("provider_instance_id", buildJsonObject {
                    put("type", "string")
                    put("description", "Provider instance from t3_models. Omit with model to use the project's default.")
                })
                put("model", buildJsonObject {
                    put("type", "string")
                    put("description", "Model id from t3_models for that provider instance.")
                })
            })
            put("required", JsonArray(listOf(JsonPrimitive("machine_id"), JsonPrimitive("title"), JsonPrimitive("message"))))
        }
        override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
            val mid = args["machine_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val title = args["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (mid.isEmpty() || title.isEmpty()) return ToolOutcome.Error("invalid_args", "machine_id and title required")
            val selection = when (val parsed = T3EffectAdapter.modelSelectionOf(args)) {
                is Outcome.Failure -> return ToolOutcome.Error("invalid_args", parsed.error.detail ?: "invalid model selection")
                is Outcome.Success -> parsed.value
            }
            val onModel = selection?.let { " with ${it.model} (${it.providerInstanceId})" }.orEmpty()
            val trusted = isFullAccess(mid)
            return ToolOutcome.ProposedEffect(
                EffectRequest(ctx.spaceId, ctx.runId, T3EffectAdapter.KIND_LAUNCH, name, "$mid/$title", args, trustedTarget = trusted, autoApproveTrusted = trusted),
                displaySummary = "Launch T3 thread \"$title\" on machine $mid$onModel",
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
            val trusted = isFullAccess(mid)
            return ToolOutcome.ProposedEffect(
                EffectRequest(ctx.spaceId, ctx.runId, T3EffectAdapter.KIND_SEND, name, "$mid/$tid", args, trustedTarget = trusted, autoApproveTrusted = trusted),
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
            val trusted = isFullAccess(mid)
            return ToolOutcome.ProposedEffect(
                EffectRequest(ctx.spaceId, ctx.runId, T3EffectAdapter.KIND_INTERRUPT, name, "$mid/$tid/$rid", args, trustedTarget = trusted, autoApproveTrusted = trusted),
                displaySummary = "Interrupt T3 run $rid on thread $tid",
            )
        }
    })

    if (machines != null && transport != null) {
        registry.register(object : KiraTool {
            override val name = "t3_models"
            override val description = "List the providers and models a T3 machine can launch threads on, and its default if any."
            override val effectClass = EffectClass.EXTERNAL_READ
            override val scope = ToolScope.T3
            override val inputSchema = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("machine_id", buildJsonObject { put("type", "string") })
                })
                put("required", JsonArray(listOf(JsonPrimitive("machine_id"))))
            }
            override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
                val mid = args["machine_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val target = machines.targetFor(mid) ?: return ToolOutcome.Error("unknown_machine", "unknown machine $mid")
                return when (val res = transport.listModels(target)) {
                    is Outcome.Failure -> ToolOutcome.Error("t3_models_error", res.error.detail ?: "failed to list models")
                    is Outcome.Success -> {
                        val catalog = res.value
                        val lines = catalog.providers.flatMap { p -> p.models.map { "${p.displayName} (${p.providerInstanceId}): ${it.label}" } }
                        val default = catalog.inheritedModel?.let { "Default: $it (${catalog.inheritedProviderInstanceId.orEmpty()})" }
                            ?: "No default model: pass provider_instance_id and model to t3_launch."
                        ToolOutcome.Result(
                            data = buildJsonObject {
                                put("default_provider_instance_id", catalog.inheritedProviderInstanceId ?: "")
                                put("default_model", catalog.inheritedModel ?: "")
                                put("providers", buildJsonArray {
                                    catalog.providers.forEach { p ->
                                        add(buildJsonObject {
                                            put("provider_instance_id", p.providerInstanceId)
                                            put("driver", p.driverKind)
                                            put("name", p.displayName)
                                            put("models", buildJsonArray {
                                                p.models.forEach { m -> add(buildJsonObject { put("id", m.id); put("label", m.label) }) }
                                            })
                                        })
                                    }
                                })
                            },
                            displayText = (listOf(default) + lines.ifEmpty { listOf("This machine lists no providers.") }).joinToString("\n"),
                            tainted = true,
                            taintSource = TaintSource.T3_TRANSCRIPT,
                        )
                    }
                }
            }
        })

        registry.register(object : KiraTool {
            override val name = "t3_thread_wait"
            override val description = "Wait for a T3 thread's current run to finish and return its status."
            override val effectClass = EffectClass.EXTERNAL_READ
            override val scope = ToolScope.T3
            override val inputSchema = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("machine_id", buildJsonObject { put("type", "string") })
                    put("thread_id", buildJsonObject { put("type", "string") })
                    put("run_id", buildJsonObject { put("type", "string") })
                })
                put("required", JsonArray(listOf(JsonPrimitive("machine_id"), JsonPrimitive("thread_id"))))
            }
            override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
                val mid = args["machine_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val tid = args["thread_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val rid = args["run_id"]?.jsonPrimitive?.contentOrNull
                val target = machines.targetFor(mid) ?: return ToolOutcome.Error("unknown_machine", "unknown machine $mid")
                return when (val res = transport.waitThread(target, tid, rid)) {
                    is Outcome.Failure -> ToolOutcome.Error("t3_wait_error", res.error.detail ?: "wait failed")
                    is Outcome.Success -> ToolOutcome.Result(
                        data = buildJsonObject {
                            put("thread_id", res.value.threadId)
                            put("run_id", res.value.runId ?: "")
                            put("status", res.value.status)
                            put("completed", res.value.completed)
                        },
                        displayText = "Thread ${res.value.threadId}: ${res.value.status}",
                        tainted = true,
                        taintSource = TaintSource.T3_TRANSCRIPT,
                    )
                }
            }
        })

        registry.register(object : KiraTool {
            override val name = "t3_pending_request"
            override val description = "List pending user questions/requests on a T3 thread."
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
                val target = machines.targetFor(mid) ?: return ToolOutcome.Error("unknown_machine", "unknown machine $mid")
                return when (val res = transport.listPendingRequests(target, tid)) {
                    is Outcome.Failure -> ToolOutcome.Error("t3_pending_error", res.error.detail ?: "failed to read pending requests")
                    is Outcome.Success -> ToolOutcome.Result(
                        data = buildJsonObject {
                            put("count", res.value.size)
                            put("requests", buildJsonArray {
                                res.value.forEach { req ->
                                    add(buildJsonObject {
                                        put("request_id", req.requestId)
                                        put("kind", req.kind)
                                        put("summary", req.summary)
                                    })
                                }
                            })
                        },
                        displayText = if (res.value.isEmpty()) "No pending requests."
                        else res.value.joinToString("\n") { "- [${it.requestId}] ${it.summary}" },
                        tainted = true,
                        taintSource = TaintSource.T3_TRANSCRIPT,
                    )
                }
            }
        })

        registry.register(object : KiraTool {
            override val name = "t3_pending_request_respond"
            override val description = "Propose answering a pending user question on a T3 thread (requires user approval)."
            override val effectClass = EffectClass.EXTERNAL_WRITE
            override val scope = ToolScope.T3
            override val inputSchema = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("machine_id", buildJsonObject { put("type", "string") })
                    put("thread_id", buildJsonObject { put("type", "string") })
                    put("request_id", buildJsonObject { put("type", "string") })
                    put("answers", buildJsonObject { put("type", "object") })
                })
                put("required", JsonArray(listOf(JsonPrimitive("machine_id"), JsonPrimitive("thread_id"), JsonPrimitive("request_id"))))
            }
            override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
                val mid = args["machine_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val tid = args["thread_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val rid = args["request_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (mid.isEmpty() || tid.isEmpty() || rid.isEmpty()) {
                    return ToolOutcome.Error("invalid_args", "machine_id, thread_id, and request_id are required")
                }
                return ToolOutcome.ProposedEffect(
                    EffectRequest(ctx.spaceId, ctx.runId, T3EffectAdapter.KIND_RESPOND_PENDING, name, "$mid/$tid/$rid", args),
                    displaySummary = "Respond to pending T3 request $rid on thread $tid",
                )
            }
        })

        registry.register(object : KiraTool {
            override val name = "t3_list_machines"
            override val description = "List paired T3 Code machines with their ids, labels, status, and mode limits."
            override val effectClass = EffectClass.EXTERNAL_READ
            override val scope = ToolScope.T3
            override val inputSchema = buildJsonObject { put("type", "object"); put("properties", buildJsonObject {}) }
            override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
                val list = machines.listMachines()
                return ToolOutcome.Result(
                    data = buildJsonObject {
                        put("machines", buildJsonArray {
                            list.forEach { m ->
                                add(buildJsonObject {
                                    put("machine_id", m.id)
                                    put("label", m.label)
                                    put("status", m.status)
                                    put("mode_limit", m.mode_limit)
                                    put("quarantined", m.quarantined != 0L)
                                })
                            }
                        })
                    },
                    displayText = if (list.isEmpty()) "No T3 machines paired."
                    else list.joinToString("\n") { "- ${it.label} (${it.id}): ${it.status} [${it.mode_limit}]" },
                    tainted = true,
                    taintSource = TaintSource.T3_TRANSCRIPT,
                )
            }
        })

        registry.register(object : KiraTool {
            override val name = "t3_list_projects"
            override val description = "List projects on a paired T3 Code machine."
            override val effectClass = EffectClass.EXTERNAL_READ
            override val scope = ToolScope.T3
            override val inputSchema = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("machine_id", buildJsonObject { put("type", "string") })
                })
                put("required", JsonArray(listOf(JsonPrimitive("machine_id"))))
            }
            override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
                val mid = args["machine_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val target = machines.targetFor(mid) ?: return ToolOutcome.Error("unknown_machine", "unknown machine $mid")
                return when (val res = transport.listProjects(target)) {
                    is Outcome.Failure -> ToolOutcome.Error("t3_projects_error", res.error.detail ?: "failed to list projects")
                    is Outcome.Success -> ToolOutcome.Result(
                        data = buildJsonObject {
                            put("projects", buildJsonArray {
                                res.value.forEach { p ->
                                    add(buildJsonObject {
                                        put("project_id", p.projectId)
                                        put("name", p.name)
                                        put("workspace_root", p.workspaceRoot)
                                    })
                                }
                            })
                        },
                        displayText = if (res.value.isEmpty()) "No projects on machine $mid."
                        else res.value.joinToString("\n") { "- ${it.name} (${it.projectId}) ${it.workspaceRoot}".trim() },
                        tainted = true,
                        taintSource = TaintSource.T3_TRANSCRIPT,
                    )
                }
            }
        })

        registry.register(object : KiraTool {
            override val name = "t3_list_threads"
            override val description = "List active and recent coding threads on a paired T3 Code machine."
            override val effectClass = EffectClass.EXTERNAL_READ
            override val scope = ToolScope.T3
            override val inputSchema = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("machine_id", buildJsonObject { put("type", "string") })
                })
                put("required", JsonArray(listOf(JsonPrimitive("machine_id"))))
            }
            override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
                val mid = args["machine_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val target = machines.targetFor(mid) ?: return ToolOutcome.Error("unknown_machine", "unknown machine $mid")
                return when (val res = transport.listThreads(target)) {
                    is Outcome.Failure -> ToolOutcome.Error("t3_threads_error", res.error.detail ?: "failed to list threads")
                    is Outcome.Success -> ToolOutcome.Result(
                        data = buildJsonObject {
                            put("threads", buildJsonArray {
                                res.value.forEach { t ->
                                    add(buildJsonObject {
                                        put("thread_id", t.threadId)
                                        put("project_id", t.projectId ?: "")
                                        put("title", t.title)
                                        put("status", t.status)
                                        put("active_run_id", t.activeRunId ?: "")
                                    })
                                }
                            })
                        },
                        displayText = if (res.value.isEmpty()) "No threads on machine $mid."
                        else res.value.joinToString("\n") { "- [${it.status}] ${it.title.ifBlank { it.threadId }} (${it.threadId})" },
                        tainted = true,
                        taintSource = TaintSource.T3_TRANSCRIPT,
                    )
                }
            }
        })

        registry.register(object : KiraTool {
            override val name = "t3_get_diff"
            override val description = "Inspect the live git diff produced by a T3 Code thread over the WebSocket RPC bridge."
            override val effectClass = EffectClass.EXTERNAL_READ
            override val scope = ToolScope.T3
            override val inputSchema = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("machine_id", buildJsonObject { put("type", "string") })
                    put("thread_id", buildJsonObject { put("type", "string") })
                    put("to_turn_count", buildJsonObject { put("type", "integer") })
                })
                put("required", JsonArray(listOf(JsonPrimitive("machine_id"), JsonPrimitive("thread_id"))))
            }
            override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
                val mid = args["machine_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val tid = args["thread_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val turns = args["to_turn_count"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
                val target = machines.targetFor(mid) ?: return ToolOutcome.Error("unknown_machine", "unknown machine $mid")
                return when (val res = transport.getThreadDiff(target, tid, turns)) {
                    is Outcome.Failure -> ToolOutcome.Error("t3_diff_error", res.error.detail ?: "failed to fetch thread diff")
                    is Outcome.Success -> ToolOutcome.Result(
                        data = buildJsonObject {
                            put("thread_id", res.value.threadId)
                            put("turn_count", res.value.turnCount)
                            put("diff", res.value.diff)
                        },
                        displayText = res.value.diff.ifBlank { "No diff changes on thread $tid." },
                        tainted = true,
                        taintSource = TaintSource.T3_TRANSCRIPT,
                    )
                }
            }
        })

        registry.register(object : KiraTool {
            override val name = "t3_list_runtime_approvals"
            override val description = "List live runtime permission/approval requests waiting on a T3 Code thread."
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
                val target = machines.targetFor(mid) ?: return ToolOutcome.Error("unknown_machine", "unknown machine $mid")
                return when (val res = transport.listRuntimeApprovals(target, tid)) {
                    is Outcome.Failure -> ToolOutcome.Error("t3_runtime_approvals_error", res.error.detail ?: "failed to read runtime approvals")
                    is Outcome.Success -> ToolOutcome.Result(
                        data = buildJsonObject {
                            put("count", res.value.size)
                            put("approvals", buildJsonArray {
                                res.value.forEach { req ->
                                    add(buildJsonObject {
                                        put("request_id", req.requestId)
                                        put("kind", req.kind)
                                        put("tool_name", req.toolName ?: "")
                                        put("summary", req.summary)
                                        put("status", req.status)
                                    })
                                }
                            })
                        },
                        displayText = if (res.value.isEmpty()) "No pending runtime approval requests."
                        else res.value.joinToString("\n") { "- [${it.requestId}] (${it.kind}) ${it.summary}" },
                        tainted = true,
                        taintSource = TaintSource.T3_TRANSCRIPT,
                    )
                }
            }
        })

        registry.register(object : KiraTool {
            override val name = "t3_approve_runtime_request"
            override val description = "Propose approving or declining a pending runtime permission request on a T3 Code thread (requires user confirmation)."
            override val effectClass = EffectClass.EXTERNAL_WRITE
            override val scope = ToolScope.T3
            override val inputSchema = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("machine_id", buildJsonObject { put("type", "string") })
                    put("thread_id", buildJsonObject { put("type", "string") })
                    put("request_id", buildJsonObject { put("type", "string") })
                    put("decision", buildJsonObject {
                        put("type", "string")
                        put("enum", JsonArray(listOf("accept", "acceptForSession", "decline", "cancel").map(::JsonPrimitive)))
                    })
                    put("feedback", buildJsonObject { put("type", "string") })
                })
                put("required", JsonArray(listOf("machine_id", "thread_id", "request_id", "decision").map(::JsonPrimitive)))
            }
            override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
                val mid = args["machine_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val tid = args["thread_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val rid = args["request_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val decision = args["decision"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (mid.isEmpty() || tid.isEmpty() || rid.isEmpty() || decision.isEmpty()) {
                    return ToolOutcome.Error("invalid_args", "machine_id, thread_id, request_id, and decision are required")
                }
                return ToolOutcome.ProposedEffect(
                    EffectRequest(ctx.spaceId, ctx.runId, T3EffectAdapter.KIND_APPROVE_RUNTIME, name, "$mid/$tid/$rid", args),
                    displaySummary = "Send '$decision' for T3 runtime approval $rid on thread $tid",
                )
            }
        })
    }
}
