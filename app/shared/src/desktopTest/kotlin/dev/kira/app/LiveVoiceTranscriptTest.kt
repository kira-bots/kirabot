package dev.kira.app

import dev.kira.app.di.isolatedKira
import dev.kira.core.model.ChatId
import dev.kira.core.testing.InMemorySecretStore
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Spoken turns of a live voice session become messages in the chat it started from (L-01, #105): in order, with the
 * right speaker, once each, finished (never left waiting to be sent), and still there after the app restarts.
 */
class LiveVoiceTranscriptTest {
    private val directory = Files.createTempDirectory("kira-live-transcript").toFile().apply { deleteOnExit() }

    @Test fun spokenTurnsAreSavedInOrderOnceAndSurviveARestart() = runTest {
        val secrets = InMemorySecretStore()
        val first = KiraAppController(isolatedKira(testPlatform(directory, secrets)).koin, backgroundScope)
        val rt = assertNotNull(first.start())
        val space = rt.store.spaces.list().first().id
        val chat = rt.store.chats.create(space, "Voice")
        val typed = rt.store.messages.insertUserMessage(chat.id, "typed-1", "A typed message first.")
        rt.store.messages.transition((typed as dev.kira.core.database.UserMessageInsert.Inserted).message.id, "sending", "complete")

        val transcript = LiveVoiceTranscript(rt.store, ChatId(chat.id), sessionId = "s1", routeId = "route-live")
        // Turn 1: the user speaks, the reply finishes.
        transcript.onUserFinal("What's the weather like?")
        transcript.onAssistantText("It is sunny ")
        transcript.onAssistantText("and warm.")
        transcript.onTurnComplete()
        // Turn 2 (OpenAI order): the reply starts before the user's transcript arrives; the user's words still come first.
        transcript.onAssistantText("Your meeting is at ten.")
        transcript.onUserFinal("When is my meeting?")
        transcript.onTurnComplete()
        // Turn 3: the user talks over the reply, which is kept as interrupted.
        transcript.onUserFinal("Tell me a long story.")
        transcript.onAssistantText("Once upon a time")
        transcript.onBargeIn()
        transcript.onUserFinal("Stop, thanks.")
        // A partial reply when the session ends is saved as interrupted; ending twice writes nothing more.
        transcript.onAssistantText("You're welcome")
        transcript.finish()
        transcript.finish()
        assertEquals(8, transcript.saved)

        // A reconnect that replays the same session's turn ids writes nothing new.
        val replay = LiveVoiceTranscript(rt.store, ChatId(chat.id), sessionId = "s1", routeId = "route-live")
        replay.onUserFinal("What's the weather like?")
        first.shutdown()

        val again = KiraAppController(isolatedKira(testPlatform(directory, secrets)).koin, backgroundScope)
        val rt2 = assertNotNull(again.start())
        val messages = rt2.store.messages.list(chat.id)
        val rows = messages.map { m -> Triple(m.role, rt2.store.messages.parts(m.id).single().body, m.state) }
        assertEquals(
            listOf(
                Triple("user", "A typed message first.", "complete"),
                Triple("user", "What's the weather like?", "complete"),
                Triple("assistant", "It is sunny and warm.", "complete"),
                Triple("user", "When is my meeting?", "complete"),
                Triple("assistant", "Your meeting is at ten.", "complete"),
                Triple("user", "Tell me a long story.", "complete"),
                Triple("assistant", "Once upon a time", "interrupted"),
                Triple("user", "Stop, thanks.", "complete"),
                Triple("assistant", "You're welcome", "interrupted"),
            ),
            rows,
        )
        // Each turn follows the one before it, so the chat shows them as one conversation.
        messages.zipWithNext().forEach { (before, after) -> assertEquals(before.id, after.parent_id) }
        assertTrue(messages.drop(1).filter { it.role == "assistant" }.all { it.route_id == "route-live" })
        assertTrue(messages.none { it.state == "sending" }, "a spoken turn is never queued to be sent to a text model")
        again.shutdown()
    }
}
