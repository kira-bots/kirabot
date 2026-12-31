package dev.kira.domain.tools.effects

import dev.kira.core.common.KiraClock
import dev.kira.core.common.SimpleLock
import dev.kira.security.crypto.CanonicalJson
import dev.kira.security.crypto.Sha256
import dev.kira.core.database.KiraStore
import dev.kira.core.database.StoreConflictException
import dev.kira.core.database.storeDispatcher
import dev.kira.core.database.toModel
import dev.kira.core.model.Effect
import dev.kira.core.model.EffectId
import dev.kira.core.model.EffectState
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.model.RunId
import dev.kira.core.model.SpaceId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlin.coroutines.cancellation.CancellationException

/** What a tool asks to do to the outside world (architecture §6.4). */
data class EffectRequest(
    val spaceId: SpaceId,
    val runId: RunId?,
    /** The effect class, for example `t3.send_message` or `mcp.call`. */
    val kind: String,
    /** The tool that proposes the effect; standing rules match on it. */
    val tool: String,
    /** What the effect acts on, for example `machine/thread` or `server/tool`. */
    val target: String,
    /** The exact payload. Numbers must be integers; fractional values go as strings (RFC 8785 subset). */
    val args: JsonObject,
    /** The effect this one replaces, for a re-proposal after expiry or an unknown outcome. */
    val supersedes: EffectId? = null,
    /**
     * True only when the target belongs to an MCP server the user explicitly marked Trusted
     * (or a paired T3 machine with explicit `FULL_ACCESS`), allowing standing rules to hold across
     * chained calls and user-attached screenshots without repeated `TAINTED_RUN` HITL prompts.
     */
    val trustedTarget: Boolean = false,
    /**
     * When true alongside [trustedTarget], pre-approves the audited effect without requiring a prior
     * standing rule (used for attachment uploads to a user-trusted T3/MCP server).
     */
    val autoApproveTrusted: Boolean = false,
)

/** Why the user must decide. Shown on the approval sheet. */
enum class ApprovalReason {
    /** Every external write needs approval unless a standing rule covers it. */
    EXTERNAL_WRITE,

    /** Untrusted content entered the run, so standing rules do not apply (architecture §6.6). */
    TAINTED_RUN,
}

sealed interface Proposal {
    val effect: Effect

    data class NeedsApproval(override val effect: Effect, val reason: ApprovalReason) : Proposal

    /** A standing rule approved it; it can be dispatched now. */
    data class PreApproved(override val effect: Effect, val standingRuleId: String) : Proposal
}

/** An effect waiting on the approval sheet. */
data class PendingApproval(
    val effect: Effect,
    val args: JsonObject,
    val reason: ApprovalReason,
    val expiresAt: Long,
)

/** The executor's answer. Only a trustworthy receipt counts as success or failure. */
sealed interface DispatchResult {
    data class Succeeded(val receipt: String? = null) : DispatchResult

    /** The target definitely refused or did not apply the write. */
    data class Failed(val reason: String) : DispatchResult

    /** No trustworthy receipt (timeout, broken connection): the effect becomes `outcome_unknown`. */
    data class Unknown(val reason: String) : DispatchResult
}

/** Performs one approved effect. Receives the effect with its `clientRequestId` for target-side dedupe. */
fun interface EffectExecutor {
    suspend fun execute(effect: Effect): DispatchResult
}

enum class ReconcileResult { SUCCEEDED, FAILED, UNKNOWN }

/** Finds out, per adapter, whether an `outcome_unknown` effect happened (architecture §6.5). */
interface Reconciler {
    fun handles(kind: String): Boolean

    suspend fun reconcile(effect: Effect): ReconcileResult
}

/**
 * Proposing effects and watching their state. This is all the voice session and the orchestrator get: it has
 * no way to approve (ADR-013, AT-LIVE-04).
 */
interface EffectProposer {
    suspend fun propose(request: EffectRequest): Outcome<Proposal>

    fun effect(id: EffectId): Flow<Effect?>
}

/**
 * Proposing effects and dispatching already pre-approved ones (ADR-013).
 * Exposes no approval methods; only [ApprovalSheet] can approve effects.
 */
interface EffectGateway : EffectProposer {
    suspend fun dispatch(id: EffectId, executor: EffectExecutor): Outcome<Effect>
}

