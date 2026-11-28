package dev.kira.ui.inbox

import kotlin.test.Test
import kotlin.test.assertEquals

class InboxScreenStateTest {
    @Test fun inboxStateCombinesTodayCalendarRemindersAndInboxItems() {
        val state = InboxScreenState(
            todayCalendarSummary = listOf("Standup (Work)"),
            reminders = listOf(ReminderUi("r1", "Renew passport", "2026-12-01T09:00:00", "scheduled")),
            inboxItems = listOf(InboxItemUi("i1", "nudge", "Commitment nudge", "Send report", "low")),
        )
        assertEquals(1, state.todayCalendarSummary.size)
        assertEquals("scheduled", state.reminders.single().state)
        assertEquals("nudge", state.inboxItems.single().kind)
    }
}
