package dev.kira.core.database

import dev.kira.core.database.db.App_setting
import dev.kira.core.database.db.Inbox_item
import dev.kira.core.database.db.Mcp_server
import dev.kira.core.database.db.Mcp_tool
import dev.kira.core.database.db.Mcp_tool_policy
import dev.kira.core.database.db.Notification_log
import dev.kira.core.database.db.Reminder
import dev.kira.core.database.db.T3_machine
import dev.kira.core.database.db.T3_project
import dev.kira.core.database.db.T3_summary_checkpoint
import dev.kira.core.database.db.T3_thread
import dev.kira.core.database.db.T3_watch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class McpRepository internal constructor(private val store: KiraStore) {
    fun addServer(
        id: String,
        label: String,
        transport: String,
        endpoint: String,
        authKind: String = "none",
        secretRef: String? = null,
        enabled: Boolean = true,
        quarantined: Boolean = false,
        daemonId: String? = null,
    ): Mcp_server = store.write {
        db.mcpQueries.insertServer(
            id = id,
            label = label.trim(),
            transport = transport,
            endpoint = endpoint.trim(),
            auth_kind = authKind,
            secret_ref = secretRef,
            enabled = if (enabled) 1L else 0L,
            quarantined = if (quarantined) 1L else 0L,
            now = now,
            lineage_id = identity.lineageId,
            epoch = identity.epoch,
            daemon_id = daemonId,
        )
        event("global", "mcp_server", id, "create", buildJsonObject { put("transport", transport) })
        db.mcpQueries.getServer(id).executeAsOne()
    }

    fun getServer(id: String): Mcp_server? = store.db.mcpQueries.getServer(id).executeAsOneOrNull()
    fun listServers(): List<Mcp_server> = store.db.mcpQueries.listServers().executeAsList()

    fun setEnabled(id: String, enabled: Boolean, lastError: String? = null) = store.write {
        db.mcpQueries.setServerEnabled(if (enabled) 1L else 0L, lastError, now, id)
    }

    fun enableServer(id: String) = store.write {
        db.mcpQueries.enableServer(now, id)
    }

    fun recordSuccess(id: String) {
        val existing = getServer(id)
        if (existing != null && existing.consecutive_failures == 0L && existing.last_error == null) {
            store.writeQuiet { db.mcpQueries.recordServerSuccess(now, id) }
        } else {
            store.write { db.mcpQueries.recordServerSuccess(now, id) }
        }
    }

    fun recordTransientFailure(id: String, error: String) = store.write {
        db.mcpQueries.recordServerTransientFailure(error, now, id)
    }

    fun recordFailure(id: String, error: String, autoDisableThreshold: Long = 5L) = store.write {
        db.mcpQueries.recordServerFailure(error, autoDisableThreshold, now, id)
    }

    fun setQuarantined(id: String, quarantined: Boolean) = store.write {
        db.mcpQueries.setServerQuarantined(if (quarantined) 1L else 0L, now, id)
    }

    fun removeServer(id: String) = store.write {
        db.mcpQueries.deletePoliciesForServer(id)
        db.mcpQueries.deleteToolsForServer(id)
        db.mcpQueries.deleteServer(id)
        recordDeletionTombstone("mcp_server", id)
        event("global", "mcp_server", id, "delete")
    }

    fun upsertTool(
        serverId: String,
        toolName: String,
        description: String,
        inputSchemaJson: String,
        annotationsJson: String,
        digestSha256: String,
        pinnedDigestSha256: String?,
        digestChanged: Boolean,
        writeLike: Boolean,
    ) = store.write {
        db.mcpQueries.upsertTool(
            server_id = serverId,
            tool_name = toolName,
            description = description,
            input_schema_json = inputSchemaJson,
            annotations_json = annotationsJson,
            digest_sha256 = digestSha256,
            pinned_digest_sha256 = pinnedDigestSha256,
            digest_changed = if (digestChanged) 1L else 0L,
            write_like = if (writeLike) 1L else 0L,
            now = now,
        )
        if (digestChanged) {
            db.mcpQueries.resetPoliciesForTool(now, serverId, toolName)
        }
    }

    fun getTool(serverId: String, toolName: String): Mcp_tool? =
        store.db.mcpQueries.getTool(serverId, toolName).executeAsOneOrNull()

    fun listTools(serverId: String): List<Mcp_tool> =
        store.db.mcpQueries.listToolsForServer(serverId).executeAsList()

    fun deleteTool(serverId: String, toolName: String) = store.write {
        db.mcpQueries.deletePoliciesForTool(serverId, toolName)
        db.mcpQueries.deleteTool(serverId, toolName)
    }

    fun setPolicy(spaceId: String, serverId: String, toolName: String, policy: String) = store.write {
        db.mcpQueries.upsertPolicy(spaceId, serverId, toolName, policy, now)
    }

    fun getPolicy(spaceId: String, serverId: String, toolName: String): Mcp_tool_policy? =
        store.db.mcpQueries.getPolicy(spaceId, serverId, toolName).executeAsOneOrNull()

    fun listPolicies(spaceId: String): List<Mcp_tool_policy> =
        store.db.mcpQueries.listPoliciesForSpace(spaceId).executeAsList()
}

