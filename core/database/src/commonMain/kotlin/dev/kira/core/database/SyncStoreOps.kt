package dev.kira.core.database

import dev.kira.core.common.ArabicNormalizer
import dev.kira.core.database.db.Entities
import dev.kira.core.database.db.Life_items

/**
 * Atomic, echo-free database operations for E2EE multi-device incremental sync (`EncryptedSyncEngine`).
 *
 * Remote-applied mutations write directly inside [KiraStore.write] WITHOUT appending local `event_log`
 * rows so synced records never loop back to peers. Tombstone-Wins Forever is enforced at the storage
 * boundary: any entity recorded in `deletion_log` permanently rejects incoming upserts.
 */
class SyncStoreOps internal constructor(private val store: KiraStore) {
    /** Reads a Life Hub item (including trashed rows) alongside its linked entity metadata for sync hydration. */
    fun getLifeItemIncludingTrashed(id: String): Pair<Life_items, Entities?>? = store.read {
        val row = store.db.lifeHubQueries.getLifeItemIncludingTrashed(id).executeAsOneOrNull() ?: return@read null
        val entity = row.entity_id?.let { store.db.lifeHubQueries.getEntity(it).executeAsOneOrNull() }
        row to entity
    }

    /** Looks up the parent `note_id` of a `checklist_item` via primary key so checklist edits coalesce into note upserts in O(1). */
    fun noteIdForChecklistItem(checklistItemId: String): String? = store.read {
        store.db.noteQueries.getChecklistItemNoteId(checklistItemId).executeAsOneOrNull()
    }

    /** Executes remote sync mutations inside one atomic transaction without echoing to `event_log`. */
    fun <T> applyAtomic(block: SyncApplyScope.() -> T): T = store.write {
        SyncApplyScope(this, store).block()
    }
}

