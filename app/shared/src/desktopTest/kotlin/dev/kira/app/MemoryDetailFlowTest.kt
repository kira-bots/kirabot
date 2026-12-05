package dev.kira.app

import dev.kira.app.di.isolatedKira
import dev.kira.core.database.StoreSession
import dev.kira.core.database.UserMessageInsert
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.memory.MemoryItem
import dev.kira.domain.memory.MemoryType
import dev.kira.ui.memory.MemoryEditResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The memory detail screen's data and the user's edit (M-07, #151): the detail shows the source quote with its chat,
 * and the history; an edit rewrites the value and the search index, records who changed it, keeps the source, never
 * confirms a waiting memory, and never reaches another Space's memory.
 */
class MemoryDetailFlowTest {
    @Test fun theDetailShowsWhereAMemoryCameFromAndAnEditIsRecordedAndSearchable() = runBlocking {
        val directory = Files.createTempDirectory("kira-memory-detail").toFile().apply { deleteOnExit() }
        val koin = isolatedKira(testPlatform(directory, InMemorySecretStore())).koin
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = KiraAppController(koin, scope)
        try {
            val rt = assertNotNull(withTimeout(20_000) { controller.start() }, "the store opens")
            controller.refreshAll()
            val home = rt.store.spaces.list().first()
            val chat = rt.store.chats.create(home.id, "Family")
            val said = "My sister Laila works as a pharmacist in Alexandria."
            val message = (rt.store.messages.insertUserMessage(chat.id, "c-1", said) as UserMessageInsert.Inserted).message
            val saved = assertIs<Outcome.Success<MemoryItem>>(
                rt.memoryService.saveExplicit(
                    SpaceId(home.id), MemoryType.PERSON, "Laila", "job", "pharmacist", "Sister Laila is a pharmacist in Alexandria",
                    sourceMessageId = message.id, quoteText = said,
                ),
            ).value
            controller.selectSpace(home.name)
            withTimeout(10_000) { controller.ui.first { ui -> ui.memory.activeMemories.any { it.id == saved.id } } }

            val detail = assertNotNull(controller.memoryDetail(saved.id))
            assertEquals("Sister Laila is a pharmacist in Alexandria", detail.displayText)
            assertEquals("active", detail.status)
            assertEquals(home.name, detail.spaceName)
            assertEquals(said, detail.sources.single().quote)
            assertEquals(chat.id, detail.sources.single().chatId, "the source links to its chat")
            assertEquals(message.id, detail.sources.single().messageId)
            assertEquals(listOf("created"), detail.history.map { it.change })

            assertEquals(MemoryEditResult.BLANK, controller.editMemory(saved.id, "   "))
            assertEquals(MemoryEditResult.NOT_FOUND, controller.editMemory("no-such-memory", "x"))
            assertEquals(MemoryEditResult.SAVED, controller.editMemory(saved.id, "Sister Laila is a pharmacist in Cairo now"))
            assertEquals(MemoryEditResult.UNCHANGED, controller.editMemory(saved.id, "Sister Laila is a pharmacist in Cairo now"))

            val edited = assertNotNull(controller.memoryDetail(saved.id))
            assertEquals("Sister Laila is a pharmacist in Cairo now", edited.displayText)
            assertEquals("active", edited.status)
            assertEquals(said, edited.sources.single().quote, "the edit keeps where the memory came from")
            val last = edited.history.last()
            assertEquals("edited", last.change)
            assertTrue(last.byUser, "the change is recorded as the user's")
            assertTrue(controller.ui.value.memory.activeMemories.any { it.id == saved.id && "Cairo" in it.displayText }, "the list shows the edit when the call returns")
            val isolated = rt.memoryService.isIsolated(SpaceId(home.id))
            assertTrue(rt.store.memories.searchFts(home.id, isolated, "Cairo").any { it.memoryId == saved.id }, "search finds the new words")
            assertTrue(rt.store.memories.searchFts(home.id, isolated, "Alexandria").none { it.memoryId == saved.id }, "and no longer the old ones")

            // A memory waiting for confirmation stays waiting after an edit: editing is not confirming.
            val waiting = assertIs<Outcome.Success<MemoryItem>>(
                rt.memoryService.saveFromTool(SpaceId(home.id), MemoryType.FACT, "user", "plan", "move to Dubai", "Might move to Dubai"),
            ).value
            assertEquals(MemoryEditResult.SAVED, controller.editMemory(waiting.id, "Might move to Dubai in 2028"))
            assertEquals("pending_confirmation", controller.memoryDetail(waiting.id)?.status)

            // An isolated Space can neither see nor edit the first Space's memory.
            controller.createSpace("Work", isolated = true).join()
            assertNull(controller.memoryDetail(saved.id), "another Space's memory is not shown")
            assertEquals(MemoryEditResult.OUTSIDE_SPACE, controller.editMemory(saved.id, "changed from elsewhere"))
            assertEquals("Sister Laila is a pharmacist in Cairo now", rt.store.memories.get(saved.id)?.display_text)

            // A forgotten memory has no detail and cannot be edited.
            controller.selectSpace(home.name)
            withTimeout(10_000) { controller.ui.first { ui -> ui.memory.activeMemories.any { it.id == saved.id } } }
            controller.forgetMemory(saved.id)
            withTimeout(10_000) { controller.ui.first { ui -> ui.memory.activeMemories.none { it.id == saved.id } } }
            assertNull(controller.memoryDetail(saved.id))
            assertEquals(MemoryEditResult.NOT_FOUND, controller.editMemory(saved.id, "anything"))
        } finally {
            scope.coroutineContext.job.cancelAndJoin()
            koin.get<StoreSession>().close()
        }
    }
}
