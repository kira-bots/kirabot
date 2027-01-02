package dev.kira.core.database

import dev.kira.core.model.Chat
import dev.kira.core.model.ChatId
import dev.kira.core.model.ChatState
import dev.kira.core.model.KiraError
import dev.kira.core.model.MemoryScope
import dev.kira.core.model.Message
import dev.kira.core.model.MessageId
import dev.kira.core.model.Outcome
import dev.kira.core.model.Run
import dev.kira.core.model.RunId
import dev.kira.core.model.Space
import dev.kira.core.model.SpaceId
import dev.kira.core.model.TitleSource
import dev.kira.core.model.ToolCall
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/** The dispatcher for blocking store work: `Dispatchers.IO` on every platform. */
expect val storeDispatcher: CoroutineDispatcher

/** Thrown inside the data layer when an id names a row in another space (or none). Mapped to [KiraError]. */
internal class NotInSpaceException(entity: String) : Exception("$entity not found in this space")

/**
 * The domain-facing view of the store (T-R1-CORE-01, architecture §3): entities from `core/model`, reads as
 * `Flow`s that re-emit after every commit, and writes that return [Outcome]. Store work runs on [dispatcher].
 *
 * Everything below the space list goes through [inSpace], so a caller holding one space's scope cannot read
 * or change another space's rows (ADR-014 space scoping).
 */
class KiraData(
    val store: KiraStore,
    internal val dispatcher: CoroutineDispatcher = storeDispatcher,
) {
    /** Spaces that are not archived, oldest first. */
    fun spaces(): Flow<List<Space>> = observe { store.spaces.list().map { it.toModel() } }

    suspend fun space(id: SpaceId): Outcome<Space> = call {
        store.spaces.get(id.value)?.toModel() ?: throw NotInSpaceException("space")
    }

    suspend fun createSpace(name: String, memoryScope: MemoryScope = MemoryScope.SHARED): Outcome<Space> = call {
        require(name.isNotBlank()) { "space name is blank" }
        store.spaces.create(name.trim(), memoryScope.wire).toModel()
    }

    suspend fun renameSpace(id: SpaceId, name: String): Outcome<Unit> = call {
        require(name.isNotBlank()) { "space name is blank" }
        store.write {
            store.spaces.get(id.value) ?: throw NotInSpaceException("space")
            store.spaces.rename(id.value, name.trim())
        }
    }

    /** Appends one metadata-only egress audit entry to persistent `egress_log` (T-R1-SEC-03). */
    fun recordEgress(
        at: Long,
        purpose: String,
        origin: String,
        method: String,
        result: String,
        status: Int? = null,
        requestBytes: Long? = null,
        responseBytes: Long? = null,
        denialReason: String? = null,
    ) {
        store.egressLog.append(at, purpose, origin, method, result, status, requestBytes, responseBytes, denialReason)
    }

    suspend fun setSpaceInstructions(id: SpaceId, instructions: String?): Outcome<Unit> = call {
        store.write {
            store.spaces.get(id.value) ?: throw NotInSpaceException("space")
            store.spaces.setInstructions(id.value, instructions?.takeIf { it.isNotBlank() })
        }
    }

    /** The scope for one space. Its methods fail with [KiraError.InvalidRequest] for ids of other spaces. */
    fun inSpace(spaceId: SpaceId): SpaceData = SpaceData(this, spaceId)

    /** A `Flow` of [read], re-run after each commit and only emitted when the result changes. */
    internal fun <T> observe(read: () -> T): Flow<T> =
        store.changes.map { store.read(read) }.distinctUntilChanged().flowOn(dispatcher)

    /** Runs [block] on [dispatcher] and maps expected failures to [KiraError] (architecture §3). */
    internal suspend fun <T> call(block: () -> T): Outcome<T> = withContext(dispatcher) { storeOutcome(block) }
}

/** One space's chats, messages and runs. Created by [KiraData.inSpace]. */
class SpaceData internal constructor(private val data: KiraData, val spaceId: SpaceId) {
    private val store get() = data.store

    /** Chats in [state]: pinned first, then most recently updated. */
    fun chats(state: ChatState = ChatState.ACTIVE, limit: Int = DEFAULT_CHAT_LIMIT): Flow<List<Chat>> = data.observe {
        store.chats.list(spaceId.value, state.wire, limit.toLong()).map { it.toModel() }
    }

