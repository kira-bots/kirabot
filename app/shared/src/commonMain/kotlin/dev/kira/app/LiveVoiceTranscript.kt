package dev.kira.app

import dev.kira.core.database.KiraStore
import dev.kira.core.database.MessageRepository
import dev.kira.core.database.storeDispatcher
import dev.kira.core.model.ChatId
import kotlinx.coroutines.withContext

/**
 * Saves a live voice conversation into the chat it was started from (L-01, #105). Captions on the Voice screen are
 * transient; only finished text is written here:
 * - the user's words once the provider finalizes them;
 * - the assistant's reply when it finishes ([onTurnComplete]), when the user talks over it ([onBargeIn], saved as
 *   interrupted), and when the session ends ([finish], interrupted if it was still speaking).
 *
 * Each message's client id is `live:<session>:<n>:<role>`, so a reconnect or a repeated [finish] never writes a turn
 * twice. Words the user finalizes while a reply is still running belong to that turn and are written before it.
 */
internal class LiveVoiceTranscript(
    private val store: KiraStore,
    private val chatId: ChatId,
    private val sessionId: String,
    private val routeId: String?,
    private val onSaveFailed: (Throwable) -> Unit = {},
) {
    private val user = StringBuilder()
    private val assistant = StringBuilder()
    private var turn = 0
    private var parentId: String? = null
    private var parentRead = false

    /** Messages written so far. */
    var saved: Int = 0
        private set

    suspend fun onUserFinal(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        if (user.isNotEmpty()) user.append(' ')
        user.append(clean)
        // Nothing is being said back yet: the user's words are saved now, so they survive a crash.
        if (assistant.isEmpty()) commit(interrupted = false)
    }

    fun onAssistantText(text: String) {
        assistant.append(text)
    }

    suspend fun onTurnComplete() = commit(interrupted = false)

    /** The user spoke over the reply: whatever was said of it is saved as interrupted. */
    suspend fun onBargeIn() {
        if (assistant.isNotBlank()) commit(interrupted = true)
    }

    suspend fun finish() = commit(interrupted = assistant.isNotBlank())

    private suspend fun commit(interrupted: Boolean) {
        val userText = user.toString().trim()
        val assistantText = assistant.toString().trim()
        user.setLength(0)
        assistant.setLength(0)
        if (userText.isEmpty() && assistantText.isEmpty()) return
        val n = turn++
        try {
            withContext(storeDispatcher) {
                if (!parentRead) {
                    parentId = store.messages.list(chatId.value).lastOrNull { it.state in MessageRepository.TERMINAL }?.id
                    parentRead = true
                }
                if (userText.isNotEmpty()) {
                    parentId = store.messages.insertSpokenTurn(chatId.value, "live:$sessionId:$n:user", "user", userText, parentId).id
                    saved++
                }
                if (assistantText.isNotEmpty()) {
                    parentId = store.messages.insertSpokenTurn(
                        chatId.value,
                        "live:$sessionId:$n:assistant",
                        "assistant",
                        assistantText,
                        parentId,
                        routeId = routeId,
                        interrupted = interrupted,
                    ).id
                    saved++
                }
            }
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Exception) {
            // The chat was deleted mid-session, for example. The captions stay on screen; nothing else is written.
            onSaveFailed(e)
        }
    }
}