class T3Repository internal constructor(private val store: KiraStore) {
    fun addMachine(
        id: String,
        label: String,
        endpointUrl: String,
        environmentId: String,
        oauthClientId: String,
        modeLimit: String = "supervised",
        secretRef: String,
        status: String = "connected",
        tokenExpiresAt: Long? = null,
        quarantined: Boolean = false,
    ): T3_machine = store.write {
        db.t3Queries.insertMachine(
            id = id,
            label = label.trim(),
            endpoint_url = endpointUrl.trim(),
            environment_id = environmentId,
            oauth_client_id = oauthClientId,
            mode_limit = modeLimit,
            secret_ref = secretRef,
            status = status,
            token_expires_at = tokenExpiresAt,
            quarantined = if (quarantined) 1L else 0L,
            now = now,
            lineage_id = identity.lineageId,
            epoch = identity.epoch,
        )
        event("global", "t3_machine", id, "create", buildJsonObject { put("mode_limit", modeLimit) })
        db.t3Queries.getMachine(id).executeAsOne()
    }

    fun getMachine(id: String): T3_machine? = store.db.t3Queries.getMachine(id).executeAsOneOrNull()
    fun listMachines(): List<T3_machine> = store.db.t3Queries.listMachines().executeAsList()
    fun updateStatus(id: String, status: String, lastSeenAt: Long? = null) = store.write {
        db.t3Queries.updateMachineStatus(status, lastSeenAt ?: now, now, id)
    }
    fun updateCursor(id: String, cursor: String?) = store.write { db.t3Queries.updateMachineCursor(cursor, now, id) }
    fun updateModeLimit(id: String, modeLimit: String) = store.write { db.t3Queries.updateMachineModeLimit(modeLimit, now, id) }
    fun renameMachine(id: String, label: String) = store.write { db.t3Queries.renameMachine(label.trim(), now, id) }
    fun quarantineMachine(id: String, quarantined: Boolean) = store.write {
        db.t3Queries.quarantineMachine(if (quarantined) 1L else 0L, now, id)
    }

    /** Deletes the machine AND all cached projects, threads, checkpoints, and watches (AT-T3-07). */
    fun removeMachine(id: String) = store.write {
        db.t3Queries.deleteWatchesForMachine(id)
        db.t3Queries.deleteCheckpointsForMachine(id)
        db.t3Queries.deleteThreadsForMachine(id)
        db.t3Queries.deleteProjectsForMachine(id)
        db.t3Queries.deleteMachine(id)
        recordDeletionTombstone("t3_machine", id)
        event("global", "t3_machine", id, "delete")
    }

    fun upsertProject(machineId: String, projectId: String, name: String, workspaceRoot: String = "") = store.write {
        db.t3Queries.upsertProject(machineId, projectId, name, workspaceRoot, now)
    }

    fun listProjects(machineId: String): List<T3_project> =
        store.db.t3Queries.listProjectsForMachine(machineId).executeAsList()

    fun upsertThread(
        machineId: String,
        threadId: String,
        projectId: String?,
        title: String,
        status: String,
        lastPosition: Long,
        lastSeenPosition: Long = 0L,
        itemsJson: String = "[]",
    ) = store.write {
        db.t3Queries.upsertThread(machineId, threadId, projectId, title, status, lastPosition, lastSeenPosition, itemsJson, now)
    }

    fun getThread(machineId: String, threadId: String): T3_thread? =
        store.db.t3Queries.getThread(machineId, threadId).executeAsOneOrNull()

    fun listThreads(machineId: String): List<T3_thread> =
        store.db.t3Queries.listThreadsForMachine(machineId).executeAsList()

