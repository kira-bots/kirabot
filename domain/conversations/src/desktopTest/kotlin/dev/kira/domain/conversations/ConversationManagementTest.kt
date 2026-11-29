package dev.kira.domain.conversations

import dev.kira.core.common.KiraClock
import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.AttachmentStore
import dev.kira.core.database.InMemoryBlobStorage
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.SearchQuery
import dev.kira.core.database.StoreKey
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.model.ChatId
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.core.testing.InMemorySecretStore
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Lifecycle, auto-title protection, trash purge (derived FTS removal) and export v1 (T-R1-CORE-04, AT-CHAT-06/09). */
class ConversationManagementTest {
    @Test fun lifecycleAutoTitlePurgeAndExportsWork() = runTest {
        var now = 1_795_824_000_000L
        val dir = Files.createTempDirectory("kira-mgmt-test").toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test", clock = { now })
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val spaceId = SpaceId(store.spaces.list().first().id)
            val mgmt = ConversationManagementService(store, KiraClock { now })

            val chat = (mgmt.createChat(spaceId) as Outcome.Success).value
            assertTrue(TitleService.applyAutoTitle(store, chat.id, TitleService.heuristicTitle("Explain SQLite WAL mode\nwith details")))
            assertEquals("Explain SQLite WAL mode", store.chats.get(chat.id.value)!!.title)

            // User rename sticks; subsequent auto-title is ignored
            assertIs<Outcome.Success<Boolean>>(mgmt.renameChat(spaceId, chat.id, "SQLite notes"))
            assertFalse(TitleService.applyAutoTitle(store, chat.id, "Overwritten auto"))
            assertEquals("SQLite notes", store.chats.get(chat.id.value)!!.title)

            store.messages.insertUserMessage(chat.id.value, "c1", "SQLite WAL checkpoints are durable")
            assertEquals(1, store.search.search(SearchQuery(spaceId.value, "durable")).size)

            // Export JSON & Markdown
            val jsonExport = (mgmt.exportJson(spaceId, chat.id) as Outcome.Success).value
            val parsed = Json.decodeFromString<ChatExportV1>(jsonExport)
            assertEquals(ChatExportV1.SCHEMA_ID, parsed.schema)
            assertEquals("SQLite notes", parsed.title)
            assertEquals(1, parsed.messages.size)

            val mdExport = (mgmt.exportMarkdown(spaceId, chat.id) as Outcome.Success).value
            assertTrue("# SQLite notes" in mdExport)
            assertTrue("SQLite WAL checkpoints are durable" in mdExport)

            // Delete-permanently only works from the trash and removes just that chat (C-04).
            val other = (mgmt.createChat(spaceId, "Scratch") as Outcome.Success).value
            store.messages.insertUserMessage(other.id.value, "c2", "scratch note about durable caches")
            assertEquals(false, (mgmt.deleteTrashedNow(spaceId, other.id) as Outcome.Success).value, "an active chat is not deleted")
            assertIs<Outcome.Success<Unit>>(mgmt.trash(spaceId, other.id))
            assertEquals(true, (mgmt.deleteTrashedNow(spaceId, other.id) as Outcome.Success).value)
            assertEquals(null, store.chats.get(other.id.value))
            assertEquals(1, store.search.search(SearchQuery(spaceId.value, "durable")).size, "the other chat is untouched")

            // Trash -> advance 31 days -> purge removes chat, messages and FTS index rows
            assertIs<Outcome.Success<Unit>>(mgmt.trash(spaceId, chat.id))
            now += 31L * 86_400_000L
            val purged = (mgmt.purgeExpiredTrash() as Outcome.Success).value
            assertEquals(1, purged)
            assertEquals(0, store.search.search(SearchQuery(spaceId.value, "durable")).size)
            assertEquals(0L, store.search.indexedCount())
            assertTrue(TemplateService.defaults.isNotEmpty())
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun movingAChatRetainsHistoryAndAttachmentsAndMovesSearchVisibility() = runTest {
        val dir = Files.createTempDirectory("kira-move-chat").toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val opened = assertIs<StoreOpenResult.Opened>(opener.open())
        val store = opened.store
        try {
            val source = SpaceId(store.spaces.list().first().id)
            val target = SpaceId(store.spaces.create("Work", memoryScope = "isolated").id)
            val service = ConversationManagementService(store)
            val chat = assertIs<Outcome.Success<dev.kira.core.model.Chat>>(service.createChat(source, "Project chat")).value
            val message = store.messages.insertUserMessage(chat.id.value, "first", "An indexed conversation").message
            assertFalse(assertIs<Outcome.Success<Boolean>>(service.move(source, chat.id, target)).value)
            store.messages.transition(message.id, "sending", "complete")

            val attachments = AttachmentStore(store, StoreKey(ByteArray(32) { it.toByte() }), InMemoryBlobStorage())
            val attachment = assertIs<Outcome.Success<dev.kira.core.database.db.Attachment>>(
                attachments.put(source.value, "text/plain", "example".encodeToByteArray()),
            ).value
            store.messages.attachPart(message.id, "attachment", "example.txt", attachment.sha256)
            assertTrue(assertIs<Outcome.Success<Boolean>>(service.move(source, chat.id, target)).value)
            assertEquals(target.value, store.messages.get(message.id)?.space_id)
            assertTrue(store.search.search(SearchQuery(source.value, "indexed")).isEmpty())
            assertEquals(message.id, store.search.search(SearchQuery(target.value, "indexed")).single().messageId)
            assertEquals(
                "example",
                assertIs<Outcome.Success<ByteArray>>(attachments.getBytes(attachment.sha256, target.value)).value.decodeToString(),
            )

            val exported = assertIs<Outcome.Success<String>>(service.exportSpace(target, markdown = false)).value
            val parsed = Json.decodeFromString<SpaceExportV1>(exported)
            assertEquals(chat.id.value, parsed.chats.single().chatId)
            assertEquals(attachment.sha256, parsed.chats.single().attachments.single().sha256)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }
}
