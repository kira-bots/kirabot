package dev.kira.core.database

import dev.kira.core.database.db.Kira_daemon
import dev.kira.core.database.db.ListTrashedSkillsForSpace
import dev.kira.core.database.db.Skill
import dev.kira.core.database.db.Sync_state
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class SkillRepository internal constructor(private val store: KiraStore) {
    fun create(
        spaceId: String?,
        slug: String,
        name: String,
        description: String,
        activation: String = "on_demand",
        allowedToolsJson: String = "[]",
        trust: String = "user_authored",
        sha256: String,
        bodyMd: String,
        id: String = store.newId(),
    ): Skill = store.write {
        val cleanSlug = slug.trim().lowercase()
        db.skillQueries.insertSkill(
            id = id,
            space_id = spaceId,
            slug = cleanSlug,
            name = name.trim(),
            description = description.trim(),
            activation = activation,
            allowed_tools_json = allowedToolsJson,
            trust = trust,
            sha256 = sha256,
            body_md = bodyMd,
            now = now,
            lineage_id = identity.lineageId,
            epoch = identity.epoch,
        )
        event(spaceId ?: "global", "skill", id, "create", buildJsonObject {
            put("slug", cleanSlug)
            put("trust", trust)
        })
        db.skillQueries.getSkill(id).executeAsOne()
    }

    fun get(id: String): Skill? = store.db.skillQueries.getSkill(id).executeAsOneOrNull()

    fun getBySlug(spaceId: String, slug: String): Skill? =
        store.db.skillQueries.getSkillBySlug(slug = slug.trim().lowercase(), space_id = spaceId).executeAsOneOrNull()

    fun listForSpace(spaceId: String): List<Skill> =
        store.db.skillQueries.listActiveSkillsForSpace(space_id = spaceId).executeAsList()

    fun listTrashedForSpace(spaceId: String): List<ListTrashedSkillsForSpace> =
        store.db.skillQueries.listTrashedSkillsForSpace(space_id = spaceId).executeAsList()

    fun purgeExpiredTrash(cutoffMillis: Long): Int = store.write {
        val expired = db.skillQueries.listExpiredTrashedSkills(cutoff = cutoffMillis).executeAsList()
        if (expired.isEmpty()) return@write 0
        db.skillQueries.purgeExpiredTrashedSkills(cutoff = cutoffMillis)
        expired.forEach { skill ->
            recordDeletionTombstone("skill", skill.id)
            event(skill.space_id ?: "global", "skill", skill.id, "purge")
        }
        expired.size
    }

    fun update(
        id: String,
        name: String,
        description: String,
        activation: String,
        allowedToolsJson: String,
        trust: String,
        sha256: String,
        bodyMd: String,
    ): Skill? = store.write {
        val existing = db.skillQueries.getSkill(id).executeAsOneOrNull() ?: return@write null
        db.skillQueries.updateSkill(
            name = name.trim(),
            description = description.trim(),
            activation = activation,
            allowed_tools_json = allowedToolsJson,
            trust = trust,
            sha256 = sha256,
            body_md = bodyMd,
            now = now,
            id = id,
        )
        event(existing.space_id ?: "global", "skill", id, "update", buildJsonObject { put("trust", trust) })
        db.skillQueries.getSkill(id).executeAsOne()
    }

    fun softDelete(id: String): Boolean = store.write {
        val existing = db.skillQueries.getSkill(id).executeAsOneOrNull() ?: return@write false
        db.skillQueries.softDeleteSkill(now = now, id = id)
        event(existing.space_id ?: "global", "skill", id, "delete")
        true
    }

    fun restore(id: String): Boolean = store.write {
        val existing = db.skillQueries.getSkill(id).executeAsOneOrNull() ?: return@write false
        db.skillQueries.restoreSkill(now = now, id = id)
        event(existing.space_id ?: "global", "skill", id, "restore")
        true
    }

    fun deletePermanently(id: String): Boolean = store.write {
        val existing = db.skillQueries.getSkill(id).executeAsOneOrNull() ?: return@write false
        db.skillQueries.deleteSkillPermanently(id)
        recordDeletionTombstone("skill", id)
        event(existing.space_id ?: "global", "skill", id, "purge")
        true
    }
}

