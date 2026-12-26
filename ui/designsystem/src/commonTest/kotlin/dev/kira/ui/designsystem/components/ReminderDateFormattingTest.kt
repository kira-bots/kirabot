package dev.kira.ui.designsystem.components

import kotlin.test.Test
import kotlin.test.assertEquals

class ReminderDateFormattingTest {
    @Test fun formatReminderDueLabelUsesMiddotSeparator() {
        assertEquals("Apr 20, 2026 · 09:00", formatReminderDueLabel("Apr 20, 2026", "09:00"))
        assertEquals("2026-04-20 · 09:00", formatReminderDueLabel("2026-04-20", "09:00"))
    }

    @Test fun normalizeReminderDueStringHandlesIsoSpaceAndMiddotFormats() {
        assertEquals("2026-04-20 · 09:00", normalizeReminderDueString("2026-04-20 09:00"))
        assertEquals("2026-04-20 · 09:00", normalizeReminderDueString("2026-04-20T09:00"))
        assertEquals("2026-04-20 · 09:00", normalizeReminderDueString("2026-04-20T09:00:00Z"))
        assertEquals("2026-04-20 · 09:00", normalizeReminderDueString("2026-04-20 · 09:00"))
        assertEquals("Tomorrow 09:00", normalizeReminderDueString("Tomorrow 09:00"))
    }
}
