package dev.kira.core.database

import dev.kira.core.database.db.Approval
import dev.kira.core.database.db.Attachment
import dev.kira.core.database.db.Chat
import dev.kira.core.database.db.Effect
import dev.kira.core.database.db.Event_log
import dev.kira.core.database.db.Message
import dev.kira.core.database.db.Message_part
import dev.kira.core.database.db.Run
import dev.kira.core.database.db.Space
import dev.kira.core.database.db.Standing_rule
import dev.kira.core.database.db.Tool_call
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private fun Boolean.toLong() = if (this) 1L else 0L

/** Spaces (architecture §5.3). "Personal" is seeded on first open. */
class SpaceRepository internal constructor(private val store: KiraStore) {
    fun create(name: String, memoryScope: String = "shared", color: String? = null, instructions: String? = null): Space =
        store.write {
            require(memoryScope == "shared" || memoryScope == "isolated") { "memory scope is shared or isolated" }
            val id = newId()
            db.spaceQueries.insertSpace(
                id = id, name = name, color = color, instructions = instructions, memory_scope = memoryScope,
                now = now, lineage_id = identity.lineageId, epoch = identity.epoch,
            )
            event(id, "space", id, "create", buildJsonObject { put("name", name); put("memory_scope", memoryScope) })
            db.spaceQueries.getSpace(id).executeAsOne()
        }

    fun get(id: String): Space? = store.db.spaceQueries.getSpace(id).executeAsOneOrNull()

    fun list(): List<Space> = store.db.spaceQueries.listSpaces().executeAsList()

    fun rename(id: String, name: String) = store.write {
        val space = requireNotNull(db.spaceQueries.getSpace(id).executeAsOneOrNull()) { "no space $id" }
        db.spaceQueries.renameSpace(name = name, now = now, id = id)
        event(space.space_id, "space", id, "rename", buildJsonObject { put("name", name) })
    }

    fun setInstructions(id: String, instructions: String?) = store.write {
        val space = requireNotNull(db.spaceQueries.getSpace(id).executeAsOneOrNull()) { "no space $id" }
        db.spaceQueries.setSpaceInstructions(instructions = instructions, now = now, id = id)
        event(space.space_id, "space", id, "instructions", buildJsonObject { put("length", instructions?.length ?: 0) })
    }

    fun setArchived(id: String, archived: Boolean) = store.write {
        val space = requireNotNull(db.spaceQueries.getSpace(id).executeAsOneOrNull()) { "no space $id" }
        db.spaceQueries.setSpaceArchived(archived = archived.toLong(), now = now, id = id)
        event(space.space_id, "space", id, if (archived) "archive" else "unarchive")
    }

    /** Creates the "Personal" space when the store has no active space. Returns its id. */
    internal fun ensurePersonal(): String = store.write {
        db.spaceQueries.listSpaces().executeAsList().firstOrNull()?.id ?: create(PERSONAL_NAME).id
    }

    companion object {
        const val PERSONAL_NAME = "Personal"
    }
}

/** Chats: create, list, rename, pin, archive, trash, restore and purge (architecture §5.3). */
class ChatRepository internal constructor(private val store: KiraStore) {
    fun create(
        spaceId: String,
        title: String? = null,
        incognito: Boolean = false,
        t3MachineId: String? = null,
        t3ProjectId: String? = null,
        isHome: Boolean = false,
        parentChatId: String? = null,
        spawnSourceMessageId: String? = null,
        threadStatus: String = "idle",
        summaryReceipt: String? = null,
        titleSource: String? = null,
    ): Chat =
        store.write {
            requireNotNull(db.spaceQueries.getSpace(spaceId).executeAsOneOrNull()) { "no space $spaceId" }
            val id = newId()
            val resolvedTitleSource = titleSource ?: if (title == null) "none" else "user"
            db.chatQueries.insertChat(
                id = id,
                space_id = spaceId,
                title = title,
                title_source = resolvedTitleSource,
                pinned = if (isHome) 1L else 0L,
                t3_machine_id = t3MachineId,
                t3_project_id = t3ProjectId,
                incognito = incognito.toLong(),
                now = now,
                lineage_id = identity.lineageId,
                epoch = identity.epoch,
                is_home = isHome.toLong(),
                parent_chat_id = parentChatId,
                spawn_source_message_id = spawnSourceMessageId,
                thread_status = threadStatus,
                summary_receipt = summaryReceipt,
            )
            event(spaceId, "chat", id, "create", buildJsonObject {
                put("incognito", incognito)
                put("is_home", isHome)
            })
            db.chatQueries.getChat(id).executeAsOne()
        }

    /** Idempotently returns (or creates/promotes) the permanent Main Kira home chat for [spaceId]. */
    fun ensureHomeChat(spaceId: String): Chat = store.write {
        db.chatQueries.getHomeChat(spaceId).executeAsOneOrNull()?.let { return@write it }
        requireNotNull(db.spaceQueries.getSpace(spaceId).executeAsOneOrNull()) { "no space $spaceId" }
        val existingGeneral = db.chatQueries.listChats(spaceId, "active", 200L).executeAsList()
            .firstOrNull { it.incognito == 0L && (it.title.equals("Main Kira", ignoreCase = true) || it.title.equals("General", ignoreCase = true)) }
        if (existingGeneral != null) {
            db.chatQueries.setChatHome(is_home = 1L, now = now, id = existingGeneral.id)
            event(spaceId, "chat", existingGeneral.id, "set_home")
            return@write db.chatQueries.getChat(existingGeneral.id).executeAsOne()
        }
        val id = newId()
        db.chatQueries.insertChat(
            id = id,
            space_id = spaceId,
            title = "Main Kira",
            title_source = "auto",
            pinned = 1L,
            t3_machine_id = null,
            t3_project_id = null,
            incognito = 0L,
            now = now,
            lineage_id = identity.lineageId,
            epoch = identity.epoch,
            is_home = 1L,
            parent_chat_id = null,
            spawn_source_message_id = null,
            thread_status = "idle",
            summary_receipt = null,
        )
        event(spaceId, "chat", id, "create", buildJsonObject { put("is_home", true) })
        db.chatQueries.getChat(id).executeAsOne()
    }

