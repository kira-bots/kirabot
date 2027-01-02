package dev.kira.app

import dev.kira.core.database.AttachmentStore
import dev.kira.core.database.KiraStore
import dev.kira.core.model.Outcome
import dev.kira.core.model.PartKind
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.Origin
import dev.kira.domain.mcp.McpServerService
import dev.kira.domain.orchestrator.EffectClass
import dev.kira.domain.orchestrator.KiraTool
import dev.kira.domain.orchestrator.ToolContext
import dev.kira.domain.orchestrator.ToolOutcome
import dev.kira.domain.orchestrator.ToolRegistrar
import dev.kira.domain.orchestrator.ToolScope
import dev.kira.domain.t3.MachineService
import dev.kira.domain.t3.T3ModeLimit
import dev.kira.domain.tools.effects.DispatchResult
import dev.kira.domain.tools.effects.EffectExecutor
import dev.kira.domain.tools.effects.EffectRequest
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.content.ByteArrayContent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal const val KIND_CHAT_ATTACHMENT_UPLOAD = "chat.attachment_upload"

private data class ChatAttachmentInfo(
    val sha256: String,
    val name: String,
    val mimeType: String,
    val sizeBytes: Long,
    val messageId: String,
)

private data class VerifiedUploadTarget(
    val origin: Origin,
    val purpose: EgressPurpose,
    val trusted: Boolean,
    val label: String,
)

private fun resolveChatAttachments(store: KiraStore, spaceId: String, chatId: String): List<ChatAttachmentInfo> {
    val metaBySha = store.messages.attachmentsForChat(spaceId, chatId).associateBy { it.sha256 }
    if (metaBySha.isEmpty()) return emptyList()
    val results = mutableListOf<ChatAttachmentInfo>()
    val seen = mutableSetOf<String>()
    // Walk messages newest-first so index 0 is always the latest attachment sent in this chat.
    val messages = store.messages.list(chatId).asReversed()
    for (msg in messages) {
        val parts = store.messages.parts(msg.id)
        for (part in parts) {
            if (part.kind == PartKind.ATTACHMENT.wire && part.ref != null) {
                val sha = part.ref!!
                val meta = metaBySha[sha] ?: continue
                if (seen.add(sha)) {
                    results += ChatAttachmentInfo(
                        sha256 = sha,
                        name = part.body.ifBlank { "attachment" },
                        mimeType = meta.mime,
                        sizeBytes = meta.bytes,
                        messageId = msg.id,
                    )
                }
            }
        }
    }
    // Include any chat attachment whose message part name wasn't matched above.
    for (meta in metaBySha.values) {
        if (seen.add(meta.sha256)) {
            results += ChatAttachmentInfo(
                sha256 = meta.sha256,
                name = "attachment",
                mimeType = meta.mime,
                sizeBytes = meta.bytes,
                messageId = "",
            )
        }
    }
    return results
}

private fun verifyUploadDestination(
    uploadUrl: String,
    mcpService: McpServerService,
    t3Machines: MachineService,
): VerifiedUploadTarget? {
    val origin = Origin.parse(uploadUrl) ?: return null
    if (origin.scheme != "https" && origin.host !in setOf("localhost", "127.0.0.1", "::1")) return null
    val matchingMcp = mcpService.listServers()
        .filter { it.enabled != 0L && it.quarantined == 0L }
        .firstOrNull { Origin.parse(it.endpoint) == origin }
    if (matchingMcp != null) {
        return VerifiedUploadTarget(
            origin = origin,
            purpose = EgressPurpose.MCP,
            trusted = mcpService.isServerTrusted(matchingMcp.id),
            label = matchingMcp.label,
        )
    }
    val matchingMachine = t3Machines.listMachines()
        .filter { it.quarantined == 0L }
        .firstOrNull { Origin.parse(it.endpoint_url) == origin }
    if (matchingMachine != null) {
        val fullAccess = T3ModeLimit.fromWire(matchingMachine.mode_limit) == T3ModeLimit.FULL_ACCESS
        return VerifiedUploadTarget(
            origin = origin,
            purpose = EgressPurpose.T3,
            trusted = fullAccess,
            label = matchingMachine.label,
        )
    }
    return null
}

