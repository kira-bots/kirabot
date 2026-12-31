package dev.kira.domain.tools.effects

import dev.kira.core.common.SimpleLock
import dev.kira.core.database.KiraStore
import dev.kira.core.database.storeDispatcher
import dev.kira.core.model.Effect
import dev.kira.core.model.EffectId
import dev.kira.core.model.EffectState
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.model.RunState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

data class EffectSweepReport(
    val expiredCount: Int,
    val reconciled: Map<EffectId, ReconcileResult>,
    val dispatched: List<Effect>,
)

/**
 * Drives the post-approval lifecycle of [EffectBroker] (Issue #12):
 *
 * - Maintains an executor registry keyed by `effect.kind` (e.g. `mcp.call`, `t3.launch`, `t3.send`, `t3.interrupt`).
 * - Dispatches every user-approved effect once through [EffectBroker.dispatch].
 * - Runs [EffectBroker.expireStale] and [EffectBroker.reconcileUnknown] at startup and resume.
 * - Transitions associated `waiting_approval` runs and invokes [onEffectSettled] so the chat receives
 *   an honest receipt or `outcome_unknown` notice.
 */
class EffectDispatcher(
    private val store: KiraStore,
    private val broker: EffectBroker,
    initialExecutors: Map<String, EffectExecutor> = emptyMap(),
    private val io: CoroutineDispatcher = storeDispatcher,
    private val onEffectSettled: (suspend (Effect) -> Unit)? = null,
) {
    private val lock = SimpleLock()
    private val executors = initialExecutors.toMutableMap()

    fun registerExecutor(kind: String, executor: EffectExecutor) {
        lock.withLock { executors[kind] = executor }
    }

    fun executorFor(kind: String): EffectExecutor? = lock.withLock { executors[kind] }

    /**
     * Approves [id] through [EffectBroker.approvalSheet] and immediately dispatches it if an executor is
     * registered for its kind.
     */
    suspend fun approveAndDispatch(
        id: EffectId,
        always: Boolean = false,
        ruleExpiresAt: Long? = null,
    ): Outcome<Effect> {
        val decided = if (always) {
            broker.approvalSheet.approveAlways(id, ruleExpiresAt)
        } else {
            broker.approvalSheet.approve(id)
        }
        val approved = when (decided) {
            is Outcome.Failure -> return decided
            is Outcome.Success -> decided.value
        }
        return dispatchApproved(approved.id)
    }

    /** Denies [id] through [EffectBroker.approvalSheet] and settles its waiting run. */
    suspend fun denyAndSettle(id: EffectId): Outcome<Effect> {
        val res = broker.approvalSheet.deny(id)
        if (res is Outcome.Success) {
            settleRunFor(res.value)
            onEffectSettled?.invoke(res.value)
        }
        return res
    }

    /** Dispatches one `approved` effect once via [EffectBroker.dispatch]. */
    suspend fun dispatchApproved(id: EffectId): Outcome<Effect> {
        val row = withContext(io) { store.effects.get(id.value) }
            ?: return Outcome.Failure(KiraError.InvalidRequest("no effect $id"))
        val exec = executorFor(row.kind)
            ?: return Outcome.Failure(KiraError.Policy("no executor registered for effect kind ${row.kind}"))
        val dispatched = broker.dispatch(id, exec)
        if (dispatched is Outcome.Success) {
            settleRunFor(dispatched.value)
            onEffectSettled?.invoke(dispatched.value)
        }
        return dispatched
    }

    /** Dispatches every currently `approved` effect that has a registered executor. */
    suspend fun dispatchAllApproved(): List<Effect> {
        val approvedRows = withContext(io) { store.effects.inState(EffectState.APPROVED.wire) }
        val results = mutableListOf<Effect>()
        for (row in approvedRows) {
            if (executorFor(row.kind) == null) continue
            val res = dispatchApproved(EffectId(row.id))
            if (res is Outcome.Success) {
                results += res.value
            }
        }
        return results
    }

    /** Startup / resume sweep: expire stale proposals & orphaned daemon-bridged approvals, reconcile `outcome_unknown`, and dispatch local approved effects. */
    suspend fun startupSweep(): EffectSweepReport {
        val expired = broker.expireStale() + broker.expireOrphanedApprovedDaemonEffects()
        val reconciled = broker.reconcileUnknown()
        val dispatched = dispatchAllApproved()
        return EffectSweepReport(
            expiredCount = expired,
            reconciled = reconciled,
            dispatched = dispatched,
        )
    }

    private suspend fun settleRunFor(effect: Effect) {
        val runId = effect.runId?.value ?: return
        withContext(io) {
            val run = store.runs.get(runId) ?: return@withContext
            if (run.state != RunState.WAITING_APPROVAL.wire) return@withContext
            // Only settle the run once no other effects for this run are still awaiting approval or approved.
            val stillWaiting = store.effects.inState(EffectState.AWAITING_APPROVAL.wire).any { it.run_id == runId } ||
                store.effects.inState(EffectState.APPROVED.wire).any { it.run_id == runId }
            if (stillWaiting) return@withContext
            val nextState = when (effect.state) {
                EffectState.SUCCEEDED, EffectState.RECONCILED_SUCCEEDED, EffectState.USER_RESOLVED -> RunState.COMPLETED
                EffectState.DENIED, EffectState.EXPIRED, EffectState.FAILED, EffectState.RECONCILED_FAILED -> RunState.COMPLETED
                EffectState.OUTCOME_UNKNOWN -> RunState.FAILED
                else -> return@withContext
            }
            store.runs.transition(runId, RunState.WAITING_APPROVAL.wire, nextState.wire)
        }
    }
}
