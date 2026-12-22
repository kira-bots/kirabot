package dev.kira.domain.conversations

import dev.kira.core.common.KiraClock
import dev.kira.core.database.KiraStore
import dev.kira.core.database.OutboxHandler
import dev.kira.core.database.outboxHandler
import dev.kira.core.database.storeDispatcher
import dev.kira.core.database.toModel
import dev.kira.core.model.Chat
import dev.kira.core.model.ChatId
import dev.kira.core.model.KiraError
import dev.kira.core.model.Message
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.core.model.TitleSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Heuristic and model-assisted chat title generation (T-R1-CORE-04).
 * Never replaces a user-authored title (`TitleSource.USER`).
 */
object TitleService {
    private const val MAX_TITLE_CHARS = 60

    /** Produces a clean one-line heuristic title from the first user prompt until ORCH-02 Fast model runs. */
    fun heuristicTitle(firstUserPrompt: String): String {
        val line = firstUserPrompt.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: "New chat"
        val collapsed = line.replace(Regex("\\s+"), " ")
        return if (collapsed.length <= MAX_TITLE_CHARS) collapsed else collapsed.take(MAX_TITLE_CHARS - 1).trimEnd() + "…"
    }

    fun applyAutoTitle(store: KiraStore, chatId: ChatId, title: String): Boolean {
        val clean = title.trim()
        if (clean.isEmpty()) return false
        return store.chats.rename(chatId.value, clean, TitleSource.AUTO.wire)
    }
}

/** Quick-action prompt templates shipped in R1 (T-R1-CORE-04, product spec C-13). */
data class QuickActionTemplate(
    val id: String,
    val titleEn: String,
    val titleAr: String,
    val promptPrefix: String,
)

object TemplateService {
    val defaults: List<QuickActionTemplate> = listOf(
        QuickActionTemplate("summarize", "Summarize", "لخّص", "Summarize the following clearly and concisely:\n\n"),
        QuickActionTemplate("translate_ar", "Translate to Arabic", "ترجم للعربية", "Translate into natural Arabic:\n\n"),
        QuickActionTemplate("translate_en", "Translate to English", "ترجم للإنجليزية", "Translate into clear English:\n\n"),
        QuickActionTemplate("rewrite", "Improve writing", "حسّن الصياغة", "Rewrite for clarity and conciseness while preserving meaning:\n\n"),
        QuickActionTemplate("extract_tasks", "Extract action items", "استخرج المهام", "Extract all concrete action items, owners and dates:\n\n"),
        QuickActionTemplate("t3_status", "T3 machines status", "حالة أجهزة T3", "/t3 status"),
    )
}

@Serializable
data class ChatExportV1(
    val schema: String = SCHEMA_ID,
    val exportedAtEpochMillis: Long,
    val spaceId: String,
    val chatId: String,
    val title: String?,
    val createdAt: Long,
    val updatedAt: Long,
    val messages: List<ExportedMessage>,
    val attachments: List<ExportedAttachment> = emptyList(),
) {
    companion object {
        const val SCHEMA_ID: String = "kira-chat-export-v1"
    }
}

@Serializable
data class ExportedMessage(
    val id: String,
    val role: String,
    val state: String,
    val routeId: String?,
    val createdAt: Long,
    val parts: List<ExportedPart>,
    val parentId: String? = null,
    val versionOf: String? = null,
    val branchRootId: String? = null,
)

@Serializable
data class ExportedPart(
    val index: Int,
    val kind: String,
    val body: String,
    val ref: String?,
)

@Serializable
data class ExportedAttachment(val sha256: String, val mime: String, val bytes: Long)

@Serializable
data class SpaceExportV1(
    val schema: String = "kira-space-export-v1",
    val spaceId: String,
    val name: String,
    val chats: List<ChatExportV1>,
)

/**
 * Conversation lifecycle management, scheduled trash purge and plaintext Markdown/JSON export
 * (T-R1-CORE-04, AT-CHAT-06, AT-CHAT-09).
 */
