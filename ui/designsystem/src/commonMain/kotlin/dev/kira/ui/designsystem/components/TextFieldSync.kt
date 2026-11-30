package dev.kira.ui.designsystem.components

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/**
 * Keeps what the user typed when a text field's value comes back from app state late.
 *
 * Kira's fields show a value held by a controller, and some controllers publish it a frame or more later. Showing the
 * external value directly lets a late echo of an earlier keystroke overwrite newer ones: typing "kira" quickly could
 * leave "ki". This holds the typed text, treats an external value that matches one of its own pending edits as an
 * echo, and adopts any other external value (Clear, reset) as a real change.
 */
internal class TextFieldSync(initial: String) {
    private var text: String = initial
    private var lastExternal: String = initial
    private val pending = ArrayDeque<String>()

    /** Bumped on every edit, so a field reading it recomposes with the new text. */
    var edits: Int by mutableIntStateOf(0)
        private set

    /** The text to show for the current [external] value. Reading [edits] here subscribes the caller to edits. */
    fun shown(external: String): String {
        if (edits < 0) return text
        if (external != lastExternal) {
            lastExternal = external
            val echo = pending.indexOf(external)
            if (echo >= 0) {
                repeat(echo + 1) { pending.removeFirst() }
            } else {
                text = external
                pending.clear()
            }
        }
        return text
    }

    /** Records a user edit before it is passed to the owner. */
    fun edit(newText: String) {
        text = newText
        pending.addLast(newText)
        if (pending.size > MAX_PENDING) pending.removeFirst()
        edits++
    }

    private companion object {
        const val MAX_PENDING = 64
    }
}