    fun getHomeChat(spaceId: String): Chat? = store.db.chatQueries.getHomeChat(spaceId).executeAsOneOrNull()

    fun createThread(
        spaceId: String,
        parentChatId: String,
        spawnSourceMessageId: String?,
        title: String,
        titleSource: String = "auto",
        threadStatus: String = "running",
    ): Chat = create(
        spaceId = spaceId,
        title = title,
        titleSource = titleSource,
        parentChatId = parentChatId,
        spawnSourceMessageId = spawnSourceMessageId,
        threadStatus = threadStatus,
    )

    fun listChildThreads(spaceId: String, parentChatId: String, limit: Long = 200): List<Chat> =
        store.db.chatQueries.listChildThreads(space_id = spaceId, parent_chat_id = parentChatId, limit = limit).executeAsList()

    fun listThreadsInSpace(spaceId: String, limit: Long = 200): List<Chat> =
        store.db.chatQueries.listThreadsInSpace(space_id = spaceId, limit = limit).executeAsList()

    fun updateThreadMeta(id: String, threadStatus: String, summaryReceipt: String? = null, quiet: Boolean = false) {
        val tx: (WriteScope.() -> Unit) -> Unit = if (quiet) store::writeQuiet else store::write
        tx {
            val chat = db.chatQueries.getChat(id).executeAsOneOrNull() ?: return@tx
            db.chatQueries.updateThreadMeta(thread_status = threadStatus, summary_receipt = summaryReceipt, now = now, id = id)
            event(chat.space_id, "chat", id, "thread_meta", buildJsonObject { put("status", threadStatus) })
        }
    }

    fun get(id: String): Chat? = store.db.chatQueries.getChat(id).executeAsOneOrNull()

    fun list(spaceId: String, state: String = "active", limit: Long = 200): List<Chat> =
        store.db.chatQueries.listChats(space_id = spaceId, state = state, limit = limit).executeAsList()

    fun listForExport(spaceId: String): List<Chat> =
        store.db.chatQueries.chatsForExport(spaceId).executeAsList()

    /** Moves conversation-owned data atomically. Space memory and historical usage stay in the source space. */
    fun move(id: String, source: String, target: String): Boolean = store.write {
        val chat = db.chatQueries.getChat(id).executeAsOneOrNull() ?: return@write false
        val destination = db.spaceQueries.getSpace(target).executeAsOneOrNull()
        if (chat.space_id != source || chat.state != "active" || chat.is_home != 0L || source == target || destination?.archived != 0L) {
            return@write false
        }
        if (db.messageQueries.hasPendingChatMessages(id).executeAsOne() != 0L ||
            db.runQueries.hasPendingChatRuns(id).executeAsOne() != 0L
        ) return@write false
        // The cipher is keyed by attachment hash. Giving the target space access needs only its own metadata row.
        db.messageQueries.grantChatAttachments(target = target, source = source, chat = id)
        db.messageQueries.moveParts(target = target, chat = id)
        db.messageQueries.moveMessages(target = target, chat = id)
        db.runQueries.moveToolCalls(target = target, chat = id)
        db.runQueries.moveRuns(target = target, chat = id)
        db.searchQueries.moveSearchDocs(target = target, chat = id)
        db.chatQueries.moveChat(target = target, now = now, chat = id)
        event(target, "chat", id, "move", buildJsonObject { put("source_space_id", source) })
        true
    }

    /** [source] is `auto` for generated titles and `user` for edits; an auto title never replaces a user title. */
    fun rename(id: String, title: String, source: String = "user"): Boolean = store.write {
        require(source == "auto" || source == "user") { "title source is auto or user" }
        val chat = requireNotNull(db.chatQueries.getChat(id).executeAsOneOrNull()) { "no chat $id" }
        if (source == "auto" && chat.title_source == "user") return@write false
        db.chatQueries.renameChat(title = title, title_source = source, now = now, id = id)
        event(chat.space_id, "chat", id, "rename", buildJsonObject { put("source", source) })
        true
    }

    fun setPinned(id: String, pinned: Boolean) = store.write {
        val chat = requireNotNull(db.chatQueries.getChat(id).executeAsOneOrNull()) { "no chat $id" }
        db.chatQueries.setChatPinned(pinned = pinned.toLong(), now = now, id = id)
        event(chat.space_id, "chat", id, if (pinned) "pin" else "unpin")
    }

