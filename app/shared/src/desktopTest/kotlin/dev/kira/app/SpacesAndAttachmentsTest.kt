package dev.kira.app

import dev.kira.app.di.isolatedKira
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.platform.sharein.ShareIntakeBridge
import dev.kira.platform.sharein.SharedPayload
import dev.kira.ui.chat.ChatIssue
import dev.kira.ui.voice.VoiceIssue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Space creation and the pending-file list through the controller, on the real encrypted JVM store (#58). */
class SpacesAndAttachmentsTest {
    private val directory = Files.createTempDirectory("kira-spaces").toFile().apply { deleteOnExit() }

    @Test fun aNewSeparateSpaceOpensAndNamesStayUnique() = runTest {
        val kira = isolatedKira(testPlatform(directory, InMemorySecretStore()))
        val controller = KiraAppController(kira.koin, backgroundScope)
        val rt = assertNotNull(controller.start())

        controller.createSpace("  Work  ", isolated = true).join()
        val work = rt.store.spaces.list().single { it.name == "Work" }
        assertEquals("isolated", work.memory_scope)
        assertEquals("Work", controller.ui.value.chat.activeSpace)
        assertTrue("Work" in controller.ui.value.chat.spaceNames)
        assertNotNull(controller.ui.value.chat.activeChatId)
        assertNull(controller.ui.value.chat.issue)

        controller.createSpace("Shared notes", isolated = false).join()
        assertEquals("shared", rt.store.spaces.list().single { it.name == "Shared notes" }.memory_scope)

        // Another space named "work" in any case would be indistinguishable in the switcher.
        val before = rt.store.spaces.list().size
        controller.createSpace("work", isolated = false).join()
        assertEquals(before, rt.store.spaces.list().size)
        assertEquals(ChatIssue.SPACE_CREATE_FAILED, controller.ui.value.chat.issue)
    }

    @Test fun pickedFilesAreCheckedStoredListedAndClearedOnSpaceChange() = runTest {
        val kira = isolatedKira(testPlatform(directory, InMemorySecretStore()))
        val controller = KiraAppController(kira.koin, backgroundScope)
        val rt = assertNotNull(controller.start())
        controller.refreshAll()

        controller.addAttachment(PickedFile("notes.md", "text/markdown", "# Plan".encodeToByteArray())).join()
        val pending = controller.ui.value.chat.pendingAttachments.single()
        assertEquals("notes.md", pending.name)
        val space = rt.store.spaces.list().first().id
        assertNotNull(rt.attachmentStore.getMetadata(pending.id, space), "the file is stored encrypted in the active space")

        controller.addAttachment(PickedFile("archive.zip", "application/zip", ByteArray(10))).join()
        assertEquals(ChatIssue.ATTACHMENT_TYPE, controller.ui.value.chat.issue)
        controller.addAttachment(PickedFile("huge.png", "image/png", ByteArray(MAX_IMAGE_BYTES + 1))).join()
        assertEquals(ChatIssue.ATTACHMENT_TOO_LARGE, controller.ui.value.chat.issue)
        assertEquals(1, controller.ui.value.chat.pendingAttachments.size, "refused files are never listed")

        controller.addAttachment(PickedFile("notes-again.md", "text/markdown", "# Plan".encodeToByteArray())).join()
        assertEquals(1, controller.ui.value.chat.pendingAttachments.size, "the same content is listed once")

        controller.removePendingAttachment(pending.id)
        assertTrue(controller.ui.value.chat.pendingAttachments.isEmpty())

        // Files belong to the space they were stored in, so switching spaces drops them from the composer.
        controller.addAttachment(PickedFile("a.txt", "text/plain", "a".encodeToByteArray())).join()
        controller.createSpace("Travel", isolated = false).join()
        assertTrue(controller.ui.value.chat.pendingAttachments.isEmpty())
    }
    /** #93: what another app shares reaches the open chat once: files as attachments, text in the composer. */
    @Test fun sharedFilesAndTextReachTheOpenChatOnce() = runTest {
        val kira = isolatedKira(testPlatform(directory, InMemorySecretStore()))
        val bridge = kira.koin.get<ShareIntakeBridge>()
        // Shared before the app finished starting, as a share sheet launch does.
        bridge.submitAll(
            listOf(
                SharedPayload.Text("Milk, eggs and bread", subject = "Groceries"),
                SharedPayload.Binary("text/plain", "list.txt", "milk\neggs".encodeToByteArray()),
            ),
        )
        val controller = KiraAppController(kira.koin, backgroundScope)
        assertNotNull(controller.start())

        val ui = controller.ui.first { it.chat.pendingAttachments.isNotEmpty() && it.chat.sharedText != null }
        assertEquals("list.txt", ui.chat.pendingAttachments.single().name)
        assertEquals("Groceries\nMilk, eggs and bread", ui.chat.sharedText)
        assertTrue(bridge.pending.value.isEmpty(), "the share is taken, not kept in memory")

        controller.consumeSharedText()
        assertNull(controller.ui.value.chat.sharedText, "the composer takes the text once")

        // Files that would exceed the queue's limit while nothing takes them are dropped, not kept.
        val dropped = ShareIntakeBridge().submitAll(
            List(2) { SharedPayload.Binary("application/pdf", "big$it.pdf", ByteArray((ShareIntakeBridge.MAX_PENDING_BYTES / 2 + 1).toInt())) },
        )
        assertEquals(1, dropped)
    }
    /** #127: after Voice asked for a live model, leaving Voice to set one up brings Start back. */
    @Test fun leavingVoiceClearsTheSetUpPrompt() = runTest {
        val kira = isolatedKira(testPlatform(directory, InMemorySecretStore()))
        val controller = KiraAppController(kira.koin, backgroundScope)
        assertNotNull(controller.start())

        controller.startVoiceSession()
        assertEquals(VoiceIssue.NEEDS_SETUP, controller.ui.value.voice.issue)
        controller.endVoiceSession() // the user follows the prompt to Settings
        assertNull(controller.ui.value.voice.issue, "back in Voice, Start is offered again")

        controller.startVoiceSession() // still no live model: the prompt comes back
        assertEquals(VoiceIssue.NEEDS_SETUP, controller.ui.value.voice.issue)
    }
}
