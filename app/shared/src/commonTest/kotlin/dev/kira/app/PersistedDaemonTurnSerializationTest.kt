package dev.kira.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Regression test for the iOS SIGABRT crash on sending any daemon-offloaded message:
 * `:app:shared` previously lacked `kotlin.serialization`, causing `PersistedDaemonTurnEntry`
 * serialization to fail with `platformSpecificSerializerNotRegistered` right after `turn.start`.
 */
class PersistedDaemonTurnSerializationTest {

    @Test
    fun persistedDaemonTurnMapRoundTripsWithExplicitSerializer() {
        val entry = KiraAppController.PersistedDaemonTurnEntry(
            assistantMsgId = "msg_asst_1",
            daemonId = "daemon_oblien",
            daemonLabel = "oblien",
            turnId = "turn_1798304912451_2",
            chatId = "chat_1",
            spaceId = "space_1",
            triggerMsgId = "msg_user_1",
            modelId = "gemini-4-helium",
            routeId = "route_main",
            accountId = "acct_gemini",
            ephemeral = false,
            startedAt = 1_798_304_912_451L,
        )
        val encoded = encodePersistedDaemonTurns(mapOf(entry.assistantMsgId to entry))
        assertTrue(encoded.contains("\"turnId\":\"turn_1798304912451_2\""), encoded)
        assertTrue(encoded.contains("\"daemonLabel\":\"oblien\""), encoded)

        val decoded = decodePersistedDaemonTurns(encoded)
        assertEquals(mapOf(entry.assistantMsgId to entry), decoded)
    }

    @Test
    fun decodeHandlesEmptyAndCorruptPayloadsSafely() {
        assertTrue(decodePersistedDaemonTurns("").isEmpty())
        assertTrue(decodePersistedDaemonTurns("not-json").isEmpty())
        assertTrue(decodePersistedDaemonTurns("{invalid").isEmpty())
    }
}
