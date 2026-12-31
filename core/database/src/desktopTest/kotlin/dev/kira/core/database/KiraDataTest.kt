package dev.kira.core.database

import dev.kira.core.model.ChatState
import dev.kira.core.model.KiraError
import dev.kira.core.model.MessageId
import dev.kira.core.model.MessageRole
import dev.kira.core.model.MessageState
import dev.kira.core.model.Outcome
import dev.kira.core.model.PartKind
import dev.kira.core.model.RunState
import dev.kira.core.model.SpaceId
import dev.kira.core.model.TitleSource
import dev.kira.core.model.ToolCallStatus
import dev.kira.core.model.errorOrNull
import dev.kira.core.model.getOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The domain-facing data layer on the JVM encrypted driver (T-R1-CORE-01). */
class KiraDataTest {
    private val factory = JvmEncryptedDriverFactory(Files.createTempDirectory("kira-data").toFile().apply { deleteOnExit() })
    private val keyBytes = Random.nextBytes(StoreKey.SIZE)
    private var nowMillis = 1_800_000_000_000L
    private lateinit var store: KiraStore
    private lateinit var data: KiraData
    private var personal = SpaceId("")

    @BeforeTest fun open() = runTest {
        val opener = KiraStoreOpener(
            factory,
            storeKeySource { StoreKeyResult.Ready(StoreKey(keyBytes), created = false) },
            appVersion = "test",
            name = "data.db",
            clock = { nowMillis++ },
        )
        store = assertIs<StoreOpenResult.Opened>(opener.open()).store
        data = KiraData(store, Dispatchers.Default)
        personal = data.spaces().first().single().id
    }

    @AfterTest fun close() {
        store.close()
        SnapshotManager(factory.path("data.db")).deleteAllExcept(keep = null)
        factory.delete("data.db")
    }

    @Test fun spacesFlowReEmitsAfterCommit() = runTest {
        assertEquals(listOf(SpaceRepository.PERSONAL_NAME), data.spaces().first().map { it.name })
        val work = assertIs<Outcome.Success<*>>(data.createSpace("  Work ")).value
        val names = data.spaces().first { it.size == 2 }.map { it.name }
        assertEquals(listOf(SpaceRepository.PERSONAL_NAME, "Work"), names)
        assertNotNull(work)
    }

    @Test fun blankNamesAreInvalidRequests() = runTest {
        assertIs<KiraError.InvalidRequest>(data.createSpace("   ").errorOrNull())
        val chat = data.inSpace(personal).createChat().getOrNull()!!
        assertIs<KiraError.InvalidRequest>(data.inSpace(personal).renameChat(chat.id, " ").errorOrNull())
    }

    @Test fun spaceScopeHidesAndRejectsOtherSpacesRows() = runTest {
        val other = data.createSpace("Other").getOrNull()!!.id
        val home = data.inSpace(personal)
        val away = data.inSpace(other)
        val chat = home.createChat(title = "Plans").getOrNull()!!
        val sent = store.messages.insertUserMessage(chat.id.value, "c-1", "hello")
        val run = store.runs.start(chat.id.value, sent.message.id)

        assertNull(away.chat(chat.id).first())
        assertEquals(emptyList(), away.messages(chat.id).first())
        assertEquals(emptyList(), away.runs(chat.id).first())
        assertTrue(away.chats().first().isEmpty())
        assertIs<KiraError.InvalidRequest>(away.renameChat(chat.id, "Stolen").errorOrNull())
        assertIs<KiraError.InvalidRequest>(away.setPinned(chat.id, true).errorOrNull())
        assertIs<KiraError.InvalidRequest>(away.setChatState(chat.id, ChatState.TRASHED).errorOrNull())
        assertIs<KiraError.InvalidRequest>(away.message(MessageId(sent.message.id)).errorOrNull())
        assertIs<KiraError.InvalidRequest>(away.run(dev.kira.core.model.RunId(run.id)).errorOrNull())

        // The owner still sees everything unchanged.
        val mine = home.chat(chat.id).first()
        assertEquals("Plans", mine?.title)
        assertEquals(false, mine?.pinned)
        assertEquals(ChatState.ACTIVE, mine?.state)
    }