    /** The chat, or null when it does not exist or belongs to another space. */
    fun chat(id: ChatId): Flow<Chat?> = data.observe { chatRow(id)?.toModel() }

    /** The chat's messages with their parts, oldest first. Empty when the chat is not in this space. */
    fun messages(chatId: ChatId): Flow<List<Message>> = data.observe { readMessages(chatId) }

    suspend fun message(id: MessageId): Outcome<Message> = data.call {
        store.read {
            val row = store.messages.get(id.value)?.takeIf { it.space_id == spaceId.value }
                ?: throw NotInSpaceException("message")
            row.toModel(store.messages.parts(row.id))
        }
    }

    suspend fun createChat(title: String? = null, incognito: Boolean = false): Outcome<Chat> = data.call {
        store.write {
            store.spaces.get(spaceId.value) ?: throw NotInSpaceException("space")
            store.chats.create(spaceId.value, title?.trim()?.takeIf { it.isNotEmpty() }, incognito).toModel()
        }
    }

    /**
     * Renames the chat. An [TitleSource.AUTO] title never replaces a [TitleSource.USER] title; the result is
     * false when the rename was skipped for that reason.
     */
    suspend fun renameChat(id: ChatId, title: String, source: TitleSource = TitleSource.USER): Outcome<Boolean> =
        data.call {
            require(source != TitleSource.NONE) { "title source is auto or user" }
            require(title.isNotBlank()) { "title is blank" }
            store.write {
                requireChat(id)
                store.chats.rename(id.value, title.trim(), source.wire)
            }
        }

    suspend fun setPinned(id: ChatId, pinned: Boolean): Outcome<Unit> = data.call {
        store.write {
            requireChat(id)
            store.chats.setPinned(id.value, pinned)
        }
    }

    suspend fun setChatState(id: ChatId, state: ChatState): Outcome<Unit> = data.call {
        store.write {
            requireChat(id)
            when (state) {
                ChatState.ACTIVE -> store.chats.restore(id.value)
                ChatState.ARCHIVED -> store.chats.archive(id.value)
                ChatState.TRASHED -> store.chats.trash(id.value)
            }
        }
    }

    /** The chat's runs, oldest first, with their tool calls. */
    fun runs(chatId: ChatId): Flow<List<Pair<Run, List<ToolCall>>>> = data.observe {
        if (chatRow(chatId) == null) return@observe emptyList()
        val callsByRun = store.runs.toolCallsForChat(chatId.value).groupBy { it.run_id }
        store.runs.forChat(chatId.value).map { run ->
            run.toModel() to callsByRun[run.id].orEmpty().map { it.toModel() }
        }
    }

    suspend fun run(id: RunId): Outcome<Run> = data.call {
        store.runs.get(id.value)?.takeIf { it.space_id == spaceId.value }?.toModel() ?: throw NotInSpaceException("run")
    }

    private fun chatRow(id: ChatId) = store.chats.get(id.value)?.takeIf { it.space_id == spaceId.value }

    private fun requireChat(id: ChatId) = chatRow(id) ?: throw NotInSpaceException("chat")

    private fun readMessages(chatId: ChatId): List<Message> {
        if (chatRow(chatId) == null) return emptyList()
        val parts = store.messages.partsForChat(chatId.value).groupBy { it.message_id }
        return store.messages.list(chatId.value).map { it.toModel(parts[it.id].orEmpty()) }
    }

    companion object {
        const val DEFAULT_CHAT_LIMIT = 200
    }
}

/**
 * Maps the store's expected failures to [KiraError]. Cancellation is rethrown. Details carry the failure class
 * and ids only, never row contents.
 */
internal inline fun <T> storeOutcome(block: () -> T): Outcome<T> = try {
    Outcome.Success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: NotInSpaceException) {
    Outcome.Failure(KiraError.InvalidRequest(e.message))
} catch (e: StoreConflictException) {
    Outcome.Failure(KiraError.InvalidRequest("conflict: ${e.message}"))
} catch (e: IllegalArgumentException) {
    Outcome.Failure(KiraError.InvalidRequest(e.message))
} catch (e: IllegalStateException) {
    Outcome.Failure(KiraError.InvalidRequest(e.message))
} catch (e: Exception) {
    Outcome.Failure(KiraError.Storage(e::class.simpleName ?: "storage failure"))
}