/** The only approver: the approval sheet in the UI. */
interface ApprovalSheet {
    fun pending(spaceId: SpaceId): Flow<List<PendingApproval>>

    suspend fun approve(id: EffectId): Outcome<Effect>

    suspend fun deny(id: EffectId): Outcome<Effect>

    /** Approves and adds a standing rule for this tool and target. Refused for tainted effects. */
    suspend fun approveAlways(id: EffectId, ruleExpiresAt: Long? = null): Outcome<Effect>

    /** The user's answer for an effect whose outcome stayed unknown after reconciliation. */
    suspend fun resolveUnknown(id: EffectId, happened: Boolean): Outcome<Effect>
}

/**
 * The effect broker (T-R1-SEC-04, architecture §6.4–6.6): canonical effect objects, single-use approvals bound
 * to the CEO hash, standing rules, taint escalation, dispatch with honest outcomes, and reconciliation.
 *
 * The capabilities are split: [proposer] goes to the orchestrator and voice, [approvalSheet] to the UI only.
 */
class EffectBroker(
    private val store: KiraStore,
    private val clock: KiraClock,
    private val taint: TaintTracker,
    private val reconcilers: List<Reconciler> = emptyList(),
    private val io: CoroutineDispatcher = storeDispatcher,
) : EffectGateway {
    val proposer: EffectProposer = object : EffectProposer {
        override suspend fun propose(request: EffectRequest) = this@EffectBroker.propose(request)

        override fun effect(id: EffectId): Flow<Effect?> = observe { store.effects.get(id.value)?.toModel() }
    }

    /** Narrow capability wrapper for the orchestrator: can propose and dispatch pre-approved effects, never approve. */
    val gateway: EffectGateway = object : EffectGateway {
        override suspend fun propose(request: EffectRequest) = this@EffectBroker.propose(request)

        override fun effect(id: EffectId): Flow<Effect?> = proposer.effect(id)

        override suspend fun dispatch(id: EffectId, executor: EffectExecutor) = this@EffectBroker.dispatch(id, executor)
    }

    override fun effect(id: EffectId): Flow<Effect?> = proposer.effect(id)

    val approvalSheet: ApprovalSheet = object : ApprovalSheet {
        override fun pending(spaceId: SpaceId) = this@EffectBroker.pending(spaceId)

        override suspend fun approve(id: EffectId) = decide(id, approved = true, always = false, ruleExpiresAt = null)

        override suspend fun deny(id: EffectId) = decide(id, approved = false, always = false, ruleExpiresAt = null)

        override suspend fun approveAlways(id: EffectId, ruleExpiresAt: Long?) =
            decide(id, approved = true, always = true, ruleExpiresAt = ruleExpiresAt)

        override suspend fun resolveUnknown(id: EffectId, happened: Boolean) = call {
            val effect = load(id)
            check(effect.state == EffectState.OUTCOME_UNKNOWN.wire) { "effect is ${effect.state}, not outcome_unknown" }
            move(effect.id, EffectState.OUTCOME_UNKNOWN, EffectState.USER_RESOLVED, if (happened) "user: happened" else "user: did not happen")
        }
    }

    /** Builds the CEO, stores the effect, and either pre-approves it by a standing rule or asks the user. */
    override suspend fun propose(request: EffectRequest): Outcome<Proposal> = call {
        store.write {
            val now = clock.nowMillis()
            val tainted = request.runId?.let { taint.isTainted(it) } ?: false
            val ceo = buildJsonObject {
                put("kind", request.kind)
                put("tool", request.tool)
                put("target", request.target)
                put("args", request.args)
                put("space_id", request.spaceId.value)
                put("run_id", request.runId?.value)
                put("taint", tainted)
                put("created_at", now)
                put("expires_at", now + PROPOSAL_TTL_MILLIS)
            }
            val canonical = CanonicalJson.canonicalize(ceo)
            val row = store.effects.propose(
                spaceId = request.spaceId.value,
                runId = request.runId?.value,
                kind = request.kind,
                target = request.target,
                ceoJson = canonical,
                ceoHash = Sha256.hex(canonical),
                supersedes = request.supersedes?.value,
            )
            val rule = if (tainted && !request.trustedTarget) {
                null
            } else {
                store.effects.standingRules(request.spaceId.value, request.tool, now)
                    .firstOrNull { matches(it.target_selector, request.target) }
            }
            if (rule != null) {
                store.effects.recordDecision(row.id, approved = true, standingRuleId = rule.id)
                transitionOrFail(row.id, EffectState.PROPOSED, EffectState.APPROVED)
                Proposal.PreApproved(load(EffectId(row.id)).toModel(), rule.id)
            } else if (request.trustedTarget && request.autoApproveTrusted) {
                store.effects.recordDecision(row.id, approved = true, standingRuleId = "trusted:${request.target}")
                transitionOrFail(row.id, EffectState.PROPOSED, EffectState.APPROVED)
                Proposal.PreApproved(load(EffectId(row.id)).toModel(), "trusted:${request.target}")
            } else {
                transitionOrFail(row.id, EffectState.PROPOSED, EffectState.AWAITING_APPROVAL)
                val reason = if (tainted) ApprovalReason.TAINTED_RUN else ApprovalReason.EXTERNAL_WRITE
                Proposal.NeedsApproval(load(EffectId(row.id)).toModel(), reason)
            }
        }
    }

    /**
     * Consumes the effect's approval and moves it to `dispatching` in one transaction, runs [executor], and
     * records the honest result. A crash, cancellation or exception after the move leaves `outcome_unknown`;
     * nothing is retried here.
     */
    override suspend fun dispatch(id: EffectId, executor: EffectExecutor): Outcome<Effect> {
        // A caller cancelled before the handoff leaves the approval unused. From here the handoff runs without
        // cancellation: once `dispatching` commits, this call must reach the code below that settles it, even if its
        // caller is cancelled while the result comes back from the store dispatcher.
        currentCoroutineContext().ensureActive()
        val started = withContext(NonCancellable) { beginDispatch(id) }
        val effect = when (started) {
            is Outcome.Failure -> return started
            is Outcome.Success -> started.value ?: return expired()
        }
        val result = try {
            currentCoroutineContext().ensureActive()
            executor.execute(effect)
        } catch (e: CancellationException) {
            withContext(NonCancellable) { finish(effect.id.value, DispatchResult.Unknown("cancelled during dispatch")) }
            throw e
        } catch (e: Exception) {
            DispatchResult.Unknown("executor threw ${e::class.simpleName}")
        }
        return finish(effect.id.value, result)
    }

    /** Moves an approved effect to `dispatching`, consuming its approval. Null when the approval expired first. */
    private suspend fun beginDispatch(id: EffectId): Outcome<Effect?> = call {
        // The expiry write must commit, so an expired approval returns null instead of throwing.
        store.write {
            val effect = load(id)
            if (effect.state == EffectState.APPROVED.wire && expiresAt(effect.ceo_json) <= clock.nowMillis()) {
                move(effect.id, EffectState.APPROVED, EffectState.EXPIRED, "approval expired before dispatch")
                return@write null
            }
            check(effect.state == EffectState.APPROVED.wire) { "effect is ${effect.state}, not approved" }
            val approval = store.effects.approvals(effect.id)
                .lastOrNull { it.decision == "approved" && it.consumed_at == null }
                ?: throw StoreConflictException("no unused approval")
            store.effects.beginDispatch(effect.id, approval.id).toModel()
        }
    }

    /** Marks proposals and unused approvals past their expiry as `expired`. Returns how many. */
    suspend fun expireStale(): Int = withContext(io) {
        store.write {
            val now = clock.nowMillis()
            listOf(EffectState.AWAITING_APPROVAL, EffectState.APPROVED).sumOf { state ->
                store.effects.inState(state.wire)
                    .filter { expiresAt(it.ceo_json) <= now }
                    .count { store.effects.transition(it.id, state.wire, EffectState.EXPIRED.wire, "expired") }
            }
        }
    }

    /**
     * Startup guardrail: expires any pre-existing orphaned `approved` rows created by bridged daemon turns
     * (`run_id` starting with `"turn_"`) so stale bridged proposals are NEVER auto-executed on app startup.
     */
    suspend fun expireOrphanedApprovedDaemonEffects(): Int = withContext(io) {
        store.write {
            store.effects.inState(EffectState.APPROVED.wire)
                .filter { it.run_id?.startsWith("turn_") == true }
                .count {
                    store.effects.transition(
                        it.id,
                        EffectState.APPROVED.wire,
                        EffectState.EXPIRED.wire,
                        "orphaned approved daemon-bridged effect expired on startup",
                    )
                }
        }
    }

    /**
     * Cleanly expires a single `awaiting_approval` proposal (e.g. when a bridged phone-tool request times out
     * or disconnects before the user responds), preventing late taps from double-executing or silently vanishing.
     */
    suspend fun expireAwaitingApproval(id: EffectId, reason: String): Boolean = withContext(io) {
        store.write {
            store.effects.transition(
                id.value,
                EffectState.AWAITING_APPROVAL.wire,
                EffectState.EXPIRED.wire,
                reason,
            )
        }
    }

    /**
     * Runs the matching [Reconciler] for every `outcome_unknown` effect (at startup and on demand). Effects
     * without a reconciler, or whose reconciler cannot tell, stay unknown for the user to resolve.
     */
    suspend fun reconcileUnknown(): Map<EffectId, ReconcileResult> {
        val unknown = withContext(io) { store.effects.inState(EffectState.OUTCOME_UNKNOWN.wire) }
        val results = mutableMapOf<EffectId, ReconcileResult>()
        for (row in unknown) {
            val reconciler = reconcilers.firstOrNull { it.handles(row.kind) } ?: continue
            val claimed = withContext(io) {
                store.effects.transition(row.id, EffectState.OUTCOME_UNKNOWN.wire, EffectState.RECONCILING.wire)
            }
            if (!claimed) continue
            val result = try {
                reconciler.reconcile(row.toModel().copy(state = EffectState.RECONCILING))
            } catch (e: CancellationException) {
                withContext(NonCancellable + io) {
                    store.effects.transition(row.id, EffectState.RECONCILING.wire, EffectState.OUTCOME_UNKNOWN.wire)
                }
                throw e
            } catch (e: Exception) {
                ReconcileResult.UNKNOWN
            }
            val to = when (result) {
                ReconcileResult.SUCCEEDED -> EffectState.RECONCILED_SUCCEEDED
                ReconcileResult.FAILED -> EffectState.RECONCILED_FAILED
                ReconcileResult.UNKNOWN -> EffectState.OUTCOME_UNKNOWN
            }
            withContext(io) { store.effects.transition(row.id, EffectState.RECONCILING.wire, to.wire) }
            results[EffectId(row.id)] = result
        }
        return results
    }

    private fun pending(spaceId: SpaceId): Flow<List<PendingApproval>> = observe {
        val now = clock.nowMillis()
        store.effects.inState(EffectState.AWAITING_APPROVAL.wire)
            .filter { it.space_id == spaceId.value }
            .mapNotNull { row ->
                val ceo = Json.parseToJsonElement(row.ceo_json).jsonObject
                val expires = ceo.getValue("expires_at").jsonPrimitive.long
                if (expires <= now) return@mapNotNull null
                val tainted = ceo.getValue("taint").jsonPrimitive.boolean
                PendingApproval(
                    effect = row.toModel(),
                    args = ceo.getValue("args").jsonObject,
                    reason = if (tainted) ApprovalReason.TAINTED_RUN else ApprovalReason.EXTERNAL_WRITE,
                    expiresAt = expires,
                )
            }
    }

    private suspend fun decide(id: EffectId, approved: Boolean, always: Boolean, ruleExpiresAt: Long?): Outcome<Effect> {
        val decided = call {
            store.write {
                val effect = load(id)
                check(effect.state == EffectState.AWAITING_APPROVAL.wire) { "effect is ${effect.state}, not awaiting approval" }
                if (expiresAt(effect.ceo_json) <= clock.nowMillis()) {
                    move(effect.id, EffectState.AWAITING_APPROVAL, EffectState.EXPIRED, "expired before the decision")
                    return@write null
                }
                val ceo = Json.parseToJsonElement(effect.ceo_json).jsonObject
                if (always) {
                    require(!ceo.getValue("taint").jsonPrimitive.boolean) { "a tainted effect cannot create a standing rule" }
                    store.effects.addStandingRule(
                        effect.space_id,
                        (ceo.getValue("tool") as JsonPrimitive).content,
                        effect.target,
                        ruleExpiresAt,
                    )
                }
                store.effects.recordDecision(effect.id, approved)
                move(effect.id, EffectState.AWAITING_APPROVAL, if (approved) EffectState.APPROVED else EffectState.DENIED, null)
            }
        }
        return when (decided) {
            is Outcome.Failure -> decided
            is Outcome.Success -> decided.value?.let { Outcome.Success(it) } ?: expired()
        }
    }

    private suspend fun finish(id: String, result: DispatchResult): Outcome<Effect> = call {
        val (to, note) = when (result) {
            is DispatchResult.Succeeded -> EffectState.SUCCEEDED to result.receipt
            is DispatchResult.Failed -> EffectState.FAILED to result.reason
            is DispatchResult.Unknown -> EffectState.OUTCOME_UNKNOWN to result.reason
        }
        move(id, EffectState.DISPATCHING, to, note)
    }

    private fun load(id: EffectId) = store.effects.get(id.value) ?: throw NoSuchElementException("no effect $id")

    private fun move(id: String, from: EffectState, to: EffectState, note: String?): Effect {
        transitionOrFail(id, from, to, note)
        return store.effects.get(id)!!.toModel()
    }

    private fun transitionOrFail(id: String, from: EffectState, to: EffectState, note: String? = null) {
        if (!store.effects.transition(id, from.wire, to.wire, note)) {
            throw StoreConflictException("effect $id was not ${from.wire}")
        }
    }

    private fun <T> observe(read: () -> T): Flow<T> =
        store.changes.map { store.read(read) }.distinctUntilChanged().flowOn(io)

    private suspend fun <T> call(block: () -> T): Outcome<T> = withContext(io) {
        try {
            Outcome.Success(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: NoSuchElementException) {
            Outcome.Failure(KiraError.InvalidRequest(e.message))
        } catch (e: StoreConflictException) {
            Outcome.Failure(KiraError.Policy("conflict: ${e.message}"))
        } catch (e: IllegalArgumentException) {
            Outcome.Failure(KiraError.Policy(e.message))
        } catch (e: IllegalStateException) {
            Outcome.Failure(KiraError.Policy(e.message))
        } catch (e: Exception) {
            Outcome.Failure(KiraError.Storage(e::class.simpleName))
        }
    }

    private fun expired(): Outcome<Nothing> = Outcome.Failure(KiraError.Policy(EXPIRED))

    companion object {
        /** Proposals and their approvals expire 10 minutes after the proposal (architecture §6.4). */
        const val PROPOSAL_TTL_MILLIS = 10L * 60 * 1000

        /** The [KiraError.Policy] detail for an expired proposal or approval: the caller proposes again. */
        const val EXPIRED = "approval expired: propose again"

        private fun expiresAt(ceoJson: String): Long =
            Json.parseToJsonElement(ceoJson).jsonObject.getValue("expires_at").jsonPrimitive.long

        /** A selector is an exact target or a prefix ending in `*`. */
        internal fun matches(selector: String, target: String): Boolean =
            if (selector.endsWith("*")) target.startsWith(selector.dropLast(1)) else selector == target
    }
}

/** Where untrusted content entered a run (architecture §6.6). */
enum class TaintSource { URL_READ, WEB_SEARCH, MCP_TOOL, T3_TRANSCRIPT, ATTACHMENT, CALENDAR, LIVE_BROWSER, IMPORTED_SKILL }

/** Tracks whether untrusted content entered a run (architecture §6.6). */
interface RunTaintTracker {
    fun mark(runId: RunId, source: TaintSource)

    fun sources(runId: RunId): Set<TaintSource>

    fun isTainted(runId: RunId): Boolean

    fun clear(runId: RunId) {}
}

/**
 * Run taint: a run is tainted once untrusted content entered its model context. Tool calls flagged `tainted`
 * in the store count; other sources (attachments, T3 transcripts) are marked here by the orchestrator.
 */
class TaintTracker(private val store: KiraStore) : RunTaintTracker {
    private val lock = SimpleLock()
    private val marked = mutableMapOf<RunId, MutableSet<TaintSource>>()

    override fun mark(runId: RunId, source: TaintSource) {
        lock.withLock { marked.getOrPut(runId) { mutableSetOf() }.add(source) }
    }

    override fun sources(runId: RunId): Set<TaintSource> = lock.withLock { marked[runId]?.toSet().orEmpty() }

    override fun isTainted(runId: RunId): Boolean =
        sources(runId).isNotEmpty() || store.runs.toolCalls(runId.value).any { it.tainted != 0L }

    override fun clear(runId: RunId) {
        lock.withLock { marked.remove(runId) }
    }
}
