package dev.kira.core.model

// Domain entities (T-R1-CORE-01). They mirror store schema v1 (docs/dev/schema-v1.md) without the authority
// columns (`lineage_id`, `epoch`) and without storage details such as encrypted file paths. Timestamps are
// milliseconds since the Unix epoch.

/** An enum stored as a fixed string in the store. */
interface WireValue {
    val wire: String
}

/** The constant whose [WireValue.wire] is [wire]. An unknown value means the store and code disagree: a bug. */
inline fun <reified E> wireValueOf(wire: String): E where E : Enum<E>, E : WireValue =
    enumValues<E>().firstOrNull { it.wire == wire }
        ?: throw IllegalStateException("unknown ${E::class.simpleName} value '$wire'")

enum class MemoryScope(override val wire: String) : WireValue {
    /** The space reads and writes the shared memory. */
    SHARED("shared"),

    /** The space keeps its own memory and never sees the shared memory. */
    ISOLATED("isolated"),
}

data class Space(
    val id: SpaceId,
    val name: String,
    val color: String?,
    val instructions: String?,
    val defaultRouteId: String?,
    val memoryScope: MemoryScope,
    val archived: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
)

enum class ChatState(override val wire: String) : WireValue {
    ACTIVE("active"),
    ARCHIVED("archived"),
    TRASHED("trashed"),
}

/** Where a chat title came from. A generated title never replaces one the user typed. */
enum class TitleSource(override val wire: String) : WireValue {
    NONE("none"),
    AUTO("auto"),
    USER("user"),
}

enum class ThreadStatus(override val wire: String) : WireValue {
    IDLE("idle"),
    RUNNING("running"),
    WAITING_APPROVAL("waiting_approval"),
    COMPLETED("completed"),
    FAILED("failed"),
}

data class Chat(
    val id: ChatId,
    val spaceId: SpaceId,
    val title: String?,
    val titleSource: TitleSource,
    val pinned: Boolean,
    val state: ChatState,
    val trashedAt: Long?,
    val t3MachineId: String?,
    val t3ProjectId: String?,
    /** Incognito chats are excluded from memory extraction and search. */
    val incognito: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
    /** True for the permanent Main Kira home conversation of this Space. */
    val isHome: Boolean = false,
    /** Non-null when this focused thread was spawned from a parent chat (typically Main Kira). */
    val parentChatId: ChatId? = null,
    /** Triggering user message inside [parentChatId] where the inline Thread Card appears. */
    val spawnSourceMessageId: MessageId? = null,
    val threadStatus: ThreadStatus = ThreadStatus.IDLE,
    val summaryReceipt: String? = null,
)

enum class MessageRole(override val wire: String) : WireValue {
    USER("user"),
    ASSISTANT("assistant"),
    SYSTEM("system"),
    TOOL("tool"),
}

enum class MessageState(override val wire: String, val terminal: Boolean) : WireValue {
    QUEUED("queued", terminal = false),

    /** Committed locally; the request may or may not have reached the provider. */
    SENDING("sending", terminal = false),
    STREAMING("streaming", terminal = false),
    COMPLETE("complete", terminal = true),

    /** The user stopped the reply; the partial text is kept. */
    STOPPED("stopped", terminal = true),

    /** The app died while the message was in flight; startup recovery marks it. */
    INTERRUPTED("interrupted", terminal = true),
    FAILED("failed", terminal = true),
}

enum class PartKind(override val wire: String) : WireValue {
    TEXT("text"),
    REASONING_SUMMARY("reasoning_summary"),
    TOOL_CALL("tool_call"),
    TOOL_RESULT("tool_result"),
    ATTACHMENT("attachment"),
    AUDIO("audio"),
    CITATION("citation"),
}

/** One ordered part of a message. [ref] points at an attachment, tool call or audio clip when the kind has one. */
data class MessagePart(
    val index: Int,
    val kind: PartKind,
    val body: String,
    val ref: String?,
)

