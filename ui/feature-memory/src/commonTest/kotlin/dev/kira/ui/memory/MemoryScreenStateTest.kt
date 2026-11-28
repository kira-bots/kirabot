package dev.kira.ui.memory

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MemoryScreenStateTest {
    @Test fun memoryStateSeparatesActivePendingAndTaintedApprovals() {
        val state = MemoryScreenState(
            activeMemories = listOf(MemoryItemUi("m1", "preference", "personal", "Prefers dark mode", "active", sensitive = false)),
            pendingConfirmations = listOf(MemoryItemUi("m2", "fact", "personal", "Mild asthma", "pending_confirmation", sensitive = true)),
            pendingApprovals = listOf(PendingApprovalUi("e1", "t3.send", "mac/t1", "{}", tainted = true)),
        )
        assertEquals(1, state.activeMemories.size)
        assertTrue(state.pendingConfirmations.single().sensitive)
        assertTrue(state.pendingApprovals.single().tainted)
    }
}