    /** Returns all non-trashed descendant chat IDs of [chatId] (cycle-safe BFS). */
    fun descendantIds(spaceId: String, chatId: String, includeArchived: Boolean = true): List<String> {
        val result = mutableListOf<String>()
        val visited = mutableSetOf(chatId)
        val queue = ArrayDeque<String>()
        queue.addLast(chatId)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            val children = store.db.chatQueries.listAllChildThreads(space_id = spaceId, parent_chat_id = current).executeAsList()
            for (child in children) {
                if (child.state == "trashed") continue
                if (!includeArchived && child.state != "active") continue
                if (visited.add(child.id)) {
                    result += child.id
                    queue.addLast(child.id)
                }
            }
        }
        return result
    }

    /** Re-parents direct children of [fromParentId] to [toParentId] (preventing self-parenting or cycles). */
    fun reparentDirectChildren(spaceId: String, fromParentId: String, toParentId: String?) = store.write {
        val children = db.chatQueries.listAllChildThreads(space_id = spaceId, parent_chat_id = fromParentId).executeAsList()
        for (child in children) {
            val safeTarget = toParentId?.takeIf { it != child.id && !wouldCreateCycle(child.id, it) }
            db.chatQueries.reparentChat(new_parent_id = safeTarget, now = now, id = child.id)
            event(spaceId, "chat", child.id, "reparent", buildJsonObject {
                put("from", fromParentId)
                put("to", safeTarget.orEmpty())
            })
        }
    }

    private fun wouldCreateCycle(childId: String, candidateParentId: String): Boolean {
        val seen = mutableSetOf(childId)
        var cursor: String? = candidateParentId
        while (cursor != null) {
            if (!seen.add(cursor)) return true
            cursor = store.db.chatQueries.getChat(cursor).executeAsOneOrNull()?.parent_chat_id
        }
        return false
    }

    fun archive(id: String) = archive(id, cascadeChildren = false)

    fun archive(id: String, cascadeChildren: Boolean) = store.write {
        val chat = requireNotNull(db.chatQueries.getChat(id).executeAsOneOrNull()) { "no chat $id" }
        if (chat.is_home != 0L) return@write
        if (cascadeChildren) {
            val descendants = collectDescendantsInTx(chat.space_id, id, includeArchived = false)
            descendants.forEach { descId ->
                val d = db.chatQueries.getChat(descId).executeAsOneOrNull() ?: return@forEach
                if (d.is_home == 0L && d.state == "active") {
                    db.chatQueries.setChatState(state = "archived", trashed_at = null, now = now, id = descId)
                    event(d.space_id, "chat", descId, "state", buildJsonObject { put("from", d.state); put("to", "archived") })
                }
            }
        } else {
            promoteChildrenInTx(chat.space_id, id, chat.parent_chat_id)
        }
        db.chatQueries.setChatState(state = "archived", trashed_at = null, now = now, id = id)
        event(chat.space_id, "chat", id, "state", buildJsonObject { put("from", chat.state); put("to", "archived") })
    }

    fun trash(id: String) = trash(id, cascadeChildren = false)

    fun trash(id: String, cascadeChildren: Boolean) = store.write {
        val chat = requireNotNull(db.chatQueries.getChat(id).executeAsOneOrNull()) { "no chat $id" }
        if (chat.is_home != 0L) return@write
        if (cascadeChildren) {
            val descendants = collectDescendantsInTx(chat.space_id, id, includeArchived = true)
            descendants.forEach { descId ->
                val d = db.chatQueries.getChat(descId).executeAsOneOrNull() ?: return@forEach
                if (d.is_home == 0L && d.state != "trashed") {
                    db.chatQueries.setChatState(state = "trashed", trashed_at = now, now = now, id = descId)
                    event(d.space_id, "chat", descId, "state", buildJsonObject { put("from", d.state); put("to", "trashed") })
                }
            }
        } else {
            promoteChildrenInTx(chat.space_id, id, chat.parent_chat_id)
        }
        db.chatQueries.setChatState(state = "trashed", trashed_at = now, now = now, id = id)
        event(chat.space_id, "chat", id, "state", buildJsonObject { put("from", chat.state); put("to", "trashed") })
    }

    fun restore(id: String) = setState(id, "active")

    /** Permanently deletes one chat now, only if it is already in the trash; returns whether it was deleted. */
    fun deleteTrashedNow(id: String): Boolean = purgeTrashed(Long.MAX_VALUE, onlyId = id) == 1

    private fun WriteScope.collectDescendantsInTx(spaceId: String, rootId: String, includeArchived: Boolean): List<String> {
        val result = mutableListOf<String>()
        val visited = mutableSetOf(rootId)
        val queue = ArrayDeque<String>()
        queue.addLast(rootId)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            val children = db.chatQueries.listAllChildThreads(space_id = spaceId, parent_chat_id = current).executeAsList()
            for (child in children) {
                if (child.state == "trashed") continue
                if (!includeArchived && child.state != "active") continue
                if (visited.add(child.id)) {
                    result += child.id
                    queue.addLast(child.id)
                }
            }
        }
        return result
    }

    private fun WriteScope.promoteChildrenInTx(spaceId: String, fromParentId: String, toParentId: String?) {
        val children = db.chatQueries.listAllChildThreads(space_id = spaceId, parent_chat_id = fromParentId).executeAsList()
        for (child in children) {
            val safeTarget = toParentId?.takeIf { it != child.id && it != fromParentId }
            db.chatQueries.reparentChat(new_parent_id = safeTarget, now = now, id = child.id)
        }
    }

    private fun setState(id: String, state: String) = store.write {
        val chat = requireNotNull(db.chatQueries.getChat(id).executeAsOneOrNull()) { "no chat $id" }
        if (chat.is_home != 0L && state != "active") return@write
        db.chatQueries.setChatState(state = state, trashed_at = if (state == "trashed") now else null, now = now, id = id)
        event(chat.space_id, "chat", id, "state", buildJsonObject { put("from", chat.state); put("to", state) })
    }

    /**
     * Permanently deletes chats trashed before [cutoff], with their messages, parts, runs, and event log entries
     * (Issue #29). [onlyId] limits the purge to one trashed chat, for "Delete permanently" in the trash (C-04).
     */
    fun purgeTrashed(cutoff: Long, onlyId: String? = null): Int = store.write {
        val doomed = db.chatQueries.trashedBefore(cutoff).executeAsList().filter { onlyId == null || it.id == onlyId }
        doomed.forEach { chat ->
            // Promote any surviving child chats so no dangling parent pointers remain after permanent purge.
            promoteChildrenInTx(chat.space_id, chat.id, chat.parent_chat_id)
            db.settingsQueries.deleteSetting("thread.parent_context.${chat.id}")
            // Purge event_log rows referencing this chat's entities BEFORE deleting the entities themselves.
            db.eventLogQueries.deleteEventsForToolCallsInChat(chat.id)
            db.eventLogQueries.deleteEventsForRunsInChat(chat.id)
            db.eventLogQueries.deleteEventsForMessagesInChat(chat.id)
            db.eventLogQueries.deleteEventsForEntity("chat", chat.id)
            // Foreign keys are not enforced, so dependent rows are deleted explicitly, children first.
            db.searchQueries.deleteDocsForChat(chat.id)
            db.runQueries.deleteToolCallsForChat(chat.id)
            db.runQueries.deleteRunsForChat(chat.id)
            db.messageQueries.deletePartsForChat(chat.id)
            db.messageQueries.deleteMessagesForChat(chat.id)
            db.chatQueries.deleteChat(chat.id)
            if (chat.incognito == 0L) {
                recordDeletionTombstone("chat", chat.id)
            }
            event(chat.space_id, "chat", chat.id, "purge")
        }
        if (doomed.isNotEmpty()) {
            // Rebuild FTS5 segments so purged tokens are physically removed from shadow tables too (Issue #29).
            store.rawDriver().execute(null, "INSERT INTO message_fts(message_fts) VALUES ('rebuild')", 0)
        }
        doomed.size
    }
}

