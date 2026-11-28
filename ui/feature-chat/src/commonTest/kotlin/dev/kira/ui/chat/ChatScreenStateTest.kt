package dev.kira.ui.chat

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ChatScreenStateTest {
    @Test fun defaultAndPopulatedChatStatePreserveInvariants() {
        val empty = ChatScreenState()
        assertEquals(listOf("Personal"), empty.spaceNames)
        assertFalse(empty.streaming)
        assertTrue(empty.messages.isEmpty())

        val populated = empty.copy(
            chats = listOf(ChatListItemUi("c1", "Cairo trip", "Personal", pinned = true)),
            activeChatId = "c1",
            messages = listOf(
                ChatMessageUi("m1", "You", isUser = true, text = "Hello"),
                ChatMessageUi("m2", "Kira", isUser = false, text = "Hi!", citations = listOf("[m:1]")),
            ),
            streaming = true,
        )
        assertEquals(2, populated.messages.size)
        assertTrue(populated.streaming)
        assertEquals(listOf("[m:1]"), populated.messages[1].citations)
    }
}
