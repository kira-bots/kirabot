package dev.kira.core.database

import dev.kira.core.common.ArabicNormalizer
import dev.kira.core.database.db.Attachment
import dev.kira.core.database.db.Budget
import dev.kira.core.database.db.Chat
import dev.kira.core.database.db.Checklist_item
import dev.kira.core.database.db.Inbox_item
import dev.kira.core.database.db.Mcp_server
import dev.kira.core.database.db.Memory_history
import dev.kira.core.database.db.Memory_item
import dev.kira.core.database.db.Memory_source
import dev.kira.core.database.db.Message
import dev.kira.core.database.db.Message_part
import dev.kira.core.database.db.Note
import dev.kira.core.database.db.Provider_account
import dev.kira.core.database.db.Reminder
import dev.kira.core.database.db.Route
import dev.kira.core.database.db.Space
import dev.kira.core.database.db.Standing_rule
import dev.kira.core.database.db.T3_machine
import dev.kira.core.database.db.Usage_record

data class StoreSnapshot(
    val spaces: List<Space>,
    val chats: List<Chat>,
    val messages: List<Message>,
    val messageParts: List<Message_part>,
    val memories: List<Memory_item>,
    val memorySources: List<Memory_source>,
    val memoryHistory: List<Memory_history>,
    val notes: List<Note>,
    val checklistItems: List<Checklist_item>,
    val attachments: List<Attachment>,
    val reminders: List<Reminder>,
    val inboxItems: List<Inbox_item>,
    val providerAccounts: List<Provider_account>,
    val routes: List<Route>,
    val usageRecords: List<Usage_record>,
    val budgets: List<Budget>,
    val standingRules: List<Standing_rule>,
    val settings: Map<String, String>,
    val mcpServers: List<Mcp_server>,
    val t3Machines: List<T3_machine>,
)

/**
 * Atomic, idempotent snapshot export & restore operations inside [KiraStore] (T-R1-DATA-04, Issue #13).
 * Preserves original IDs, assistant messages, archived chats, memory provenance/sensitivity/history,
 * notes + checklists, attachments, reminders, inbox, non-secret provider accounts & routes, usage,
 * budgets, standing rules, and quarantined MCP/T3 entries inside one SQLite transaction.
 */
class BackupSnapshotOps internal constructor(private val store: KiraStore) {
    fun captureSnapshot(): StoreSnapshot = store.readSnapshot {
        val spaces = store.db.spaceQueries.listAllSpaces().executeAsList()
        val chats = spaces.flatMap { sp ->
            store.db.chatQueries.listChats(sp.id, "active", 100_000L).executeAsList() +
                store.db.chatQueries.listChats(sp.id, "archived", 100_000L).executeAsList()
        }.distinctBy { it.id }.filter { it.incognito == 0L }
        val messages = chats.flatMap { ch -> store.db.messageQueries.listMessages(ch.id).executeAsList() }
        val parts = chats.flatMap { ch -> store.db.messageQueries.partsForChat(ch.id).executeAsList() }
        val memories = store.db.memoryQueries.listAllMemories().executeAsList()
        val memSources = memories.flatMap { m -> store.db.memoryQueries.sourcesForMemory(m.id).executeAsList() }
        val memHistory = memories.flatMap { m -> store.db.memoryQueries.historyForMemory(m.id).executeAsList() }
        val notes = spaces.flatMap { sp -> store.db.noteQueries.listNotesInSpace(sp.id, 100_000L).executeAsList() }
        val checklists = notes.flatMap { n -> store.db.noteQueries.listChecklistForNote(n.id).executeAsList() }
        val attachments = spaces.flatMap { sp -> store.db.messageQueries.listAttachmentsInSpace(sp.id).executeAsList() }
        val reminders = spaces.flatMap { sp -> store.db.notificationsQueries.listRemindersInSpace(sp.id).executeAsList() }
        val inbox = store.db.notificationsQueries.listActiveInbox(100_000L).executeAsList()
        val accounts = store.db.providerQueries.listAccounts().executeAsList()
        val routes = store.db.providerQueries.listRoutes().executeAsList()
        val usage = store.db.usageQueries.listUsageSince(0L).executeAsList()
        val budgets = store.db.usageQueries.listBudgets().executeAsList()
        val standingRules = store.db.effectQueries.listAllStandingRules().executeAsList()
        val settings = store.db.settingsQueries.listSettings().executeAsList().associate { it.key to it.value_ }
        val mcpServers = store.db.mcpQueries.listServers().executeAsList()
        val t3Machines = store.db.t3Queries.listMachines().executeAsList()
        StoreSnapshot(
            spaces = spaces,
            chats = chats,
            messages = messages,
            messageParts = parts,
            memories = memories,
            memorySources = memSources,
            memoryHistory = memHistory,
            notes = notes,
            checklistItems = checklists,
            attachments = attachments,
            reminders = reminders,
            inboxItems = inbox,
            providerAccounts = accounts,
            routes = routes,
            usageRecords = usage,
            budgets = budgets,
            standingRules = standingRules,
            settings = settings,
            mcpServers = mcpServers,
            t3Machines = t3Machines,
        )
    }