/** The outcome of inserting a user message: a new row, or the existing row for the same `client_msg_id`. */
sealed interface UserMessageInsert {
    val message: Message

    data class Inserted(override val message: Message) : UserMessageInsert

    data class Duplicate(override val message: Message) : UserMessageInsert
}

/**
 * Messages and parts with the durability rules of architecture §5.4: the user message is committed as
 * `sending` before any network call, assistant replies stream as `streaming` with checkpoints, and the
 * `client_msg_id` uniqueness is the duplicate guard.
 */
class MessageRepository internal constructor(private val store: KiraStore) {
    /** Commits the user's message (state `sending`) with its text part. Re-sending the same [clientMsgId] is a no-op. */
    fun insertUserMessage(
        chatId: String,
        clientMsgId: String,
        text: String,
        parentId: String? = null,
        versionOf: String? = null,
    ): UserMessageInsert =
        store.write {
            db.messageQueries.getByClientMsgId(clientMsgId).executeAsOneOrNull()?.let {
                return@write UserMessageInsert.Duplicate(it)
            }
            val chat = requireNotNull(db.chatQueries.getChat(chatId).executeAsOneOrNull()) { "no chat $chatId" }
            val id = newId()
            insert(chat, id, "user", "sending", clientMsgId, parentId, routeId = null, versionOf = versionOf)
            putPart(chat.space_id, id, 0, "text", text, null)
            SearchIndexer.index(this, db.messageQueries.getMessage(id).executeAsOne())
            db.chatQueries.touchChat(now = now, id = chatId)
            event(chat.space_id, "message", id, "create", buildJsonObject {
                put("chat_id", chatId)
                put("role", "user")
                put("client_msg_id", clientMsgId)
                put("text_bytes", text.encodeToByteArray().size)
            })
            UserMessageInsert.Inserted(db.messageQueries.getMessage(id).executeAsOne())
        }

    /**
     * Records one finished turn of a live voice conversation (L-01, #105) as a finished message in one write, so it
     * is never picked up as a message waiting to be sent. Recording the same [clientMsgId] again returns the first.
     */
    fun insertSpokenTurn(
        chatId: String,
        clientMsgId: String,
        role: String,
        text: String,
        parentId: String?,
        routeId: String? = null,
        interrupted: Boolean = false,
    ): Message = store.write {
        require(role == "user" || role == "assistant") { "a spoken turn is the user's or the assistant's" }
        db.messageQueries.getByClientMsgId(clientMsgId).executeAsOneOrNull()?.let { return@write it }
        val chat = requireNotNull(db.chatQueries.getChat(chatId).executeAsOneOrNull()) { "no chat $chatId" }
        val id = newId()
        val state = if (interrupted) "interrupted" else "complete"
        insert(chat, id, role, state, clientMsgId, parentId, routeId = if (role == "assistant") routeId else null)
        putPart(chat.space_id, id, 0, "text", text, null)
        SearchIndexer.index(this, db.messageQueries.getMessage(id).executeAsOne())
        db.chatQueries.touchChat(now = now, id = chatId)
        event(chat.space_id, "message", id, "create", buildJsonObject {
            put("chat_id", chatId)
            put("role", role)
            put("client_msg_id", clientMsgId)
            put("source", "live_voice")
            put("state", state)
            put("text_bytes", text.encodeToByteArray().size)
        })
        db.messageQueries.getMessage(id).executeAsOne()
    }

    /** Creates the assistant reply in state `streaming`. */
    fun startAssistant(
        chatId: String,
        parentId: String,
        routeId: String?,
        clientMsgId: String,
        versionOf: String? = null,
    ): Message = store.write {
        db.messageQueries.getByClientMsgId(clientMsgId).executeAsOneOrNull()?.let { return@write it }
        val chat = requireNotNull(db.chatQueries.getChat(chatId).executeAsOneOrNull()) { "no chat $chatId" }
        val id = newId()
        insert(chat, id, "assistant", "streaming", clientMsgId, parentId, routeId, versionOf = versionOf)
        event(chat.space_id, "message", id, "create", buildJsonObject {
            put("chat_id", chatId); put("role", "assistant"); put("parent_id", parentId); put("route_id", routeId)
        })
        db.messageQueries.getMessage(id).executeAsOne()
    }