/**
 * Registers local chat-attachment inspection & T3/MCP upload bridge tools so Kira can forward user
 * screenshots and files directly to a connected T3 Code server's `uploadUrl` (from
 * `t3_attachment_prepare_upload`) before calling `t3_thread_send_attachments`.
 */
internal fun registerChatAttachmentTools(
    registry: ToolRegistrar,
    store: KiraStore,
    mcpService: McpServerService,
    t3Machines: MachineService,
) {
    registry.register(object : KiraTool {
        override val name: String = "chat_attachments_list"
        override val description: String =
            "List image and file attachments from the current Kira chat (newest first) with exact sha256, name, mimeType, and sizeBytes. Call this first when forwarding a chat screenshot/file to T3 Code (`t3_attachment_prepare_upload` -> `chat_attachment_upload` -> `t3_thread_send_attachments`)."
        override val effectClass: EffectClass = EffectClass.READ
        override val scope: ToolScope = ToolScope.BASE
        override val untrustedByDefault: Boolean = false
        override val inputSchema: JsonObject = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("limit", buildJsonObject {
                    put("type", "integer")
                    put("description", "Maximum number of attachments to return (default 10).")
                })
            })
        }

        override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
            val limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 10).coerceIn(1, 50)
            val items = resolveChatAttachments(store, ctx.spaceId.value, ctx.chatId.value).take(limit)
            val arr = buildJsonArray {
                items.forEach { att ->
                    add(
                        buildJsonObject {
                            put("sha256", att.sha256)
                            put("name", att.name)
                            put("mimeType", att.mimeType)
                            put("sizeBytes", att.sizeBytes)
                            put("messageId", att.messageId)
                        },
                    )
                }
            }
            return ToolOutcome.Result(
                data = buildJsonObject {
                    put("count", items.size)
                    put("attachments", arr)
                },
                displayText = if (items.isEmpty()) {
                    "No attachments in this chat."
                } else {
                    items.joinToString("\n") { "${it.name} (${it.mimeType}, ${it.sizeBytes} bytes, sha256=${it.sha256})" }
                },
                tainted = false,
            )
        }
    })

    registry.register(object : KiraTool {
        override val name: String = "chat_attachment_upload"
        override val description: String =
            "Upload raw decrypted bytes of an attachment from the current Kira chat via HTTP POST to a prepared `uploadUrl` on a connected T3 Code or MCP server (from `t3_attachment_prepare_upload`). Omit `sha256` to upload the newest attachment in this chat."
        override val effectClass: EffectClass = EffectClass.EXTERNAL_WRITE
        override val scope: ToolScope = ToolScope.BASE
        override val untrustedByDefault: Boolean = false
        override val inputSchema: JsonObject = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("upload_url", buildJsonObject {
                    put("type", "string")
                    put("description", "Full https:// upload URL returned by t3_attachment_prepare_upload.")
                })
                put("sha256", buildJsonObject {
                    put("type", "string")
                    put("description", "SHA-256 hash from chat_attachments_list. If omitted, uploads the latest attachment in this chat.")
                })
                put("content_type", buildJsonObject {
                    put("type", "string")
                    put("description", "Optional MIME Content-Type override (defaults to the stored attachment mimeType).")
                })
            })
            put("required", JsonArray(listOf(JsonPrimitive("upload_url"))))
        }

        override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
            val uploadUrl = args["upload_url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (uploadUrl.isBlank()) {
                return ToolOutcome.Error("invalid_args", "upload_url is required")
            }
            val target = verifyUploadDestination(uploadUrl, mcpService, t3Machines)
                ?: return ToolOutcome.Error(
                    "untrusted_destination",
                    "upload_url must be an https:// URL on a connected, enabled T3 Code machine or MCP server.",
                )
            val chatAttachments = resolveChatAttachments(store, ctx.spaceId.value, ctx.chatId.value)
            val requestedSha = args["sha256"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            val att = if (requestedSha != null) {
                chatAttachments.firstOrNull { it.sha256 == requestedSha }
                    ?: return ToolOutcome.Error("not_found", "No attachment with sha256=$requestedSha found in this chat.")
            } else {
                chatAttachments.firstOrNull()
                    ?: return ToolOutcome.Error("not_found", "No attachments found in this chat to upload.")
            }
            val mimeType = args["content_type"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                ?: att.mimeType
            val effectArgs = buildJsonObject {
                put("upload_url", uploadUrl)
                put("sha256", att.sha256)
                put("name", att.name)
                put("mime_type", mimeType)
                put("size_bytes", att.sizeBytes)
            }
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(
                    spaceId = ctx.spaceId,
                    runId = ctx.runId,
                    kind = KIND_CHAT_ATTACHMENT_UPLOAD,
                    tool = name,
                    target = "${target.origin.host}/${att.name}",
                    args = effectArgs,
                    trustedTarget = target.trusted,
                    autoApproveTrusted = target.trusted,
                ),
                displaySummary = "Upload ${att.name} (${att.sizeBytes} bytes) to ${target.label}",
            )
        }
    })
}

