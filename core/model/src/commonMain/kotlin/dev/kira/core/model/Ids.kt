package dev.kira.core.model

import kotlin.jvm.JvmInline

// Typed identifiers (T-R1-CORE-01). Every id is a ULID string from the store, except attachments, which are
// content-addressed by SHA-256. Wrapping them keeps a chat id from being passed where a space id belongs.

@JvmInline
value class SpaceId(val value: String) {
    override fun toString(): String = value
}

@JvmInline
value class ChatId(val value: String) {
    override fun toString(): String = value
}

@JvmInline
value class MessageId(val value: String) {
    override fun toString(): String = value
}

/** The client-generated idempotency key of a message: re-sending the same key never creates a duplicate. */
@JvmInline
value class ClientMessageId(val value: String) {
    override fun toString(): String = value
}

@JvmInline
value class RunId(val value: String) {
    override fun toString(): String = value
}

@JvmInline
value class ToolCallId(val value: String) {
    override fun toString(): String = value
}

@JvmInline
value class EffectId(val value: String) {
    override fun toString(): String = value
}

@JvmInline
value class ApprovalId(val value: String) {
    override fun toString(): String = value
}

/** Lowercase hex SHA-256 of the attachment's plaintext. */
@JvmInline
value class AttachmentId(val value: String) {
    override fun toString(): String = value
}

@JvmInline
value class ProviderAccountId(val value: String) {
    override fun toString(): String = value
}

@JvmInline
value class RouteId(val value: String) {
    override fun toString(): String = value
}
