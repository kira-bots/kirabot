package dev.kira.ui.memory

import androidx.compose.runtime.Immutable

/** Where a memory came from: the user's words it was taken from, and the chat message that holds them (M-07, #151). */
@Immutable
data class MemorySourceUi(val quote: String, val chatId: String?, val messageId: String?, val at: Long)

/** One change in a memory's life: created, updated, superseded, confirmed, retracted or edited. */
@Immutable
data class MemoryHistoryUi(val change: String, val reason: String?, val at: Long, val byUser: Boolean)

/** Everything the memory detail screen shows for one memory of the active Space (M-07, #151). */
@Immutable
data class MemoryDetailUi(
    val id: String,
    val type: String,
    val displayText: String,
    val value: String,
    val status: String,
    val sensitive: Boolean,
    val pinned: Boolean,
    val spaceName: String,
    val recordedAt: Long,
    val updatedAt: Long,
    val sources: List<MemorySourceUi>,
    val history: List<MemoryHistoryUi>,
    val confidence: Double? = null,
)

/** The outcome of a user's edit of a memory's value. */
enum class MemoryEditResult { SAVED, BLANK, UNCHANGED, NOT_FOUND, OUTSIDE_SPACE, FAILED }