class ConversationManagementService(
    private val store: KiraStore,
    private val clock: KiraClock = KiraClock.System,
    private val io: CoroutineDispatcher = storeDispatcher,
) {
    private val json = Json { prettyPrint = true; encodeDefaults = true }

    suspend fun createChat(spaceId: SpaceId, title: String? = null, incognito: Boolean = false): Outcome<Chat> =
        withContext(io) {
            runCatchingOutcome { store.chats.create(spaceId.value, title?.trim()?.takeIf { it.isNotEmpty() }, incognito).toModel() }
        }

    suspend fun renameChat(spaceId: SpaceId, chatId: ChatId, title: String): Outcome<Boolean> = withContext(io) {
        runCatchingOutcome {
            require(title.isNotBlank()) { "title is blank" }
            requireChatInSpace(spaceId, chatId)
            store.chats.rename(chatId.value, title.trim(), TitleSource.USER.wire)
        }
    }

    suspend fun setPinned(spaceId: SpaceId, chatId: ChatId, pinned: Boolean): Outcome<Unit> = withContext(io) {
        runCatchingOutcome {
            requireChatInSpace(spaceId, chatId)
            store.chats.setPinned(chatId.value, pinned)
        }
    }

    suspend fun archive(spaceId: SpaceId, chatId: ChatId, cascadeChildren: Boolean = false): Outcome<Unit> = withContext(io) {
        runCatchingOutcome {
            requireChatInSpace(spaceId, chatId)
            store.chats.archive(chatId.value, cascadeChildren = cascadeChildren)
        }
    }

    suspend fun move(spaceId: SpaceId, chatId: ChatId, target: SpaceId): Outcome<Boolean> = withContext(io) {
        runCatchingOutcome { store.chats.move(chatId.value, source = spaceId.value, target = target.value) }
    }

    suspend fun trash(spaceId: SpaceId, chatId: ChatId, cascadeChildren: Boolean = false): Outcome<Unit> = withContext(io) {
        runCatchingOutcome {
            requireChatInSpace(spaceId, chatId)
            store.chats.trash(chatId.value, cascadeChildren = cascadeChildren)
        }
    }

    suspend fun countSubChats(spaceId: SpaceId, chatId: ChatId): Int = withContext(io) {
        store.chats.descendantIds(spaceId.value, chatId.value, includeArchived = true).size
    }

    suspend fun restore(spaceId: SpaceId, chatId: ChatId): Outcome<Unit> = withContext(io) {
        runCatchingOutcome {
            requireChatInSpace(spaceId, chatId)
            store.chats.restore(chatId.value)
        }
    }

    /** Permanently deletes one trashed chat after the user confirmed it (C-04). Active or archived chats are refused. */
    suspend fun deleteTrashedNow(spaceId: SpaceId, chatId: ChatId): Outcome<Boolean> = withContext(io) {
        runCatchingOutcome {
            requireChatInSpace(spaceId, chatId)
            store.chats.deleteTrashedNow(chatId.value)
        }
    }

    /** Purges trashed chats older than [retentionMillis] (default 30 days) including messages, runs and FTS rows. */
    suspend fun purgeExpiredTrash(retentionMillis: Long = TRASH_RETENTION_MILLIS): Outcome<Int> = withContext(io) {
        runCatchingOutcome { store.chats.purgeTrashed(clock.nowMillis() - retentionMillis) }
    }

    /** Queues an idempotent outbox job `chat.purge_trash` (architecture §4). */
    fun scheduleTrashPurge(): Boolean = store.write {
        val dayBucket = clock.nowMillis() / 86_400_000L
        enqueue(PURGE_OUTBOX_KIND, "$PURGE_OUTBOX_KIND:$dayBucket", "{}")
    }

    fun purgeOutboxHandler(): Pair<String, OutboxHandler> = PURGE_OUTBOX_KIND to outboxHandler {
        store.chats.purgeTrashed(clock.nowMillis() - TRASH_RETENTION_MILLIS)
    }

    /** Exports a chat as `kira-chat-export-v1` JSON (plaintext by user choice). */
    suspend fun exportJson(spaceId: SpaceId, chatId: ChatId): Outcome<String> = withContext(io) {
        runCatchingOutcome {
            store.read {
                val (chat, messages) = loadChatWithMessages(spaceId, chatId)
                json.encodeToString(exportChat(chat, messages))
            }
        }
    }

    /** Exports a chat as human-readable Markdown (plaintext by user choice). */
    suspend fun exportMarkdown(spaceId: SpaceId, chatId: ChatId): Outcome<String> = withContext(io) {
        runCatchingOutcome {
            val (chat, messages) = loadChatWithMessages(spaceId, chatId)
            buildString { appendChatMarkdown(chat, messages, "#") }
        }
    }

    suspend fun exportSpace(spaceId: SpaceId, markdown: Boolean): Outcome<String> = withContext(io) {
        runCatchingOutcome {
            store.read {
                val space = requireNotNull(store.spaces.get(spaceId.value)) { "space not found" }
                val chats = store.chats.listForExport(space.id)
                if (markdown) {
                    buildString {
                        appendLine("# ${space.name}")
                        appendLine()
                        for (row in chats) {
                            val (chat, messages) = loadChatWithMessages(spaceId, ChatId(row.id))
                            appendChatMarkdown(chat, messages, "##")
                        }
                    }
                } else {
                    json.encodeToString(SpaceExportV1(spaceId = space.id, name = space.name, chats = chats.map { row ->
                        val (chat, messages) = loadChatWithMessages(spaceId, ChatId(row.id))
                        exportChat(chat, messages)
                    }))
                }
            }
        }
    }

    private fun exportChat(chat: Chat, messages: List<Message>): ChatExportV1 {
        val attachments = store.messages.attachmentsForChat(chat.spaceId.value, chat.id.value).map {
            ExportedAttachment(it.sha256, it.mime, it.bytes)
        }
        return ChatExportV1(
            exportedAtEpochMillis = clock.nowMillis(),
            spaceId = chat.spaceId.value,
            chatId = chat.id.value,
            title = chat.title,
            createdAt = chat.createdAt,
            updatedAt = chat.updatedAt,
            messages = messages.map { m ->
                ExportedMessage(
                    id = m.id.value,
                    role = m.role.wire,
                    state = m.state.wire,
                    routeId = m.routeId,
                    createdAt = m.createdAt,
                    parts = m.parts.map { p -> ExportedPart(p.index, p.kind.wire, p.body, p.ref) },
                    parentId = m.parentId?.value,
                    versionOf = m.versionOf?.value,
                    branchRootId = m.branchRootId?.value,
                )
            },
            attachments = attachments,
        )
    }

    private fun StringBuilder.appendChatMarkdown(chat: Chat, messages: List<Message>, heading: String) {
        appendLine("$heading ${chat.title ?: "Untitled chat"}")
        appendLine()
        messages.forEach { msg ->
            val role = msg.role.wire.replaceFirstChar { it.uppercase() }
            appendLine("${heading}# $role")
            appendLine()
            if (msg.text.isNotEmpty()) {
                appendLine(msg.text)
                appendLine()
            }
            msg.parts.filter { it.kind.wire != "text" }.forEach { part ->
                appendLine("> [${part.kind.wire}] ${part.body.ifBlank { part.ref.orEmpty() }}")
                appendLine()
            }
        }
    }

    private fun loadChatWithMessages(spaceId: SpaceId, chatId: ChatId): Pair<Chat, List<Message>> = store.read {
        val chat = requireChatInSpace(spaceId, chatId)
        val partsByMsg = store.messages.partsForChat(chatId.value).groupBy { it.message_id }
        val messages = store.messages.list(chatId.value).map { it.toModel(partsByMsg[it.id].orEmpty()) }
        chat to messages
    }

    private fun requireChatInSpace(spaceId: SpaceId, chatId: ChatId): Chat {
        val row = store.chats.get(chatId.value)?.takeIf { it.space_id == spaceId.value }
            ?: throw IllegalArgumentException("chat not found in space")
        return row.toModel()
    }

    private inline fun <T> runCatchingOutcome(block: () -> T): Outcome<T> = try {
        Outcome.Success(block())
    } catch (e: IllegalArgumentException) {
        Outcome.Failure(KiraError.InvalidRequest(e.message))
    } catch (e: Exception) {
        Outcome.Failure(KiraError.Storage(e::class.simpleName))
    }

    companion object {
        const val PURGE_OUTBOX_KIND: String = "chat.purge_trash"
        const val TRASH_RETENTION_MILLIS: Long = 30L * 24 * 60 * 60 * 1000
    }
}