    @Test fun messagesFlowCarriesPartsAndStates() = runTest {
        val scope = data.inSpace(personal)
        val chat = scope.createChat().getOrNull()!!
        val user = store.messages.insertUserMessage(chat.id.value, "c-2", "What is on today?").message
        val reply = store.messages.startAssistant(chat.id.value, user.id, routeId = "route-1", clientMsgId = "c-2:reply")
        store.messages.checkpoint(reply.id, 0, "text", "You have")

        val streaming = scope.messages(chat.id).first { list -> list.any { it.role == MessageRole.ASSISTANT } }
        assertEquals(listOf(MessageRole.USER, MessageRole.ASSISTANT), streaming.map { it.role })
        assertEquals(MessageState.SENDING, streaming[0].state)
        assertEquals("What is on today?", streaming[0].text)
        assertEquals(MessageState.STREAMING, streaming[1].state)
        assertEquals("You have", streaming[1].text)
        assertEquals(MessageId(user.id), streaming[1].parentId)

        store.messages.checkpoint(reply.id, 0, "text", "You have two meetings.")
        store.messages.checkpoint(reply.id, 1, "citation", "calendar", ref = "event-1")
        assertTrue(store.messages.transition(reply.id, "streaming", "complete"))
        val done = scope.messages(chat.id).first { list -> list.lastOrNull()?.state == MessageState.COMPLETE }.last()
        assertEquals("You have two meetings.", done.text)
        assertEquals(listOf(PartKind.TEXT, PartKind.CITATION), done.parts.map { it.kind })
        assertEquals("event-1", done.parts[1].ref)
        assertEquals("route-1", done.routeId)

        val single = scope.message(done.id).getOrNull()
        assertEquals(done, single)
    }

    @Test fun autoTitleNeverReplacesUserTitle() = runTest {
        val scope = data.inSpace(personal)
        val chat = scope.createChat().getOrNull()!!
        assertEquals(true, scope.renameChat(chat.id, "Generated", TitleSource.AUTO).getOrNull())
        assertEquals(true, scope.renameChat(chat.id, "Mine").getOrNull())
        assertEquals(false, scope.renameChat(chat.id, "Generated again", TitleSource.AUTO).getOrNull())
        val now = scope.chat(chat.id).first()
        assertEquals("Mine", now?.title)
        assertEquals(TitleSource.USER, now?.titleSource)
    }

    @Test fun chatListsFollowStateAndPinning() = runTest {
        val scope = data.inSpace(personal)
        val a = scope.createChat("A").getOrNull()!!
        val b = scope.createChat("B").getOrNull()!!
        scope.setPinned(a.id, true)
        assertEquals(listOf(a.id, b.id), scope.chats().first { it.size == 2 && it[0].pinned }.map { it.id })

        scope.setChatState(b.id, ChatState.TRASHED)
        assertEquals(listOf(a.id), scope.chats().first { it.size == 1 }.map { it.id })
        val trashed = scope.chats(ChatState.TRASHED).first().single()
        assertEquals(b.id, trashed.id)
        assertNotNull(trashed.trashedAt)

        scope.setChatState(b.id, ChatState.ACTIVE)
        assertEquals(2, scope.chats().first { it.size == 2 }.size)
    }

    @Test fun runsFlowIncludesToolCallsAndUsage() = runTest {
        val scope = data.inSpace(personal)
        val chat = scope.createChat().getOrNull()!!
        val user = store.messages.insertUserMessage(chat.id.value, "c-3", "search").message
        val run = store.runs.start(chat.id.value, user.id)
        val call = store.runs.startToolCall(run.id, "web_search", """{"q":"kira"}""", tainted = false)
        store.runs.finishToolCall(call.id, run.space_id, "succeeded", resultPartRef = null, durationMs = 42)
        store.runs.recordUsage(run.id, RunUsage(steps = 2, tokensIn = 100, tokensOut = 20, routeIds = listOf("r1", "r2")))
        assertTrue(store.runs.transition(run.id, "running", "completed"))

        val (model, calls) = scope.runs(chat.id).first { list -> list.singleOrNull()?.first?.state == RunState.COMPLETED }.single()
        assertEquals(2L, model.steps)
        assertEquals(100L, model.usage.tokensIn)
        assertEquals(listOf("r1", "r2"), model.routeIds)
        assertEquals(ToolCallStatus.SUCCEEDED, calls.single().status)
        assertEquals(42L, calls.single().durationMs)
        assertEquals(model, scope.run(model.id).getOrNull())
    }

    @Test fun finishToolCallNormalizesPartialFailureForSqliteCheckConstraint() = runTest {
        val scope = data.inSpace(personal)
        val chat = scope.createChat().getOrNull()!!
        val user = store.messages.insertUserMessage(chat.id.value, "c-partial", "batch").message
        val run = store.runs.start(chat.id.value, user.id)
        val call = store.runs.startToolCall(run.id, "tool_batch", """{"calls":[]}""", tainted = false)
        // Must not throw SQLite CHECK constraint failure on status="partial_failure"
        store.runs.finishToolCall(call.id, run.space_id, "partial_failure", resultPartRef = null, durationMs = 15)
        val stored = store.runs.toolCalls(run.id).single()
        assertEquals("failed", stored.status)
    }
}