data class Message(
    val id: MessageId,
    val spaceId: SpaceId,
    val chatId: ChatId,
    val parentId: MessageId?,
    val branchRootId: MessageId?,
    val versionOf: MessageId?,
    val role: MessageRole,
    val state: MessageState,
    val routeId: String?,
    val clientMessageId: ClientMessageId,
    val errorCode: String?,
    val parts: List<MessagePart>,
    val createdAt: Long,
    val updatedAt: Long,
) {
    /** The concatenated text parts, in order. */
    val text: String get() = parts.filter { it.kind == PartKind.TEXT }.joinToString("") { it.body }
}

data class Attachment(
    val id: AttachmentId,
    val spaceId: SpaceId,
    val mime: String,
    val bytes: Long,
    val width: Int?,
    val height: Int?,
    val pages: Int?,
    val createdAt: Long,
)

enum class RunState(override val wire: String, val terminal: Boolean) : WireValue {
    RUNNING("running", terminal = false),
    WAITING_APPROVAL("waiting_approval", terminal = false),
    COMPLETED("completed", terminal = true),
    STOPPED("stopped", terminal = true),
    INTERRUPTED("interrupted", terminal = true),
    FAILED("failed", terminal = true),
}

/** Accounted usage of one run. [costMicros] is in millionths of the catalog currency unit (USD in R1). */
data class Usage(
    val tokensIn: Long = 0,
    val tokensCached: Long = 0,
    val tokensOut: Long = 0,
    val audioSeconds: Double = 0.0,
    val costMicros: Long = 0,
)

data class Run(
    val id: RunId,
    val spaceId: SpaceId,
    val chatId: ChatId,
    val triggerMessageId: MessageId,
    val state: RunState,
    val steps: Long,
    val usage: Usage,
    val routeIds: List<String>,
    val createdAt: Long,
    val updatedAt: Long,
)

enum class ToolCallStatus(override val wire: String, val terminal: Boolean) : WireValue {
    PENDING("pending", terminal = false),
    RUNNING("running", terminal = false),
    SUCCEEDED("succeeded", terminal = true),
    FAILED("failed", terminal = true),
    DENIED("denied", terminal = true),
    CANCELLED("cancelled", terminal = true),
}

data class ToolCall(
    val id: ToolCallId,
    val spaceId: SpaceId,
    val runId: RunId,
    val tool: String,
    val argsJson: String,
    val status: ToolCallStatus,
    /** True when the call's inputs include untrusted content (web pages, tool results, MCP output). */
    val tainted: Boolean,
    val resultPartRef: String?,
    val durationMs: Long?,
    val createdAt: Long,
    val updatedAt: Long,
)

/** Effect lifecycle (ADR-013, architecture §6.4). `OUTCOME_UNKNOWN` is never retried blindly. */
enum class EffectState(override val wire: String, val terminal: Boolean) : WireValue {
    PROPOSED("proposed", terminal = false),
    AWAITING_APPROVAL("awaiting_approval", terminal = false),
    APPROVED("approved", terminal = false),
    DENIED("denied", terminal = true),
    EXPIRED("expired", terminal = true),
    BLOCKED("blocked", terminal = true),
    DISPATCHING("dispatching", terminal = false),
    SUCCEEDED("succeeded", terminal = true),
    FAILED("failed", terminal = true),
    OUTCOME_UNKNOWN("outcome_unknown", terminal = false),
    RECONCILING("reconciling", terminal = false),
    RECONCILED_SUCCEEDED("reconciled_succeeded", terminal = true),
    RECONCILED_FAILED("reconciled_failed", terminal = true),
    USER_RESOLVED("user_resolved", terminal = true),
}

data class Effect(
    val id: EffectId,
    val spaceId: SpaceId,
    val runId: RunId?,
    val kind: String,
    val target: String,
    /** The canonical effect object (RFC 8785 JSON) that the approval binds. */
    val ceoJson: String,
    val ceoHash: String,
    val state: EffectState,
    val clientRequestId: String,
    val attempt: Long,
    val lastError: String?,
    val supersedes: EffectId?,
    val createdAt: Long,
    val updatedAt: Long,
)
