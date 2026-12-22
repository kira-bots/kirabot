package dev.kira.domain.providers

import dev.kira.core.model.KiraError
import dev.kira.core.model.Message
import dev.kira.core.model.MessageId
import dev.kira.core.model.MessageRole
import dev.kira.core.model.Outcome
import dev.kira.core.model.PartKind
import dev.kira.core.model.SpaceId

/** A stored attachment, decrypted for delivery to a model. */
class StoredAttachment(
    val mimeType: String,
    val bytes: ByteArray,
    val extractedText: String? = null,
    val pageCount: Int? = null,
)

/** Reads an attachment from the encrypted attachment store of [spaceId] (T-R1-DATA-03). */
fun interface AttachmentSource {
    suspend fun load(spaceId: SpaceId, sha256: String): Outcome<StoredAttachment>

    /**
     * Fast metadata-only MIME lookup avoiding disk read & decryption for historical binary attachments
     * that will only be referenced by metadata placeholder in [InferenceHistory.build].
     */
    suspend fun peekMimeType(spaceId: SpaceId, sha256: String): String? = null
}

/**
 * Turns chat history into provider messages (T-R1-CORE-05, AT-CHAT-02). Attachment parts on user messages are read
 * from the [AttachmentSource] and mapped for the route by [AttachmentMapper]: images and PDFs natively when the model
 * reads them, text inline, and a clear failure when the model can't take the file.
 */
object InferenceHistory {
    /** Shown in place of an older attachment that can no longer be read, so one lost file never blocks the chat. */
    const val UNAVAILABLE_NOTE = "[An earlier attachment is no longer available.]"

    /**
     * [current] is the turn's own user message: its attachments must all reach the model, or the turn fails.
     * Without a [source], attachment parts are left out.
     */
    suspend fun build(
        history: List<Message>,
        route: ResolvedRoute,
        source: AttachmentSource?,
        current: MessageId,
    ): Outcome<List<InferenceMessage>> {
        val messages = mutableListOf<InferenceMessage>()
        for (msg in history) {
            val parts = mutableListOf<InferencePart>()
            msg.text.takeIf { it.isNotBlank() }?.let { parts += InferencePart.Text(it) }
            val attachmentParts = msg.parts.filter { it.kind == PartKind.ATTACHMENT && it.ref != null }
            if (attachmentParts.isNotEmpty() && msg.role == MessageRole.USER && source != null) {
                val loaded = mutableListOf<OutboundAttachment>()
                var unavailable = false
                for (part in attachmentParts) {
                    val sha256 = part.ref!!
                    val fileName = part.body.ifBlank { sha256.take(12) }
                    // Forensic Audit P5: for earlier turns, check metadata-only MIME first so we never
                    // decrypt old image/PDF/audio blobs from disk just to replace them with a text placeholder.
                    if (msg.id != current) {
                        val peekedMime = source.peekMimeType(msg.spaceId, sha256)?.lowercase()
                        val peekedIsBinary = peekedMime != null && (
                            peekedMime.startsWith("image/") || peekedMime == "application/pdf" || peekedMime.startsWith("audio/")
                            )
                        if (peekedIsBinary) {
                            parts += InferencePart.Text("[Earlier attachment: $fileName ($peekedMime, sha256=${sha256.take(12)}) — already sent in an earlier turn; call chat_attachments_list if you need to inspect or upload it.]")
                            continue
                        }
                    }
                    when (val read = source.load(msg.spaceId, sha256)) {
                        is Outcome.Success -> {
                            val mime = read.value.mimeType.lowercase()
                            val isBinaryMedia = mime.startsWith("image/") || mime == "application/pdf" || mime.startsWith("audio/")
                            // Only send heavy binary payloads (screenshots/PDFs/audio) inline on the turn they were attached;
                            // re-uploading old images on every subsequent step and future turn multiplies vision token costs.
                            if (msg.id != current && isBinaryMedia) {
                                parts += InferencePart.Text("[Earlier attachment: $fileName (${read.value.mimeType}, sha256=${sha256.take(12)}) — already sent in an earlier turn; call chat_attachments_list if you need to inspect or upload it.]")
                            } else {
                                loaded += OutboundAttachment(
                                    sha256 = sha256,
                                    fileName = fileName,
                                    mimeType = read.value.mimeType,
                                    bytes = read.value.bytes,
                                    extractedText = read.value.extractedText,
                                    pageCount = read.value.pageCount,
                                )
                            }
                        }
                        is Outcome.Failure -> {
                            if (msg.id == current) return read
                            unavailable = true
                        }
                    }
                }
                if (loaded.isNotEmpty()) {
                    when (val mapped = AttachmentMapper.mapForRoute(route, loaded)) {
                        is Outcome.Success -> parts += mapped.value.parts
                        // An older file this model can't read is described instead of failing every later turn.
                        is Outcome.Failure -> if (msg.id == current) return mapped else unavailable = true
                    }
                }
                if (unavailable) parts += InferencePart.Text(UNAVAILABLE_NOTE)
            }
            if (parts.isNotEmpty()) messages += InferenceMessage(role = msg.role, parts = parts)
        }
        return Outcome.Success(messages)
    }

    /** What a turn with these attachment types needs from the model, for automatic route choice. */
    fun requirementsFor(mimeTypes: List<String>): CapabilityRequirements = CapabilityRequirements(
        vision = mimeTypes.any { it.lowercase().startsWith("image/") },
        pdf = mimeTypes.any { it.lowercase() == "application/pdf" },
        audioIn = mimeTypes.any { it.lowercase().startsWith("audio/") },
    )

    /** Rejects a file type no model path can take, before anything is stored or sent. */
    fun checkSupported(mimeType: String): Outcome<Unit> {
        val mime = mimeType.lowercase()
        val ok = mime.startsWith("image/") || mime == "application/pdf" || mime.startsWith("audio/") ||
            mime.startsWith("text/") || mime == "application/json" || mime == "application/xml"
        return if (ok) Outcome.Success(Unit) else Outcome.Failure(KiraError.InvalidRequest("unsupported attachment type $mimeType"))
    }
}