    fun markThreadSeen(machineId: String, threadId: String, position: Long) = store.write {
        db.t3Queries.markThreadSeen(position, now, machineId, threadId)
    }

    fun upsertCheckpoint(machineId: String, threadId: String, upToPosition: Long, summaryText: String, citationsJson: String) = store.write {
        db.t3Queries.upsertCheckpoint(machineId, threadId, upToPosition, summaryText, citationsJson, now)
    }

    fun getCheckpoint(machineId: String, threadId: String): T3_summary_checkpoint? =
        store.db.t3Queries.getCheckpoint(machineId, threadId).executeAsOneOrNull()

    fun upsertWatch(machineId: String, threadId: String, spaceId: String, lastMilestone: String? = null) = store.write {
        db.t3Queries.upsertWatch(machineId, threadId, spaceId, lastMilestone, now)
    }

    fun listWatches(): List<T3_watch> = store.db.t3Queries.listWatches().executeAsList()
    fun removeWatch(machineId: String, threadId: String) = store.write { db.t3Queries.deleteWatch(machineId, threadId) }
}

class NotificationRepository internal constructor(private val store: KiraStore) {
    fun createReminder(
        spaceId: String,
        title: String,
        notes: String = "",
        dueAt: Long,
        timezone: String,
        localIso: String,
        sourceMemoryId: String? = null,
    ): Reminder = store.write {
        val id = newId()
        db.notificationsQueries.insertReminder(
            id = id,
            space_id = spaceId,
            title = title.trim(),
            notes = notes,
            due_at = dueAt,
            timezone = timezone,
            local_iso = localIso,
            source_memory_id = sourceMemoryId,
            now = now,
            lineage_id = identity.lineageId,
            epoch = identity.epoch,
        )
        event(spaceId, "reminder", id, "create", buildJsonObject { put("due_at", dueAt) })
        db.notificationsQueries.getReminder(id).executeAsOne()
    }

    fun getReminder(id: String): Reminder? = store.db.notificationsQueries.getReminder(id).executeAsOneOrNull()
    fun getReminderIncludingTrashed(id: String): Reminder? = store.db.notificationsQueries.getReminderIncludingTrashed(id).executeAsOneOrNull()
    fun listReminders(spaceId: String): List<Reminder> = store.db.notificationsQueries.listRemindersInSpace(spaceId).executeAsList()
    fun listTrashedReminders(spaceId: String): List<Reminder> = store.db.notificationsQueries.listTrashedRemindersInSpace(spaceId).executeAsList()
    fun listScheduled(limit: Long = 200): List<Reminder> = store.db.notificationsQueries.listScheduledReminders(limit).executeAsList()

    /** Scheduled or snoozed reminders stored as due after [afterMillis], earliest first. */
    fun listUpcoming(afterMillis: Long, limit: Long): List<Reminder> =
        store.db.notificationsQueries.listUpcomingReminders(afterMillis, limit).executeAsList()

    fun setReminderState(id: String, state: String) = store.write {
        db.notificationsQueries.updateReminderState(state, now, id)
    }

    fun updateReminderDueAt(id: String, dueAt: Long) = store.write {
        db.notificationsQueries.updateReminderDueAt(dueAt, now, id)
    }

    fun snoozeReminder(id: String, newDueAt: Long, newLocalIso: String) = store.write {
        db.notificationsQueries.snoozeReminder(newDueAt, newLocalIso, now, id)
    }

    fun updateReminder(
        spaceId: String,
        id: String,
        title: String,
        notes: String,
        dueAt: Long,
        timezone: String,
        localIso: String,
    ): Reminder? = store.write {
        val existing = db.notificationsQueries.getReminder(id).executeAsOneOrNull() ?: return@write null
        if (existing.space_id != spaceId) return@write null
        db.notificationsQueries.updateReminderDetails(title.trim(), notes, dueAt, timezone, localIso, now, id)
        event(spaceId, "reminder", id, "update", buildJsonObject { put("due_at", dueAt) })
        db.notificationsQueries.getReminder(id).executeAsOneOrNull()
    }

    /** Soft-deletes a reminder into 7-day Recently Deleted trash (excluded from active lists and OS schedules). */
    fun deleteReminder(spaceId: String, id: String): Boolean = store.write {
        val existing = db.notificationsQueries.getReminder(id).executeAsOneOrNull() ?: return@write false
        if (existing.space_id != spaceId) return@write false
        db.notificationsQueries.trashReminder(now, id)
        event(spaceId, "reminder", id, "trash")
        true
    }