class SyncApplyScope internal constructor(
    private val scope: WriteScope,
    private val store: KiraStore,
) {
    private val db get() = scope.db
    private val now get() = scope.now
    private val identity get() = scope.identity

    fun isTombstoned(ownerKind: String, ownerId: String): Boolean =
        db.memoryQueries.hasDeletionForOwner(ownerKind, ownerId).executeAsOne() > 0L

    fun upsertSpace(
        id: String,
        name: String,
        memoryScope: String,
        color: String?,
        instructions: String?,
        archived: Boolean,
    ): Boolean {
        if (isTombstoned("space", id)) return false
        val existing = db.spaceQueries.getSpace(id).executeAsOneOrNull()
        if (existing == null) {
            db.spaceQueries.insertSpace(
                id = id,
                name = name,
                color = color,
                instructions = instructions,
                memory_scope = memoryScope,
                now = now,
                lineage_id = identity.lineageId,
                epoch = identity.epoch,
            )
            if (archived) db.spaceQueries.setSpaceArchived(1L, now, id)
        } else {
            db.spaceQueries.renameSpace(name, now, id)
            db.spaceQueries.setSpaceColorAndScope(color, memoryScope, now, id)
            db.spaceQueries.setSpaceInstructions(instructions, now, id)
            db.spaceQueries.setSpaceArchived(if (archived) 1L else 0L, now, id)
        }
        return true
    }

    fun upsertChat(
        id: String,
        spaceId: String,
        title: String?,
        titleSource: String,
        pinned: Boolean,
        state: String,
        t3MachineId: String?,
        t3ProjectId: String?,
        incognito: Boolean,
        isHome: Boolean,
        parentChatId: String?,
        spawnSourceMessageId: String?,
        threadStatus: String,
        summaryReceipt: String?,
    ): Boolean {
        // NEVER accept incognito chats across sync boundaries.
        if (incognito) return false
        if (isTombstoned("chat", id)) return false
        if (db.spaceQueries.getSpace(spaceId).executeAsOneOrNull() == null) return false
        val existing = db.chatQueries.getChat(id).executeAsOneOrNull()
        if (existing == null) {
            db.chatQueries.insertChat(
                id = id,
                space_id = spaceId,
                title = title,
                title_source = titleSource,
                pinned = if (pinned || isHome) 1L else 0L,
                t3_machine_id = t3MachineId,
                t3_project_id = t3ProjectId,
                incognito = 0L,
                now = now,
                lineage_id = identity.lineageId,
                epoch = identity.epoch,
                is_home = if (isHome) 1L else 0L,
                parent_chat_id = parentChatId,
                spawn_source_message_id = spawnSourceMessageId,
                thread_status = threadStatus,
                summary_receipt = summaryReceipt,
            )
            if (state != "active" && !isHome) {
                db.chatQueries.setChatState(state, if (state == "trashed") now else null, now, id)
            }
        } else {
            if (existing.incognito != 0L) return false
            if (title != null) {
                db.chatQueries.renameChat(title, titleSource, now, id)
            }
            db.chatQueries.setChatPinned(if (pinned || isHome) 1L else 0L, now, id)
            db.chatQueries.updateThreadMeta(threadStatus, summaryReceipt, now, id)
            if (!isHome && existing.state != state) {
                db.chatQueries.setChatState(state, if (state == "trashed") now else null, now, id)
            }
        }
        return true
    }

    /** Append-only ULID union for messages: ignores duplicates, incognito chats, and tombstoned chats. */
    fun insertMessageUnion(
        id: String,
        spaceId: String,
        chatId: String,
        parentId: String?,
        branchRootId: String?,
        versionOf: String?,
        role: String,
        state: String,
        routeId: String?,
        clientMsgId: String,
        errorCode: String?,
        parts: List<RestoredMessagePart>,
    ): Boolean {
        if (isTombstoned("chat", chatId) || isTombstoned("message", id)) return false
        val chat = db.chatQueries.getChat(chatId).executeAsOneOrNull() ?: return false
        if (chat.incognito != 0L) return false
        if (db.messageQueries.getMessage(id).executeAsOneOrNull() != null) return false
        if (db.messageQueries.getByClientMsgId(clientMsgId).executeAsOneOrNull() != null) return false
        db.messageQueries.insertMessage(
            id = id,
            space_id = spaceId,
            chat_id = chatId,
            parent_id = parentId,
            branch_root_id = branchRootId,
            version_of = versionOf,
            role = role,
            state = state,
            route_id = routeId,
            client_msg_id = clientMsgId,
            now = now,
            lineage_id = identity.lineageId,
            epoch = identity.epoch,
        )
        if (errorCode != null) {
            db.messageQueries.setMessageStateIf(state, errorCode, now, id, state)
        }
        for (p in parts) {
            db.messageQueries.upsertPart(
                message_id = id,
                idx = p.idx,
                space_id = spaceId,
                kind = p.kind,
                body = p.body,
                ref = p.ref,
                now = now,
                lineage_id = identity.lineageId,
                epoch = identity.epoch,
            )
        }
        db.messageQueries.getMessage(id).executeAsOneOrNull()?.let { SearchIndexer.index(scope, it) }
        return true
    }

    fun upsertMemory(
        id: String,
        spaceId: String,
        scopeKind: String,
        type: String,
        subject: String,
        predicate: String,
        valueText: String,
        valueJson: String?,
        displayText: String,
        language: String,
        confidence: Double,
        sensitivity: String,
        status: String,
        validFrom: Long?,
        validTo: Long?,
        supersededBy: String?,
        origin: String,
        pinned: Boolean,
        deletedAt: Long?,
        sources: List<RestoredMemorySource>,
        history: List<RestoredMemoryHistory>,
    ): Boolean {
        if (isTombstoned("memory", id)) return false
        val existing = db.memoryQueries.getMemoryItem(id).executeAsOneOrNull()
        if (existing == null) {
            db.memoryQueries.insertMemoryItem(
                id = id,
                space_id = spaceId,
                scope = scopeKind,
                type = type,
                subject = subject,
                predicate = predicate,
                value_text = valueText,
                value_json = valueJson,
                display_text = displayText,
                language = language,
                confidence = confidence,
                sensitivity = sensitivity,
                status = status,
                valid_from = validFrom,
                valid_to = validTo,
                now = now,
                origin = origin,
                pinned = if (pinned) 1L else 0L,
                lineage_id = identity.lineageId,
                epoch = identity.epoch,
            )
            if (supersededBy != null || status != "active") {
                db.memoryQueries.updateMemoryStatus(status, validTo, supersededBy, now, id)
            }
        } else {
            db.memoryQueries.updateMemoryValue(valueText, valueJson, displayText, confidence, now, id)
            db.memoryQueries.updateMemoryStatus(status, validTo, supersededBy, now, id)
            db.memoryQueries.setMemoryPinned(if (pinned) 1L else 0L, now, id)
        }
        if (deletedAt != null) {
            db.memoryQueries.trashMemoryItem(deletedAt, id)
            db.memoryQueries.deleteMemorySearch(id)
            db.memoryQueries.deleteEmbeddingsForOwner("memory", id)
            scope.markEmbeddingsMutated()
        } else {
            if (existing?.deleted_at != null) {
                db.memoryQueries.restoreMemoryItem(now, id)
            }
            db.memoryQueries.upsertMemorySearch(
                memory_id = id,
                space_id = spaceId,
                scope = scopeKind,
                status = status,
                body_norm = ArabicNormalizer.normalizeText("$displayText $subject $predicate $valueText"),
            )
        }
        for (src in sources) {
            db.memoryQueries.insertMemorySource(
                memory_id = id,
                message_id = src.messageId,
                quote_span_start = src.quoteSpanStart,
                quote_span_end = src.quoteSpanEnd,
                quote_text = src.quoteText,
                role = src.role,
                extracted_by_route = src.extractedByRoute,
                now = src.createdAt,
            )
        }
        val existingHistoryIds = db.memoryQueries.historyForMemory(id).executeAsList().mapTo(mutableSetOf()) { it.id }
        for (h in history) {
            if (h.id !in existingHistoryIds) {
                db.memoryQueries.insertMemoryHistory(h.id, id, h.change, h.beforeJson, h.afterJson, h.reason, h.at, h.byActor)
            }
        }
        return true
    }

    fun upsertNote(
        id: String,
        spaceId: String,
        title: String,
        body: String,
        pinned: Boolean,
        deletedAt: Long?,
        checklist: List<RestoredChecklistItem>,
    ): Boolean {
        if (isTombstoned("note", id)) return false
        val existing = db.noteQueries.getNoteIncludingTrashed(id).executeAsOneOrNull()
        if (existing == null) {
            db.noteQueries.insertNote(id, spaceId, title, body, if (pinned) 1L else 0L, now, identity.lineageId, identity.epoch)
            if (deletedAt != null) db.noteQueries.trashNote(deletedAt, id)
        } else {
            if (existing.deleted_at != null && deletedAt == null) {
                db.noteQueries.restoreNote(now, id)
            }
            if (deletedAt == null) {
                db.noteQueries.updateNote(title, body, now, id)
                db.noteQueries.setNotePinned(if (pinned) 1L else 0L, now, id)
            } else if (existing.deleted_at == null) {
                db.noteQueries.trashNote(deletedAt, id)
            }
        }
        db.noteQueries.deleteChecklistForNote(id)
        for (item in checklist) {
            db.noteQueries.insertChecklistItem(
                id = item.id,
                space_id = spaceId,
                note_id = id,
                text = item.text,
                done = if (item.done) 1L else 0L,
                position = item.position,
                now = now,
                lineage_id = identity.lineageId,
                epoch = identity.epoch,
            )
        }
        return true
    }

    fun upsertReminder(
        id: String,
        spaceId: String,
        title: String,
        notes: String,
        dueAt: Long,
        timezone: String,
        localIso: String,
        state: String,
        sourceMemoryId: String?,
        deletedAt: Long?,
    ): Boolean {
        if (isTombstoned("reminder", id)) return false
        val existing = db.notificationsQueries.getReminderIncludingTrashed(id).executeAsOneOrNull()
        if (existing == null) {
            db.notificationsQueries.insertReminder(
                id = id,
                space_id = spaceId,
                title = title,
                notes = notes,
                due_at = dueAt,
                timezone = timezone,
                local_iso = localIso,
                source_memory_id = sourceMemoryId,
                now = now,
                lineage_id = identity.lineageId,
                epoch = identity.epoch,
            )
            if (state != "scheduled") db.notificationsQueries.updateReminderState(state, now, id)
            if (deletedAt != null) db.notificationsQueries.trashReminder(deletedAt, id)
        } else {
            if (existing.deleted_at != null && deletedAt == null) {
                db.notificationsQueries.restoreReminder(now, id)
            }
            if (deletedAt == null) {
                db.notificationsQueries.updateReminderDetails(title, notes, dueAt, timezone, localIso, now, id)
                db.notificationsQueries.updateReminderState(state, now, id)
            } else if (existing.deleted_at == null) {
                db.notificationsQueries.trashReminder(deletedAt, id)
            }
        }
        return true
    }

    fun upsertLifeItem(
        id: String,
        spaceId: String,
        archetype: String,
        status: String,
        title: String,
        category: String,
        entityName: String?,
        entityKind: String?,
        contextTag: String,
        attributesJson: String,
        staleAfterDays: Long?,
        sourceTurnId: String?,
        deletedAt: Long?,
    ): Boolean {
        if (isTombstoned("life_item", id)) return false
        val normTitle = LifeHubRepository.normalizeText(title)
        val resolvedEntityId = entityName?.trim()?.takeIf { it.isNotEmpty() }?.let { name ->
            val normName = LifeHubRepository.normalizeText(name)
            val existingEnt = db.lifeHubQueries.findEntityByNormalizedName(spaceId, normName).executeAsOneOrNull()
            if (existingEnt != null) {
                existingEnt.id
            } else {
                val entId = scope.newId()
                val validKind = entityKind?.trim()?.lowercase()?.takeIf { it in LifeHubRepository.VALID_ENTITY_KINDS } ?: "person"
                db.lifeHubQueries.insertEntity(entId, spaceId, name, normName, validKind, "", now, identity.lineageId, identity.epoch)
                entId
            }
        }
        val existing = db.lifeHubQueries.getLifeItemIncludingTrashed(id).executeAsOneOrNull()
        if (existing == null) {
            db.lifeHubQueries.insertLifeItem(
                id = id,
                space_id = spaceId,
                archetype = archetype,
                status = status,
                title = title,
                normalized_title = normTitle,
                category = category,
                entity_id = resolvedEntityId,
                context_tag = contextTag,
                attributes_json = attributesJson,
                now = now,
                stale_after_days = staleAfterDays,
                source_turn_id = sourceTurnId,
                lineage_id = identity.lineageId,
                epoch = identity.epoch,
            )
            if (deletedAt != null) {
                db.lifeHubQueries.trashLifeItem(deletedAt, id)
                db.lifeHubQueries.deleteLifeItemSearch(id)
            } else {
                val bodyNorm = LifeHubRepository.normalizeText(listOfNotNull(title, category, entityName, contextTag).joinToString(" "))
                db.lifeHubQueries.upsertLifeItemSearch(id, spaceId, archetype, status, bodyNorm)
            }
        } else {
            if (existing.deleted_at != null && deletedAt == null) {
                db.lifeHubQueries.restoreLifeItem(now, id)
            }
            if (deletedAt == null) {
                db.lifeHubQueries.updateLifeItem(
                    status = status,
                    title = title,
                    normalized_title = normTitle,
                    category = category,
                    entity_id = resolvedEntityId,
                    context_tag = contextTag,
                    attributes_json = attributesJson,
                    stale_after_days = staleAfterDays,
                    now = now,
                    id = id,
                )
                val bodyNorm = LifeHubRepository.normalizeText(listOfNotNull(title, category, entityName, contextTag).joinToString(" "))
                db.lifeHubQueries.upsertLifeItemSearch(id, spaceId, archetype, status, bodyNorm)
            } else if (existing.deleted_at == null) {
                db.lifeHubQueries.trashLifeItem(deletedAt, id)
                db.lifeHubQueries.deleteLifeItemSearch(id)
            }
        }
        return true
    }

    fun upsertSkill(
        id: String,
        spaceId: String?,
        slug: String,
        name: String,
        description: String,
        activation: String,
        allowedToolsJson: String,
        trust: String,
        sha256: String,
        bodyMd: String,
        deletedAt: Long?,
    ): Boolean {
        if (isTombstoned("skill", id)) return false
        val existing = db.skillQueries.getSkill(id).executeAsOneOrNull()
        if (existing == null) {
            db.skillQueries.insertSkill(
                id = id,
                space_id = spaceId,
                slug = slug.trim().lowercase(),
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
            if (deletedAt != null) db.skillQueries.softDeleteSkill(deletedAt, id)
        } else {
            if (existing.deleted_at != null && deletedAt == null) {
                db.skillQueries.restoreSkill(now, id)
            }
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
            if (deletedAt != null && existing.deleted_at == null) {
                db.skillQueries.softDeleteSkill(deletedAt, id)
            }
        }
        return true
    }

    fun upsertPortableSetting(key: String, value: String): Boolean {
        if (isTombstoned("setting", key)) return false
        db.settingsQueries.putSetting(key, value, now)
        return true
    }

    /** Newly synced MCP servers ALWAYS arrive `quarantined = 1, enabled = 0` with zero `secret_ref`. */
    fun upsertQuarantinedMcpServer(
        id: String,
        label: String,
        transport: String,
        endpoint: String,
        authKind: String,
        daemonId: String? = null,
    ): Boolean {
        if (isTombstoned("mcp_server", id)) return false
        val existing = db.mcpQueries.getServer(id).executeAsOneOrNull()
        if (existing != null) return false
        db.mcpQueries.insertServer(
            id = id,
            label = label.trim(),
            transport = transport,
            endpoint = endpoint.trim(),
            auth_kind = authKind,
            secret_ref = null,
            enabled = 0L,
            quarantined = 1L,
            now = now,
            lineage_id = identity.lineageId,
            epoch = identity.epoch,
            daemon_id = daemonId,
        )
        return true
    }

    /** Newly synced T3 machines ALWAYS arrive `quarantined = 1, status = signed_out` with no live secret. */
    fun upsertQuarantinedT3Machine(
        id: String,
        label: String,
        endpointUrl: String,
        environmentId: String,
        oauthClientId: String,
        modeLimit: String,
    ): Boolean {
        if (isTombstoned("t3_machine", id)) return false
        val existing = db.t3Queries.getMachine(id).executeAsOneOrNull()
        if (existing != null) return false
        db.t3Queries.insertMachine(
            id = id,
            label = label.trim(),
            endpoint_url = endpointUrl.trim(),
            environment_id = environmentId,
            oauth_client_id = oauthClientId,
            mode_limit = modeLimit,
            secret_ref = "t3/quarantined-$id",
            status = "signed_out",
            token_expires_at = null,
            quarantined = 1L,
            now = now,
            lineage_id = identity.lineageId,
            epoch = identity.epoch,
        )
        return true
    }

    /**
     * Applies a remote hard-delete tombstone (Tombstone-Wins Forever): persists in `deletion_log` and
     * permanently purges any matching local row + index entries without emitting an echo event.
     */
    fun applyTombstone(ownerKind: String, ownerId: String, deletedAt: Long): Boolean {
        val inserted = scope.recordDeletionTombstone(ownerKind, ownerId, deletedAt)
        var removedRow = false
        when (ownerKind) {
            "space" -> {
                if (db.spaceQueries.getSpace(ownerId).executeAsOneOrNull() != null) {
                    db.spaceQueries.setSpaceArchived(1L, now, ownerId)
                    removedRow = true
                }
            }
            "message" -> {
                val msg = db.messageQueries.getMessage(ownerId).executeAsOneOrNull()
                if (msg != null) {
                    db.messageQueries.relinkChildrenParent(
                        new_parent_id = msg.parent_id,
                        now = now,
                        old_parent_id = msg.id,
                    )
                    db.searchQueries.deleteDoc(ownerId)
                    db.messageQueries.deletePartsForMessage(ownerId)
                    db.messageQueries.deleteMessage(ownerId)
                    store.rawDriver().execute(null, "INSERT INTO message_fts(message_fts) VALUES ('rebuild')", 0)
                    removedRow = true
                }
            }
            "chat" -> {
                if (db.chatQueries.getChat(ownerId).executeAsOneOrNull() != null) {
                    db.searchQueries.deleteDocsForChat(ownerId)
                    db.runQueries.deleteToolCallsForChat(ownerId)
                    db.runQueries.deleteRunsForChat(ownerId)
                    db.messageQueries.deletePartsForChat(ownerId)
                    db.messageQueries.deleteMessagesForChat(ownerId)
                    db.chatQueries.deleteChat(ownerId)
                    store.rawDriver().execute(null, "INSERT INTO message_fts(message_fts) VALUES ('rebuild')", 0)
                    removedRow = true
                }
            }
            "memory" -> {
                if (db.memoryQueries.getMemoryItem(ownerId).executeAsOneOrNull() != null) {
                    db.memoryQueries.deleteMemorySearch(ownerId)
                    db.memoryQueries.deleteEmbeddingsForOwner("memory", ownerId)
                    scope.markEmbeddingsMutated()
                    db.memoryQueries.deleteSourcesForMemory(ownerId)
                    db.memoryQueries.deleteHistoryForMemory(ownerId)
                    db.memoryQueries.deleteMemoryItem(ownerId)
                    removedRow = true
                }
            }
            "note" -> {
                if (db.noteQueries.getNoteIncludingTrashed(ownerId).executeAsOneOrNull() != null) {
                    db.noteQueries.deleteChecklistForNote(ownerId)
                    db.noteQueries.deleteNote(ownerId)
                    removedRow = true
                }
            }
            "reminder" -> {
                if (db.notificationsQueries.getReminderIncludingTrashed(ownerId).executeAsOneOrNull() != null) {
                    db.notificationsQueries.deleteReminder(ownerId)
                    removedRow = true
                }
            }
            "life_item" -> {
                if (db.lifeHubQueries.getLifeItemIncludingTrashed(ownerId).executeAsOneOrNull() != null) {
                    db.lifeHubQueries.deleteLifeItemSearch(ownerId)
                    db.lifeHubQueries.deleteLifeItem(ownerId)
                    removedRow = true
                }
            }
            "skill" -> {
                if (db.skillQueries.getSkill(ownerId).executeAsOneOrNull() != null) {
                    db.skillQueries.deleteSkillPermanently(ownerId)
                    removedRow = true
                }
            }
            "mcp_server" -> {
                if (db.mcpQueries.getServer(ownerId).executeAsOneOrNull() != null) {
                    db.mcpQueries.deletePoliciesForServer(ownerId)
                    db.mcpQueries.deleteToolsForServer(ownerId)
                    db.mcpQueries.deleteServer(ownerId)
                    removedRow = true
                }
            }
            "t3_machine" -> {
                if (db.t3Queries.getMachine(ownerId).executeAsOneOrNull() != null) {
                    db.t3Queries.deleteWatchesForMachine(ownerId)
                    db.t3Queries.deleteCheckpointsForMachine(ownerId)
                    db.t3Queries.deleteThreadsForMachine(ownerId)
                    db.t3Queries.deleteProjectsForMachine(ownerId)
                    db.t3Queries.deleteMachine(ownerId)
                    removedRow = true
                }
            }
            "setting" -> {
                if (db.settingsQueries.getSetting(ownerId).executeAsOneOrNull() != null) {
                    db.settingsQueries.deleteSetting(ownerId)
                    removedRow = true
                }
            }
        }
        return inserted || removedRow
    }
}
