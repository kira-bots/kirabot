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

    @Test fun bidiIsolationWrapsHandlesAndLatinTokensInsideArabicText() {
        val raw = "عبدالرحمن فهمي يقول إن حسابه الأساسي على تويتر هو @l1911l1."
        val isolated = isolateBidiInlineTokens(raw)
        assertTrue(isolated.contains("\u2066@l1911l1\u2069\u200F\u2009."), "Handle must be LTR-isolated with punctuation outside: $isolated")
        val codeRaw = "أوضح عبد الرحمن فهمي أنه أضاف MCP إلى t3code."
        val codeIsolated = isolateBidiInlineTokens(codeRaw)
        assertTrue(codeIsolated.contains("\u2066t3code\u2069\u200F."), "Trailing period must stay outside LTR isolate: $codeIsolated")
        val englishOnly = "Primary handle is @l1911l1."
        assertEquals(englishOnly, isolateBidiInlineTokens(englishOnly))
    }
}