    /**
     * Reopens an existing assistant message in-place as `streaming` so HITL approvals, inline secrets,
     * and step-limit continuations extend the same turn instead of forking a `< 1/2 >` version branch.
     */
    fun reopenForContinuation(messageId: String): Message? = store.write {
        val message = db.messageQueries.getMessage(messageId).executeAsOneOrNull() ?: return@write null
        if (message.role != "assistant") return@write null
        if (message.state != "streaming") {
            db.messageQueries.setMessageStateIf(
                state = "streaming",
                error_code = null,
                now = now,
                id = messageId,
                expected = message.state,
            )
            event(message.space_id, "message", messageId, "state", buildJsonObject {
                put("from", message.state)
                put("to", "streaming")
                put("continuation", true)
            })
        }
        db.chatQueries.touchChat(now = now, id = message.chat_id)
        db.messageQueries.getMessage(messageId).executeAsOneOrNull()
    }

    /**
     * Checkpoints a part of a streaming message: appends at [idx] or replaces it (the last text part grows
     * while streaming). The event records the size only; the full text is logged when the message ends.
     */
    fun checkpoint(messageId: String, idx: Long, kind: String, body: String, ref: String? = null) = store.writeQuiet {
        val message = requireNotNull(db.messageQueries.getMessage(messageId).executeAsOneOrNull()) { "no message $messageId" }
        check(message.state == "streaming") { "message $messageId is ${message.state}, not streaming" }
        putPart(message.space_id, messageId, idx, kind, body, ref)
        event(message.space_id, "message", messageId, "checkpoint", buildJsonObject {
            put("idx", idx); put("kind", kind); put("length", body.length)
        })
    }

    /** Appends a non-streaming part (such as an `attachment` or `audio` part) onto [messageId]. */
    fun attachPart(messageId: String, kind: String, body: String, ref: String? = null): Long = store.write {
        val message = requireNotNull(db.messageQueries.getMessage(messageId).executeAsOneOrNull()) { "no message $messageId" }
        // Assistant messages reserve idx 0 (streaming TEXT) and idx 1 (REASONING_SUMMARY) for checkpoint() overwrites.
        val minIdx = if (message.role == "assistant") 2L else 0L
        val idx = maxOf(minIdx, db.messageQueries.lastPartIdx(messageId).executeAsOne() + 1)
        putPart(message.space_id, messageId, idx, kind, body, ref)
        SearchIndexer.index(this, message)
        idx
    }

    /** Next free part index of [messageId]. */
    fun nextPartIdx(messageId: String): Long = store.db.messageQueries.lastPartIdx(messageId).executeAsOne() + 1

    /** Moves [messageId] from [from] to [to]. Returns false when it was not in [from] (another writer won). */
    fun transition(messageId: String, from: String, to: String, errorCode: String? = null): Boolean = store.write {
        val message = db.messageQueries.getMessage(messageId).executeAsOneOrNull() ?: return@write false
        db.messageQueries.setMessageStateIf(state = to, error_code = errorCode, now = now, id = messageId, expected = from)
        if (db.metaQueries.rowsChanged().executeAsOne() != 1L) return@write false
        val terminal = to in TERMINAL
        if (terminal) SearchIndexer.index(this, db.messageQueries.getMessage(messageId).executeAsOne())
        val parts = if (terminal) db.messageQueries.partsFor(messageId).executeAsList() else emptyList()
        event(message.space_id, "message", messageId, "state", buildJsonObject {
            put("from", from); put("to", to); put("error_code", errorCode)
            if (terminal) {
                put("part_count", parts.size)
                put("body_bytes", parts.sumOf { it.body.encodeToByteArray().size })
            }
        })
        db.chatQueries.touchChat(now = now, id = message.chat_id)
        true
    }

    /**
     * Authoritatively reconciles a daemon-completed (or daemon-failed) assistant message over a local
     * `streaming`, stale `interrupted`, or empty `stopped` placeholder so reopening Kira after backgrounding
     * mid-turn ALWAYS displays the daemon's finished reply instead of staying stuck on `Interrupted`.
     */
    fun reconcileDaemonTurn(
        messageId: String,
        text: String,
        thinking: String? = null,
        finalState: String = "complete",
        errorCode: String? = null,
    ): Boolean = store.write {
        val message = db.messageQueries.getMessage(messageId).executeAsOneOrNull() ?: return@write false
        if (message.role != "assistant") return@write false
        val overwriteAllowed = when (message.state) {
            "streaming" -> true
            "interrupted" -> finalState == "complete" && text.isNotBlank()
            "stopped" -> finalState == "complete" && text.isNotBlank() &&
                db.messageQueries.partsFor(messageId).executeAsList().none { it.kind == "text" && it.body.isNotBlank() }
            else -> false
        }
        if (!overwriteAllowed) return@write false
        if (text.isNotBlank()) {
            putPart(message.space_id, messageId, 0L, "text", text, null)
        }
        if (!thinking.isNullOrBlank()) {
            putPart(message.space_id, messageId, 1L, "reasoning_summary", thinking, null)
        }
        db.messageQueries.setMessageStateIf(
            state = finalState,
            error_code = errorCode,
            now = now,
            id = messageId,
            expected = message.state,
        )
        if (db.metaQueries.rowsChanged().executeAsOne() != 1L) return@write false
        val updated = db.messageQueries.getMessage(messageId).executeAsOne()
        SearchIndexer.index(this, updated)
        val parts = db.messageQueries.partsFor(messageId).executeAsList()
        event(message.space_id, "message", messageId, "state", buildJsonObject {
            put("from", message.state)
            put("to", finalState)
            put("reconciled_daemon", true)
            put("error_code", errorCode)
            put("part_count", parts.size)
            put("body_bytes", parts.sumOf { it.body.encodeToByteArray().size })
        })
        db.chatQueries.touchChat(now = now, id = message.chat_id)
        true
    }