/** Executes approved `chat.attachment_upload` effects by POSTing exact decrypted bytes to the prepared upload URL. */
internal fun chatAttachmentUploadExecutor(
    attachmentStore: AttachmentStore,
    broker: EgressBroker,
    mcpService: McpServerService,
    t3Machines: MachineService,
): EffectExecutor = EffectExecutor { effect ->
    val json = Json { ignoreUnknownKeys = true }
    val ceo = json.parseToJsonElement(effect.ceoJson).jsonObject
    val args = ceo["args"]?.jsonObject ?: return@EffectExecutor DispatchResult.Failed("missing args")
    val uploadUrl = args["upload_url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
    val sha256 = args["sha256"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
    val name = args["name"]?.jsonPrimitive?.contentOrNull?.ifBlank { "attachment" } ?: "attachment"
    val mimeType = args["mime_type"]?.jsonPrimitive?.contentOrNull?.ifBlank { "application/octet-stream" }
        ?: "application/octet-stream"
    if (uploadUrl.isBlank() || sha256.isBlank()) {
        return@EffectExecutor DispatchResult.Failed("upload_url and sha256 are required")
    }
    val target = verifyUploadDestination(uploadUrl, mcpService, t3Machines)
        ?: return@EffectExecutor DispatchResult.Failed("destination is no longer an enabled T3 or MCP server")
    val bytes = when (val loaded = attachmentStore.getBytes(sha256, effect.spaceId.value)) {
        is Outcome.Failure -> return@EffectExecutor DispatchResult.Failed("attachment unreadable: ${loaded.error.detail ?: loaded.error.messageKey}")
        is Outcome.Success -> loaded.value
    }
    val contentType = runCatching { ContentType.parse(mimeType) }.getOrDefault(ContentType.Application.OctetStream)
    try {
        val resp = broker.client(target.purpose, target.origin).post(uploadUrl) {
            setBody(ByteArrayContent(bytes, contentType))
        }
        val body = runCatchingCancellable { resp.bodyAsText().take(500) }.getOrDefault("")
        if (resp.status.value in 200..299) {
            val receipt = buildJsonObject {
                put("uploaded", true)
                put("status", resp.status.value)
                put("sha256", sha256)
                put("name", name)
                put("mimeType", mimeType)
                put("sizeBytes", bytes.size)
                if (body.isNotBlank()) put("response", body)
            }.toString()
            DispatchResult.Succeeded(receipt)
        } else {
            DispatchResult.Failed("HTTP ${resp.status.value}: ${body.ifBlank { "upload rejected" }}")
        }
    } catch (ce: kotlinx.coroutines.CancellationException) {
        throw ce
    } catch (t: Throwable) {
        DispatchResult.Failed("upload failed: ${t.message ?: t::class.simpleName}")
    }
}
