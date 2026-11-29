package dev.kira.ui.designsystem.components

import kotlin.test.Test
import kotlin.test.assertEquals

/** Fast typing into a field whose value is published late (iOS picker search lost "kira-fixture" down to "te"). */
class TextFieldSyncTest {
    @Test fun lateEchoesOfEarlierKeystrokesNeverOverwriteNewerTyping() {
        val sync = TextFieldSync("")
        for (prefix in listOf("k", "ki", "kir", "kira")) sync.edit(prefix)
        // The owner's state catches up one value at a time, behind the typing.
        assertEquals("kira", sync.shown("k"))
        assertEquals("kira", sync.shown("ki"))
        assertEquals("kira", sync.shown("kira"))
        sync.edit("kira-")
        assertEquals("kira-", sync.shown("kira"))
        assertEquals("kira-", sync.shown("kira-"))
    }

    @Test fun aRealExternalChangeReplacesTheText() {
        val sync = TextFieldSync("draft")
        sync.edit("drafts")
        assertEquals("drafts", sync.shown("drafts"))
        // Clear, or a reset when a sheet reopens, comes from the owner and is shown.
        assertEquals("", sync.shown(""))
        sync.edit("n")
        assertEquals("n", sync.shown(""))
        assertEquals("n", sync.shown("n"))
    }

    @Test fun deletingBackToEmptyIsAnEchoNotAReset() {
        val sync = TextFieldSync("")
        sync.edit("a")
        sync.edit("")
        sync.edit("b")
        assertEquals("b", sync.shown("a"))
        assertEquals("b", sync.shown(""))
        assertEquals("b", sync.shown("b"))
    }
}