class DaemonRepository internal constructor(private val store: KiraStore) {
    fun upsert(
        id: String,
        label: String,
        endpointUrl: String,
        spkiSha256: String,
        hostPubkeyHex: String,
        status: String = "online",
        version: String = "",
        osArch: String = "",
        capabilitiesJson: String = "{}",
        lastSeenAt: Long? = null,
        lastEventSeq: Long = 0L,
        enabled: Boolean = true,
    ): Kira_daemon = store.write {
        db.daemonAndSyncQueries.upsertDaemon(
            id = id,
            label = label.trim(),
            endpoint_url = endpointUrl.trim(),
            spki_sha256 = spkiSha256.trim().lowercase(),
            host_pubkey_hex = hostPubkeyHex.trim().lowercase(),
            status = status,
            version = version,
            os_arch = osArch,
            capabilities_json = capabilitiesJson,
            last_seen_at = lastSeenAt,
            last_event_seq = lastEventSeq,
            enabled = if (enabled) 1L else 0L,
            now = now,
            lineage_id = identity.lineageId,
            epoch = identity.epoch,
        )
        event("global", "kira_daemon", id, "upsert", buildJsonObject { put("status", status) })
        db.daemonAndSyncQueries.getDaemon(id).executeAsOne()
    }

    fun get(id: String): Kira_daemon? = store.db.daemonAndSyncQueries.getDaemon(id).executeAsOneOrNull()

    fun list(): List<Kira_daemon> = store.db.daemonAndSyncQueries.listDaemons().executeAsList()

    fun updateStatus(
        id: String,
        status: String,
        version: String? = null,
        osArch: String? = null,
        capabilitiesJson: String? = null,
        lastSeenAt: Long? = null,
    ) = store.write {
        db.daemonAndSyncQueries.updateDaemonStatus(
            status = status,
            version = version,
            os_arch = osArch,
            capabilities_json = capabilitiesJson,
            last_seen_at = lastSeenAt,
            now = now,
            id = id,
        )
    }

    fun advanceEventSeq(id: String, seq: Long) = store.write {
        db.daemonAndSyncQueries.advanceDaemonEventSeq(last_event_seq = seq, now = now, id = id)
    }

    fun setEnabled(id: String, enabled: Boolean) = store.write {
        db.daemonAndSyncQueries.setDaemonEnabled(enabled = if (enabled) 1L else 0L, now = now, id = id)
    }

    fun delete(id: String) = store.write {
        db.daemonAndSyncQueries.deleteDaemon(id)
        event("global", "kira_daemon", id, "delete")
    }
}

class SyncStateRepository internal constructor(private val store: KiraStore) {
    fun upsert(
        hubId: String,
        hubKind: String,
        endpointUrl: String,
        deviceId: String,
        lastPushedSeq: Long = 0L,
        remoteCursorsJson: String = "{}",
        hlcLast: String = "",
        enabled: Boolean = true,
        lastSyncedAt: Long? = null,
        lastError: String? = null,
    ): Sync_state = store.write {
        db.daemonAndSyncQueries.upsertSyncState(
            hub_id = hubId,
            hub_kind = hubKind,
            endpoint_url = endpointUrl.trim(),
            device_id = deviceId,
            last_pushed_seq = lastPushedSeq,
            remote_cursors_json = remoteCursorsJson,
            hlc_last = hlcLast,
            enabled = if (enabled) 1L else 0L,
            last_synced_at = lastSyncedAt,
            last_error = lastError,
            now = now,
        )
        db.daemonAndSyncQueries.getSyncState(hubId).executeAsOne()
    }

    fun get(hubId: String): Sync_state? = store.db.daemonAndSyncQueries.getSyncState(hubId).executeAsOneOrNull()

    fun list(): List<Sync_state> = store.db.daemonAndSyncQueries.listSyncStates().executeAsList()

    fun delete(hubId: String) = store.write {
        db.daemonAndSyncQueries.deleteSyncState(hubId)
    }
}