    /** Runs [block] inside a single atomic transaction on [store] exposing [RestoreScope]. */
    fun <T> restoreAtomic(block: RestoreScope.() -> T): T = store.write {
        RestoreScope(this).block()
    }
}

private val SHA256_HEX_REGEX = Regex("^[0-9a-f]{64}$")

/** Idempotent original-ID restore primitives usable only inside [BackupSnapshotOps.restoreAtomic]. */
class RestoreScope internal constructor(private val scope: WriteScope) {
    private val db get() = scope.db
    private val now get() = scope.now
    private val identity get() = scope.identity

    private val existingUsageIds by lazy {
        db.usageQueries.listUsageSince(0L).executeAsList().mapTo(mutableSetOf()) { it.id }
    }
    private val existingBudgetIds by lazy {
        db.usageQueries.listBudgets().executeAsList().mapTo(mutableSetOf()) { it.id }
    }

    /** Existing Personal Spaces an incoming Space has already been merged into during this restore (#92). */
    private val mergedPersonalSpaces = mutableSetOf<String>()

    fun restoreSpace(
        id: String,
        name: String,
        memoryScope: String,
        color: String?,
        instructions: String?,
        archived: Boolean,
    ): String {
        val existing = db.spaceQueries.getSpace(id).executeAsOneOrNull()
        if (existing != null) return existing.id
        // Reuse the default Personal space when restoring into a freshly opened store so we don't duplicate Personal.
        // Only one incoming Space can merge into it, and only one with the same memory policy: an isolated Space that
        // happens to be named Personal keeps its own identity and isolation (#92).
        val personal = if (name == SpaceRepository.PERSONAL_NAME) {
            db.spaceQueries.listAllSpaces().executeAsList().firstOrNull {
                it.name == SpaceRepository.PERSONAL_NAME && it.memory_scope == memoryScope && it.id !in mergedPersonalSpaces
            }
        } else {
            null
        }
        if (personal != null) {
            mergedPersonalSpaces += personal.id
            return personal.id
        }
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
        if (archived) {
            db.spaceQueries.setSpaceArchived(1L, now, id)
        }
        return id
    }