    /** Updates the attributed serving route on [messageId] (e.g. after transient failover to a backup route). */
    fun setRouteId(messageId: String, routeId: String) = store.write {
        val message = db.messageQueries.getMessage(messageId).executeAsOneOrNull() ?: return@write
        db.messageQueries.setMessageRouteId(route_id = routeId, now = now, id = messageId)
        event(message.space_id, "message", messageId, "route_failover", buildJsonObject { put("route_id", routeId) })
    }

    /** Inserts a completed assistant context-seed message when branching a new Kira thread. */
    fun insertContextSeed(
        chatId: String,
        text: String,
        routeId: String? = null,
    ): Message = store.write {
        val chat = requireNotNull(db.chatQueries.getChat(chatId).executeAsOneOrNull()) { "no chat $chatId" }
        val id = newId()
        insert(chat, id, "assistant", "complete", "seed-$id", parentId = null, routeId = routeId)
        putPart(chat.space_id, id, 0, "text", text, null)
        SearchIndexer.index(this, db.messageQueries.getMessage(id).executeAsOne())
        db.chatQueries.touchChat(now = now, id = chatId)
        db.messageQueries.getMessage(id).executeAsOne()
    }

    /**
     * Permanently deletes [id] from its chat, relinking any child messages' `parent_id` to the deleted
     * message's parent so active branch resolution remains intact, and removing its FTS index entry.
     */
    fun deleteMessage(id: String): Boolean = store.write {
        val msg = db.messageQueries.getMessage(id).executeAsOneOrNull() ?: return@write false
        db.messageQueries.relinkChildrenParent(
            new_parent_id = msg.parent_id,
            now = now,
            old_parent_id = msg.id,
        )
        db.searchQueries.deleteDoc(msg.id)
        db.messageQueries.deletePartsForMessage(msg.id)
        db.messageQueries.deleteMessage(msg.id)
        db.chatQueries.touchChat(now = now, id = msg.chat_id)
        val chat = db.chatQueries.getChat(msg.chat_id).executeAsOneOrNull()
        if (chat == null || chat.incognito == 0L) {
            recordDeletionTombstone("message", msg.id)
        }
        event(msg.space_id, "message", msg.id, "delete", buildJsonObject {
            put("chat_id", msg.chat_id)
            put("role", msg.role)
        })
        true
    }

    fun get(id: String): Message? = store.db.messageQueries.getMessage(id).executeAsOneOrNull()

    fun byClientMsgId(clientMsgId: String): Message? = store.db.messageQueries.getByClientMsgId(clientMsgId).executeAsOneOrNull()

    fun list(chatId: String): List<Message> = store.db.messageQueries.listMessages(chatId).executeAsList()

    /** The chat's last message in [list]'s order, without reading the rest of its history (#95). */
    fun latest(chatId: String): Message? = store.db.messageQueries.latestMessage(chatId).executeAsOneOrNull()

    fun parts(messageId: String): List<Message_part> = store.db.messageQueries.partsFor(messageId).executeAsList()

    /** Every part of every message in [chatId], ordered by message id and index. */
    fun partsForChat(chatId: String): List<Message_part> = store.db.messageQueries.partsForChat(chatId).executeAsList()

    fun attachmentsForChat(spaceId: String, chatId: String): List<Attachment> =
        store.db.messageQueries.attachmentsForChat(space = spaceId, chat = chatId).executeAsList()

    private fun WriteScope.insert(
        chat: Chat,
        id: String,
        role: String,
        state: String,
        clientMsgId: String,
        parentId: String?,
        routeId: String?,
        versionOf: String? = null,
    ) {
        db.messageQueries.insertMessage(
            id = id, space_id = chat.space_id, chat_id = chat.id, parent_id = parentId, branch_root_id = versionOf,
            version_of = versionOf, role = role, state = state, route_id = routeId, client_msg_id = clientMsgId,
            now = now, lineage_id = identity.lineageId, epoch = identity.epoch,
        )
    }

    private fun WriteScope.putPart(spaceId: String, messageId: String, idx: Long, kind: String, body: String, ref: String?) {
        db.messageQueries.upsertPart(
            message_id = messageId, idx = idx, space_id = spaceId, kind = kind, body = body, ref = ref,
            now = now, lineage_id = identity.lineageId, epoch = identity.epoch,
        )
    }

    companion object {
        val TERMINAL = setOf("complete", "stopped", "interrupted", "failed")
    }
}

/** Orchestrator runs and tool calls with token and cost accounting (architecture §5.3). */
class RunRepository internal constructor(private val store: KiraStore) {
    fun start(chatId: String, triggerMessageId: String): Run = store.write {
        val chat = requireNotNull(db.chatQueries.getChat(chatId).executeAsOneOrNull()) { "no chat $chatId" }
        val id = newId()
        db.runQueries.insertRun(
            id = id, space_id = chat.space_id, chat_id = chatId, trigger_message_id = triggerMessageId,
            now = now, lineage_id = identity.lineageId, epoch = identity.epoch,
        )
        event(chat.space_id, "run", id, "create", buildJsonObject { put("chat_id", chatId); put("trigger_message_id", triggerMessageId) })
        db.runQueries.getRun(id).executeAsOne()
    }

