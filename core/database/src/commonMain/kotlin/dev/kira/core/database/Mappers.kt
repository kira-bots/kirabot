package dev.kira.core.database

import dev.kira.core.model.Attachment
import dev.kira.core.model.AttachmentId
import dev.kira.core.model.Chat
import dev.kira.core.model.ChatId
import dev.kira.core.model.ClientMessageId
import dev.kira.core.model.Effect
import dev.kira.core.model.EffectId
import dev.kira.core.model.Message
import dev.kira.core.model.MessageId
import dev.kira.core.model.MessagePart
import dev.kira.core.model.Run
import dev.kira.core.model.RunId
import dev.kira.core.model.Space
import dev.kira.core.model.SpaceId
import dev.kira.core.model.ToolCall
import dev.kira.core.model.ToolCallId
import dev.kira.core.model.Usage
import dev.kira.core.model.wireValueOf
import dev.kira.core.database.db.Attachment as AttachmentRow
import dev.kira.core.database.db.Chat as ChatRow
import dev.kira.core.database.db.Effect as EffectRow
import dev.kira.core.database.db.Message as MessageRow
import dev.kira.core.database.db.Message_part as PartRow
import dev.kira.core.database.db.Run as RunRow
import dev.kira.core.database.db.Space as SpaceRow
import dev.kira.core.database.db.Tool_call as ToolCallRow

// Store rows to domain entities (T-R1-CORE-01). The authority columns and storage paths stay in the store.
// Domain services that work on repository rows (the effect broker, the conversation engine) use them too.

fun SpaceRow.toModel() = Space(
    id = SpaceId(id),
    name = name,
    color = color,
    instructions = instructions,
    defaultRouteId = default_route_id,
    memoryScope = wireValueOf(memory_scope),
    archived = archived != 0L,
    createdAt = created_at,
    updatedAt = updated_at,
)

fun ChatRow.toModel() = Chat(
    id = ChatId(id),
    spaceId = SpaceId(space_id),
    title = title,
    titleSource = wireValueOf(title_source),
    pinned = pinned != 0L,
    state = wireValueOf(state),
    trashedAt = trashed_at,
    t3MachineId = t3_machine_id,
    t3ProjectId = t3_project_id,
    incognito = incognito != 0L,
    createdAt = created_at,
    updatedAt = updated_at,
    isHome = is_home != 0L,
    parentChatId = parent_chat_id?.let(::ChatId),
    spawnSourceMessageId = spawn_source_message_id?.let(::MessageId),
    threadStatus = runCatching { wireValueOf<dev.kira.core.model.ThreadStatus>(thread_status) }
        .getOrDefault(dev.kira.core.model.ThreadStatus.IDLE),
    summaryReceipt = summary_receipt,
)

fun PartRow.toModel() = MessagePart(index = idx.toInt(), kind = wireValueOf(kind), body = body, ref = ref)

fun MessageRow.toModel(parts: List<PartRow>) = Message(
    id = MessageId(id),
    spaceId = SpaceId(space_id),
    chatId = ChatId(chat_id),
    parentId = parent_id?.let(::MessageId),
    branchRootId = branch_root_id?.let(::MessageId),
    versionOf = version_of?.let(::MessageId),
    role = wireValueOf(role),
    state = wireValueOf(state),
    routeId = route_id,
    clientMessageId = ClientMessageId(client_msg_id),
    errorCode = error_code,
    parts = parts.sortedBy { it.idx }.map { it.toModel() },
    createdAt = created_at,
    updatedAt = updated_at,
)

fun AttachmentRow.toModel() = Attachment(
    id = AttachmentId(sha256),
    spaceId = SpaceId(space_id),
    mime = mime,
    bytes = bytes,
    width = width?.toInt(),
    height = height?.toInt(),
    pages = pages?.toInt(),
    createdAt = created_at,
)

fun RunRow.toModel() = Run(
    id = RunId(id),
    spaceId = SpaceId(space_id),
    chatId = ChatId(chat_id),
    triggerMessageId = MessageId(trigger_message_id),
    state = wireValueOf(state),
    steps = steps,
    usage = Usage(
        tokensIn = tokens_in,
        tokensCached = tokens_cached,
        tokensOut = tokens_out,
        audioSeconds = audio_seconds,
        costMicros = cost_micros,
    ),
    routeIds = route_ids.split(',').filter { it.isNotEmpty() },
    createdAt = created_at,
    updatedAt = updated_at,
)

fun ToolCallRow.toModel() = ToolCall(
    id = ToolCallId(id),
    spaceId = SpaceId(space_id),
    runId = RunId(run_id),
    tool = tool,
    argsJson = args_json,
    status = wireValueOf(status),
    tainted = tainted != 0L,
    resultPartRef = result_part_ref,
    durationMs = duration_ms,
    createdAt = created_at,
    updatedAt = updated_at,
)

fun EffectRow.toModel() = Effect(
    id = EffectId(id),
    spaceId = SpaceId(space_id),
    runId = run_id?.let(::RunId),
    kind = kind,
    target = target,
    ceoJson = ceo_json,
    ceoHash = ceo_hash,
    state = wireValueOf(state),
    clientRequestId = client_request_id,
    attempt = attempt,
    lastError = last_error,
    supersedes = supersedes?.let(::EffectId),
    createdAt = created_at,
    updatedAt = updated_at,
)
