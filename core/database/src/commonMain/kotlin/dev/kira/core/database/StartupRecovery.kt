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
    const val DAEMON_ACTIVE_TURNS_SETTING_KEY: String = "daemon.active_turns.v1"

    fun run(store: KiraStore): RecoveryReport = store.write {
        val daemonOwnedMsgIds = parseDaemonOwnedMessageIds(
            db.settingsQueries.getSetting(DAEMON_ACTIVE_TURNS_SETTING_KEY).executeAsOneOrNull(),
        )
        val daemonOwnedChatIds = mutableSetOf<String>()
        val messages = db.messageQueries.staleMessages().executeAsList()
        val interruptedMsgIds = mutableListOf<String>()
        messages.forEach { m ->
            if (m.state == "streaming" && m.id in daemonOwnedMsgIds) {
                // Keep daemon-offloaded assistant turns in `streaming` across app suspension/relaunch so the UI
                // shows "Running on Workspace..." and seamlessly reconciles or re-attaches via `turn.poll` / `sync.chat_delta`.
                daemonOwnedChatIds += m.chat_id
                return@forEach
            }
            db.messageQueries.setMessageStateIf(state = "interrupted", error_code = "process_restart", now = now, id = m.id, expected = m.state)
            event(m.space_id, "message", m.id, "state", buildJsonObject {
                put("from", m.state); put("to", "interrupted"); put("reason", "process_restart")
            })
            interruptedMsgIds += m.id
        }
        val runs = db.runQueries.staleRuns().executeAsList()
        val interruptedRunIds = mutableListOf<String>()
        val preservedRunIds = mutableSetOf<String>()
        runs.forEach { r ->
            if (r.chat_id in daemonOwnedChatIds) {
                preservedRunIds += r.id
                return@forEach
            }
            db.runQueries.setRunStateIf(state = "interrupted", now = now, id = r.id, expected = "running")
            event(r.space_id, "run", r.id, "state", buildJsonObject { put("from", "running"); put("to", "interrupted") })
            interruptedRunIds += r.id
        }
        val tools = db.runQueries.staleToolCalls().executeAsList()
        val cancelledToolIds = mutableListOf<String>()
        tools.forEach { t ->
            if (t.run_id in preservedRunIds) return@forEach
            db.runQueries.finishToolCall(status = "cancelled", result_part_ref = null, duration_ms = null, now = now, id = t.id)
            event(t.space_id, "tool_call", t.id, "state", buildJsonObject { put("from", t.status); put("to", "cancelled") })
            cancelledToolIds += t.id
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
        RecoveryReport(interruptedMsgIds, interruptedRunIds, cancelledToolIds, effects.map { it.id }, jobs.size)
    }

    private fun parseDaemonOwnedMessageIds(raw: String?): Set<String> {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty() || !text.startsWith("{")) return emptySet()
        return runCatching {
            val obj = kotlinx.serialization.json.Json.parseToJsonElement(text) as? kotlinx.serialization.json.JsonObject
                ?: return@runCatching emptySet()
            obj.keys
        }.getOrDefault(emptySet())
    }
}