    fun recordUsage(runId: String, usage: RunUsage) = store.write {
        val run = requireNotNull(db.runQueries.getRun(runId).executeAsOneOrNull()) { "no run $runId" }
        db.runQueries.setRunUsage(
            steps = usage.steps, tokens_in = usage.tokensIn, tokens_cached = usage.tokensCached,
            tokens_out = usage.tokensOut, audio_seconds = usage.audioSeconds, cost_micros = usage.costMicros,
            route_ids = usage.routeIds.joinToString(","), now = now, id = runId,
        )
        event(run.space_id, "run", runId, "usage", buildJsonObject {
            put("steps", usage.steps); put("tokens_in", usage.tokensIn); put("tokens_cached", usage.tokensCached)
            put("tokens_out", usage.tokensOut); put("cost_micros", usage.costMicros)
        })
    }

    fun transition(runId: String, from: String, to: String): Boolean = store.write {
        val run = db.runQueries.getRun(runId).executeAsOneOrNull() ?: return@write false
        db.runQueries.setRunStateIf(state = to, now = now, id = runId, expected = from)
        if (db.metaQueries.rowsChanged().executeAsOne() != 1L) return@write false
        event(run.space_id, "run", runId, "state", buildJsonObject { put("from", from); put("to", to) })
        true
    }

    fun get(id: String): Run? = store.db.runQueries.getRun(id).executeAsOneOrNull()

    fun forChat(chatId: String): List<Run> = store.db.runQueries.runsForChat(chatId).executeAsList()

    fun startToolCall(runId: String, tool: String, argsJson: String, tainted: Boolean, quiet: Boolean = false): Tool_call {
        val tx: (WriteScope.() -> Tool_call) -> Tool_call = if (quiet) store::writeQuiet else store::write
        return tx {
            val run = requireNotNull(db.runQueries.getRun(runId).executeAsOneOrNull()) { "no run $runId" }
            val id = newId()
            val taintedLong = tainted.toLong()
            db.runQueries.insertToolCall(
                id = id, space_id = run.space_id, run_id = runId, tool = tool, args_json = argsJson,
                tainted = taintedLong, now = now, lineage_id = identity.lineageId, epoch = identity.epoch,
            )
            event(run.space_id, "tool_call", id, "create", buildJsonObject { put("run_id", runId); put("tool", tool); put("tainted", tainted) })
            Tool_call(
                id = id,
                space_id = run.space_id,
                run_id = runId,
                tool = tool,
                args_json = argsJson,
                status = "running",
                tainted = taintedLong,
                result_part_ref = null,
                duration_ms = null,
                created_at = now,
                updated_at = now,
                lineage_id = identity.lineageId,
                epoch = identity.epoch,
            )
        }
    }

    fun finishToolCall(id: String, spaceId: String, status: String, resultPartRef: String?, durationMs: Long?, quiet: Boolean = false) {
        val tx: (WriteScope.() -> Unit) -> Unit = if (quiet) store::writeQuiet else store::write
        tx {
            val dbStatus = if (status in ALLOWED_TOOL_CALL_STATUSES) status else "failed"
            db.runQueries.finishToolCall(status = dbStatus, result_part_ref = resultPartRef, duration_ms = durationMs, now = now, id = id)
            event(spaceId, "tool_call", id, "state", buildJsonObject { put("to", dbStatus); put("duration_ms", durationMs) })
        }
    }

    companion object {
        private val ALLOWED_TOOL_CALL_STATUSES = setOf("pending", "running", "succeeded", "failed", "denied", "cancelled")
    }

    fun toolCalls(runId: String): List<Tool_call> = store.db.runQueries.toolCallsForRun(runId).executeAsList()

    /** Fetches all tool calls for every run in [chatId] in a single indexed join (eliminates N+1 per-run queries). */
    fun toolCallsForChat(chatId: String): List<Tool_call> =
        store.db.runQueries.toolCallsForChat(chatId).executeAsList()
}

data class RunUsage(
    val steps: Long = 0,
    val tokensIn: Long = 0,
    val tokensCached: Long = 0,
    val tokensOut: Long = 0,
    val audioSeconds: Double = 0.0,
    val costMicros: Long = 0,
    val routeIds: List<String> = emptyList(),
)

/**
 * Effect and approval records. The state machine itself is enforced by the effect broker (T-R1-CORE-*);
 * this repository makes each transition a compare-and-set and keeps approvals single-use: the approval is
 * consumed in the same transaction that moves the effect to `dispatching`.
 */
class EffectRepository internal constructor(private val store: KiraStore) {
    fun propose(spaceId: String, runId: String?, kind: String, target: String, ceoJson: String, ceoHash: String, supersedes: String? = null): Effect =
        store.write {
            val id = newId()
            db.effectQueries.insertEffect(
                id = id, space_id = spaceId, run_id = runId, kind = kind, target = target, ceo_json = ceoJson,
                ceo_hash = ceoHash, client_request_id = newId(), supersedes = supersedes, now = now,
                lineage_id = identity.lineageId, epoch = identity.epoch,
            )
            event(spaceId, "effect", id, "create", buildJsonObject {
                put("kind", kind); put("target", target); put("ceo_hash", ceoHash); put("supersedes", supersedes)
            })
            db.effectQueries.getEffect(id).executeAsOne()
        }

    fun get(id: String): Effect? = store.db.effectQueries.getEffect(id).executeAsOneOrNull()

    fun inState(state: String): List<Effect> = store.db.effectQueries.effectsInState(state).executeAsList()

    fun approvals(effectId: String): List<Approval> = store.db.effectQueries.approvalsForEffect(effectId).executeAsList()

