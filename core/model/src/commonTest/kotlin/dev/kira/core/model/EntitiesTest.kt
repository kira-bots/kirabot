package dev.kira.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class EntitiesTest {
    private inline fun <reified E> roundTrips() where E : Enum<E>, E : WireValue {
        val values = enumValues<E>()
        assertEquals(values.size, values.map { it.wire }.toSet().size, "wire values are unique")
        values.forEach { assertEquals(it, wireValueOf<E>(it.wire)) }
        assertFailsWith<IllegalStateException> { wireValueOf<E>("not-a-value") }
    }

    @Test fun everyWireEnumRoundTrips() {
        roundTrips<MemoryScope>()
        roundTrips<ChatState>()
        roundTrips<TitleSource>()
        roundTrips<MessageRole>()
        roundTrips<MessageState>()
        roundTrips<PartKind>()
        roundTrips<RunState>()
        roundTrips<ToolCallStatus>()
        roundTrips<EffectState>()
    }

    /** The store's CHECK constraints list exactly these values (docs/dev/schema-v1.md). */
    @Test fun wireValuesMatchSchemaV1() {
        assertEquals(
            listOf("queued", "sending", "streaming", "complete", "stopped", "interrupted", "failed"),
            MessageState.entries.map { it.wire },
        )
        assertEquals(
            listOf(
                "proposed", "awaiting_approval", "approved", "denied", "expired", "blocked", "dispatching",
                "succeeded", "failed", "outcome_unknown", "reconciling", "reconciled_succeeded",
                "reconciled_failed", "user_resolved",
            ),
            EffectState.entries.map { it.wire },
        )
        assertEquals(
            listOf("text", "reasoning_summary", "tool_call", "tool_result", "attachment", "audio", "citation"),
            PartKind.entries.map { it.wire },
        )
    }

    @Test fun messageTextJoinsTextPartsOnly() {
        val message = Message(
            id = MessageId("m"), spaceId = SpaceId("s"), chatId = ChatId("c"), parentId = null, branchRootId = null,
            versionOf = null, role = MessageRole.ASSISTANT, state = MessageState.COMPLETE, routeId = null,
            clientMessageId = ClientMessageId("k"), errorCode = null, createdAt = 0, updatedAt = 0,
            parts = listOf(
                MessagePart(0, PartKind.TEXT, "Hello, ", null),
                MessagePart(1, PartKind.CITATION, "source", "ref"),
                MessagePart(2, PartKind.TEXT, "world", null),
            ),
        )
        assertEquals("Hello, world", message.text)
    }

    @Test fun terminalStatesAreTheEndStates() {
        assertEquals(
            setOf(MessageState.COMPLETE, MessageState.STOPPED, MessageState.INTERRUPTED, MessageState.FAILED),
            MessageState.entries.filter { it.terminal }.toSet(),
        )
        assertEquals(false, EffectState.OUTCOME_UNKNOWN.terminal)
    }
}