    fun restoreChat(
        id: String,
        spaceId: String,
        title: String?,
        titleSource: String,
        pinned: Boolean,
        state: String,
        t3MachineId: String?,
        t3ProjectId: String?,
        incognito: Boolean,
        isHome: Boolean = false,
        parentChatId: String? = null,
        spawnSourceMessageId: String? = null,
        threadStatus: String = "idle",
        summaryReceipt: String? = null,
    ): Boolean {
        if (db.chatQueries.getChat(id).executeAsOneOrNull() != null) return false
        db.chatQueries.insertChat(
            id = id,
            space_id = spaceId,
            title = title,
            title_source = titleSource,
            pinned = if (pinned || isHome) 1L else 0L,
            t3_machine_id = t3MachineId,
            t3_project_id = t3ProjectId,
            incognito = if (incognito) 1L else 0L,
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
        return true
    }

    fun restoreMessage(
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

    fun restoreMemory(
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
        sources: List<RestoredMemorySource>,
        history: List<RestoredMemoryHistory>,
    ): Boolean {
        val existing = db.memoryQueries.getMemoryItem(id).executeAsOneOrNull()
        if (existing != null) {
            if (existing.deleted_at == null) return false
            db.memoryQueries.restoreMemoryItem(now, id)
            db.memoryQueries.upsertMemorySearch(
                memory_id = id,
                space_id = existing.space_id,
                scope = existing.scope,
                status = existing.status,
                body_norm = ArabicNormalizer.normalizeText(
                    listOf(existing.subject, existing.predicate, existing.value_text, existing.display_text, existing.search_terms)
                        .filter { it.isNotBlank() }
                        .joinToString(" "),
                ),
            )
            return true
        }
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
        if (supersededBy != null) {
            db.memoryQueries.updateMemoryStatus(status, validTo, supersededBy, now, id)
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
                db.memoryQueries.insertMemoryHistory(
                    id = h.id,
                    memory_id = id,
                    change = h.change,
                    before_json = h.beforeJson,
                    after_json = h.afterJson,
                    reason = h.reason,
                    now = h.at,
                    by_actor = h.byActor,
                )
            }
        }
        db.memoryQueries.upsertMemorySearch(
            memory_id = id,
            space_id = spaceId,
            scope = scopeKind,
            status = status,
            body_norm = ArabicNormalizer.normalizeText("$displayText $subject $predicate $valueText"),
        )
        return true
    }

    fun restoreNote(
        id: String,
        spaceId: String,
        title: String,
        body: String,
        pinned: Boolean,
        checklist: List<RestoredChecklistItem>,
    ): Boolean {
        val existing = db.noteQueries.getNoteIncludingTrashed(id).executeAsOneOrNull()
        if (existing != null) {
            if (existing.deleted_at == null) return false
            db.noteQueries.restoreNote(now, id)
            return true
        }
        db.noteQueries.insertNote(id, spaceId, title, body, if (pinned) 1L else 0L, now, identity.lineageId, identity.epoch)
        val existingItems = db.noteQueries.listChecklistForNote(id).executeAsList().mapTo(mutableSetOf()) { it.id }
        for (item in checklist) {
            if (item.id !in existingItems) {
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
        }
        return true
    }

    fun restoreAttachmentMetadata(
        spaceId: String,
        sha256: String,
        mime: String,
        bytes: Long,
        @Suppress("UNUSED_PARAMETER") encPath: String,
        width: Long?,
        height: Long?,
        pages: Long?,
        extractedTextRef: String?,
    ) {
        val cleanSha = sha256.trim().lowercase()
        if (!SHA256_HEX_REGEX.matches(cleanSha)) return
        val canonicalEncPath = "blobs/${cleanSha.take(2)}/$cleanSha.enc"
        db.messageQueries.insertAttachment(
            sha256 = cleanSha,
            space_id = spaceId,
            mime = mime,
            bytes = bytes,
            enc_path = canonicalEncPath,
            width = width,
            height = height,
            pages = pages,
            now = now,
            lineage_id = identity.lineageId,
            epoch = identity.epoch,
        )
        if (extractedTextRef != null) {
            db.messageQueries.setAttachmentExtractedText(
                extracted_text_ref = extractedTextRef,
                pages = pages,
                now = now,
                space_id = spaceId,
                sha256 = cleanSha,
            )
        }
    }

    fun restoreReminder(
        id: String,
        spaceId: String,
        title: String,
        notes: String,
        dueAt: Long,
        timezone: String,
        localIso: String,
        state: String,
        sourceMemoryId: String?,
    ): Boolean {
        val existing = db.notificationsQueries.getReminderIncludingTrashed(id).executeAsOneOrNull()
        if (existing != null) {
            if (existing.deleted_at == null) return false
            db.notificationsQueries.restoreReminder(now, id)
            return true
        }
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
        if (state != "scheduled") {
            db.notificationsQueries.updateReminderState(state, now, id)
        }
        return true
    }

    fun restoreInboxItem(
        id: String,
        spaceId: String,
        kind: String,
        title: String,
        body: String,
        deepLink: String,
        dedupeKey: String,
        priority: String,
    ) {
        db.notificationsQueries.insertInboxItem(id, spaceId, kind, title, body, deepLink, dedupeKey, priority, now)
    }

    fun restoreProviderAccount(
        id: String,
        label: String,
        dialect: String,
        authKind: String,
        baseUrl: String,
        allowCleartext: Boolean,
        extraHeadersJson: String,
        enabled: Boolean,
    ): Boolean {
        if (db.providerQueries.getAccount(id).executeAsOneOrNull() != null) return false
        db.providerQueries.insertAccount(
            id = id,
            label = label,
            dialect = dialect,
            auth_kind = authKind,
            base_url = baseUrl,
            allow_cleartext = if (allowCleartext) 1L else 0L,
            secret_ref = null, // secrets are NEVER exported or restored from backup
            extra_headers_json = extraHeadersJson,
            enabled = if (enabled) 1L else 0L,
            validated_at = null,
            now = now,
            lineage_id = identity.lineageId,
            epoch = identity.epoch,
        )
        return true
    }

    fun restoreRoute(
        id: String,
        accountId: String,
        modelId: String,
        displayName: String,
        role: String?,
        priority: Long,
        enabled: Boolean,
        capabilitiesJson: String,
        optionsJson: String,
    ): Boolean {
        if (db.providerQueries.getRoute(id).executeAsOneOrNull() != null) return false
        if (db.providerQueries.getAccount(accountId).executeAsOneOrNull() == null) return false
        db.providerQueries.insertRoute(
            id = id,
            account_id = accountId,
            model_id = modelId,
            display_name = displayName,
            role = role,
            priority = priority,
            enabled = if (enabled) 1L else 0L,
            capabilities_json = capabilitiesJson,
            options_json = optionsJson,
            now = now,
            lineage_id = identity.lineageId,
            epoch = identity.epoch,
        )
        return true
    }

    fun restoreUsageRecord(
        id: String,
        spaceId: String,
        chatId: String?,
        runId: String?,
        accountId: String,
        routeId: String,
        modelId: String,
        tokensIn: Long,
        tokensCached: Long,
        tokensCacheWrite: Long,
        tokensOut: Long,
        audioInSeconds: Double,
        audioOutSeconds: Double,
        costMicros: Long,
        estimated: Boolean,
        priceVersion: String,
        createdAt: Long,
    ) {
        if (!existingUsageIds.add(id)) return
        db.usageQueries.insertUsage(
            id = id,
            space_id = spaceId,
            chat_id = chatId,
            run_id = runId,
            account_id = accountId,
            route_id = routeId,
            model_id = modelId,
            tokens_in = tokensIn,
            tokens_cached = tokensCached,
            tokens_cache_write = tokensCacheWrite,
            tokens_out = tokensOut,
            audio_in_seconds = audioInSeconds,
            audio_out_seconds = audioOutSeconds,
            cost_micros = costMicros,
            estimated = if (estimated) 1L else 0L,
            price_version = priceVersion,
            now = createdAt,
            lineage_id = identity.lineageId,
            epoch = identity.epoch,
            trigger_message_id = null,
            purpose = "chat",
            tokens_reasoning = 0L,
            latency_ms = 0L,
        )
    }

    fun restoreBudget(
        id: String,
        accountId: String?,
        periodKind: String,
        limitMicros: Long,
        warnPercent: Long,
        blockOnExceed: Boolean,
    ) {
        if (!existingBudgetIds.add(id)) return
        db.usageQueries.insertBudget(
            id = id,
            account_id = accountId,
            period_kind = periodKind,
            limit_micros = limitMicros,
            warn_percent = warnPercent,
            block_on_exceed = if (blockOnExceed) 1L else 0L,
            now = now,
            lineage_id = identity.lineageId,
            epoch = identity.epoch,
        )
    }

    fun restoreSetting(key: String, value: String) {
        db.settingsQueries.putSetting(key, value, now)
    }

    fun restoreQuarantinedMcpServer(
        id: String,
        label: String,
        transport: String,
        endpoint: String,
        authKind: String,
        daemonId: String? = null,
    ): Boolean {
        if (db.mcpQueries.getServer(id).executeAsOneOrNull() != null) return false
        db.mcpQueries.insertServer(
            id = id,
            label = label,
            transport = transport,
            endpoint = endpoint,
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

    fun restoreQuarantinedT3Machine(
        id: String,
        label: String,
        endpointUrl: String,
        environmentId: String,
        oauthClientId: String,
        modeLimit: String,
    ): Boolean {
        if (db.t3Queries.getMachine(id).executeAsOneOrNull() != null) return false
        db.t3Queries.insertMachine(
            id = id,
            label = label,
            endpoint_url = endpointUrl,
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
}

data class RestoredMessagePart(val idx: Long, val kind: String, val body: String, val ref: String?)

data class RestoredMemorySource(
    val messageId: String,
    val quoteSpanStart: Long,
    val quoteSpanEnd: Long,
    val quoteText: String,
    val role: String,
    val extractedByRoute: String?,
    val createdAt: Long,
)

data class RestoredMemoryHistory(
    val id: String,
    val change: String,
    val beforeJson: String?,
    val afterJson: String?,
    val reason: String?,
    val at: Long,
    val byActor: String,
)

data class RestoredChecklistItem(val id: String, val text: String, val done: Boolean, val position: Long)