    /** Adds a standing rule: effects of [tool] whose target matches [targetSelector] need no prompt until [expiresAt]. */
    fun addStandingRule(spaceId: String, tool: String, targetSelector: String, expiresAt: Long?): Standing_rule = store.write {
        val id = newId()
        db.effectQueries.insertStandingRule(
            id = id, space_id = spaceId, tool = tool, target_selector = targetSelector, expires_at = expiresAt,
            now = now, lineage_id = identity.lineageId, epoch = identity.epoch,
        )
        event(spaceId, "standing_rule", id, "create", buildJsonObject {
            put("tool", tool); put("target_selector", targetSelector); put("expires_at", expiresAt)
        })
        db.effectQueries.standingRulesFor(tool = tool, now = now).executeAsList().first { it.id == id }
    }

    /** Unexpired standing rules for [tool] in [spaceId]. */
    fun standingRules(spaceId: String, tool: String, now: Long): List<Standing_rule> =
        store.db.effectQueries.standingRulesFor(tool = tool, now = now).executeAsList().filter { it.space_id == spaceId }

    fun deleteStandingRule(id: String, spaceId: String) = store.write {
        db.effectQueries.deleteStandingRule(id)
        event(spaceId, "standing_rule", id, "delete")
    }

    /** Compare-and-set transition. Moving to `dispatching` goes through [beginDispatch] only. */
    fun transition(effectId: String, from: String, to: String, lastError: String? = null): Boolean = store.write {
        require(to != "dispatching") { "use beginDispatch" }
        val effect = db.effectQueries.getEffect(effectId).executeAsOneOrNull() ?: return@write false
        db.effectQueries.setEffectStateIf(state = to, last_error = lastError, now = now, id = effectId, expected = from)
        if (db.metaQueries.rowsChanged().executeAsOne() != 1L) return@write false
        event(effect.space_id, "effect", effectId, "state", buildJsonObject { put("from", from); put("to", to); put("last_error", lastError) })
        true
    }

    /** Records the user's decision for the effect's exact CEO hash. */
    fun recordDecision(effectId: String, approved: Boolean, standingRuleId: String? = null): String = store.write {
        val effect = requireNotNull(db.effectQueries.getEffect(effectId).executeAsOneOrNull()) { "no effect $effectId" }
        val id = newId()
        db.effectQueries.insertApproval(
            id = id, space_id = effect.space_id, effect_id = effectId, ceo_hash = effect.ceo_hash,
            decision = if (approved) "approved" else "denied", now = now, standing_rule_id = standingRuleId,
            lineage_id = identity.lineageId, epoch = identity.epoch,
        )
        event(effect.space_id, "approval", id, "create", buildJsonObject {
            put("effect_id", effectId); put("decision", if (approved) "approved" else "denied"); put("ceo_hash", effect.ceo_hash)
        })
        id
    }

    /**
     * Consumes [approvalId] and moves the effect from `approved` to `dispatching`, in one transaction. Fails when
     * the approval was already used, was a denial, or was given for a different CEO hash.
     */
    fun beginDispatch(effectId: String, approvalId: String): Effect = store.write {
        val effect = requireNotNull(db.effectQueries.getEffect(effectId).executeAsOneOrNull()) { "no effect $effectId" }
        val approval = db.effectQueries.getApproval(approvalId).executeAsOneOrNull()
        if (approval == null || approval.effect_id != effectId) throw StoreConflictException("approval does not belong to this effect")
        db.effectQueries.consumeApproval(now = now, id = approvalId, ceo_hash = effect.ceo_hash)
        if (db.metaQueries.rowsChanged().executeAsOne() != 1L) {
            throw StoreConflictException("approval is used, denied or for another CEO")
        }
        db.effectQueries.beginEffectAttempt(now = now, id = effectId)
        if (db.metaQueries.rowsChanged().executeAsOne() != 1L) {
            throw StoreConflictException("effect is ${effect.state}, not approved")
        }
        event(effect.space_id, "approval", approvalId, "consume", buildJsonObject { put("effect_id", effectId) })
        event(effect.space_id, "effect", effectId, "state", buildJsonObject {
            put("from", "approved"); put("to", "dispatching"); put("attempt", effect.attempt + 1)
        })
        db.effectQueries.getEffect(effectId).executeAsOne()
    }
}

/** Reads the append-only event log (the R2 replication source) and compacts it. */
class EventLogReader internal constructor(private val store: KiraStore) {
    fun since(afterSeq: Long, limit: Long = 500): List<Event_log> =
        store.db.eventLogQueries.eventsSince(after = afterSeq, limit = limit).executeAsList()

    fun forEntity(entity: String, entityId: String): List<Event_log> =
        store.db.eventLogQueries.eventsFor(entity = entity, entity_id = entityId).executeAsList()

    fun count(): Long = store.db.eventLogQueries.countEvents().executeAsOne()

    /** Deletes events older than [retentionMillis] (90 days in R1). Returns the number deleted. */
    fun compact(retentionMillis: Long = RETENTION_MILLIS): Long = store.write {
        db.eventLogQueries.compactEventsBefore(now - retentionMillis)
        db.metaQueries.rowsChanged().executeAsOne()
    }

    /** Enqueues an idempotent scheduled compaction job on the outbox (Issue #29). */
    fun scheduleCompaction(): Boolean = store.write {
        enqueue(COMPACT_JOB_KIND, "$COMPACT_JOB_KIND:${now / 86_400_000L}", "{}")
    }

    fun compactionHandler(retentionMillis: Long = RETENTION_MILLIS): Pair<String, OutboxHandler> =
        COMPACT_JOB_KIND to outboxHandler { compact(retentionMillis) }

    companion object {
        const val COMPACT_JOB_KIND: String = "event_log.compact"
        const val RETENTION_MILLIS = 90L * 24 * 60 * 60 * 1000
    }
}
