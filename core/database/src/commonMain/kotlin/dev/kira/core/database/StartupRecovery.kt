package dev.kira.core.database

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** What startup recovery changed. Shown in diagnostics; the UI offers Retry on interrupted messages. */
data class RecoveryReport(
    val interruptedMessages: List<String> = emptyList(),
    val interruptedRuns: List<String> = emptyList(),
    val cancelledToolCalls: List<String> = emptyList(),
    val unknownEffects: List<String> = emptyList(),
    val requeuedJobs: Int = 0,
) {
    val changedAnything: Boolean
        get() = interruptedMessages.isNotEmpty() || interruptedRuns.isNotEmpty() || cancelledToolCalls.isNotEmpty() ||
            unknownEffects.isNotEmpty() || requeuedJobs > 0
}

/**
 * Runs once per process start, before anything else uses the store (architecture §5.4 and T-R1-DATA-02):
 *
 * - `sending` and `streaming` messages from a previous process become `interrupted`. Nothing is resent.
 * - `running` runs become `interrupted`; their open tool calls become `cancelled`.
 * - `dispatching` effects become `outcome_unknown`: without a trustworthy receipt the write may or may not
 *   have happened, so it is never retried blindly.
 * - `running` outbox jobs return to `pending` (at-least-once delivery).
 */
internal object StartupRecovery {
    fun run(store: KiraStore): RecoveryReport = store.write {
        val messages = db.messageQueries.staleMessages().executeAsList()
        messages.forEach { m ->
            db.messageQueries.setMessageStateIf(state = "interrupted", error_code = "process_restart", now = now, id = m.id, expected = m.state)
            event(m.space_id, "message", m.id, "state", buildJsonObject {
                put("from", m.state); put("to", "interrupted"); put("reason", "process_restart")
            })
        }
        val runs = db.runQueries.staleRuns().executeAsList()
        runs.forEach { r ->
            db.runQueries.setRunStateIf(state = "interrupted", now = now, id = r.id, expected = "running")
            event(r.space_id, "run", r.id, "state", buildJsonObject { put("from", "running"); put("to", "interrupted") })
        }
        val tools = db.runQueries.staleToolCalls().executeAsList()
        tools.forEach { t ->
            db.runQueries.finishToolCall(status = "cancelled", result_part_ref = null, duration_ms = null, now = now, id = t.id)
            event(t.space_id, "tool_call", t.id, "state", buildJsonObject { put("from", t.status); put("to", "cancelled") })
        }
        val effects = db.effectQueries.effectsInState("dispatching").executeAsList()
        effects.forEach { e ->
            db.effectQueries.setEffectStateIf(
                state = "outcome_unknown", last_error = "process ended during dispatch", now = now, id = e.id, expected = "dispatching",
            )
            event(e.space_id, "effect", e.id, "state", buildJsonObject {
                put("from", "dispatching"); put("to", "outcome_unknown"); put("reason", "process_restart")
            })
        }
        val jobs = db.outboxQueries.staleJobs().executeAsList()
        jobs.forEach { j -> db.outboxQueries.retryJob(next_attempt_at = now, last_error = "process_restart", now = now, id = j.id) }
        RecoveryReport(messages.map { it.id }, runs.map { it.id }, tools.map { it.id }, effects.map { it.id }, jobs.size)
    }
}