    fun restoreReminder(spaceId: String, id: String): Reminder? = store.write {
        val existing = db.notificationsQueries.getReminderIncludingTrashed(id).executeAsOneOrNull() ?: return@write null
        if (existing.space_id != spaceId || existing.deleted_at == null) return@write null
        db.notificationsQueries.restoreReminder(now, id)
        event(spaceId, "reminder", id, "restore")
        db.notificationsQueries.getReminder(id).executeAsOneOrNull()
    }

    fun hardDeleteReminder(spaceId: String, id: String): Boolean = store.write {
        val existing = db.notificationsQueries.getReminderIncludingTrashed(id).executeAsOneOrNull() ?: return@write false
        if (existing.space_id != spaceId) return@write false
        db.notificationsQueries.deleteReminder(id)
        recordDeletionTombstone("reminder", id)
        event(spaceId, "reminder", id, "delete")
        true
    }

    fun purgeExpiredTrash(cutoffMillis: Long): Int = store.write {
        val expired = db.notificationsQueries.listExpiredTrashedReminders(cutoffMillis).executeAsList()
        expired.count {
            db.notificationsQueries.deleteReminder(it.id)
            recordDeletionTombstone("reminder", it.id)
            event(it.space_id, "reminder", it.id, "delete")
            true
        }
    }

    fun postInboxItem(
        spaceId: String,
        kind: String,
        title: String,
        body: String = "",
        deepLink: String = "kira://inbox",
        dedupeKey: String,
        priority: String = "normal",
    ): Boolean = store.write {
        val normalizedPriority = when (priority.trim().lowercase()) {
            "low" -> "low"
            "high" -> "high"
            else -> "normal"
        }
        db.notificationsQueries.insertInboxItem(newId(), spaceId, kind, title, body, deepLink, dedupeKey, normalizedPriority, now)
        db.metaQueries.rowsChanged().executeAsOne() == 1L
    }

    fun listActiveInbox(limit: Long = 100): List<Inbox_item> = store.db.notificationsQueries.listActiveInbox(limit).executeAsList()
    fun markInboxRead(id: String) = store.write { db.notificationsQueries.markInboxRead(now, id) }
    fun dismissInboxItem(id: String) = store.write { db.notificationsQueries.dismissInboxItem(now, id) }

    fun logNotification(category: String, dedupeKey: String, scheduledAt: Long, deliveredAt: Long?, redactedTitle: String, deepLink: String) = store.writeQuiet {
        db.notificationsQueries.insertNotificationLog(newId(), category, dedupeKey, scheduledAt, deliveredAt, redactedTitle, deepLink)
    }

    fun listNotificationLog(limit: Long = 100): List<Notification_log> =
        store.db.notificationsQueries.listNotificationLog(limit).executeAsList()
}

class SettingsRepository internal constructor(private val store: KiraStore) {
    fun get(key: String): String? = store.db.settingsQueries.getSetting(key).executeAsOneOrNull()
    fun put(key: String, value: String) = store.write {
        db.settingsQueries.putSetting(key, value, now)
        event("global", "setting", key, "put")
    }

    /** Writes internal setting metadata without bumping `store.changes` (e.g. rolling context anchors/summaries). */
    fun putQuiet(key: String, value: String) = store.writeQuiet {
        db.settingsQueries.putSetting(key, value, now)
    }

    fun listAll(): List<App_setting> = store.db.settingsQueries.listSettings().executeAsList()

    /** Range-scans settings matching [prefix] in one indexed query (eliminates N+1 per-key gets). */
    fun listByPrefix(prefix: String): Map<String, String> {
        if (prefix.isEmpty()) return listAll().associate { it.key to it.value_ }
        val lastChar = prefix.last()
        val endPrefix = prefix.dropLast(1) + (lastChar + 1)
        return store.db.settingsQueries.listSettingsByPrefix(prefix, endPrefix).executeAsList()
            .associate { it.key to it.value_ }
    }
    fun delete(key: String) = store.write {
        db.settingsQueries.deleteSetting(key)
        event("global", "setting", key, "delete")
    }

    /** Deletes internal setting metadata without bumping `store.changes`. */
    fun deleteQuiet(key: String) = store.writeQuiet {
        db.settingsQueries.deleteSetting(key)
    }
}
