package dev.kira.domain.providers

import dev.kira.core.model.AttachmentId
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** Input attachment prepared from the encrypted attachment store for outbound provider delivery (T-R1-CORE-05). */
data class OutboundAttachment(
    val sha256: String,
    val fileName: String,
    val mimeType: String,
    val bytes: ByteArray,
    val extractedText: String? = null,
    val pageCount: Int? = null,
)

/** Destination disclosure shown to the user before sending attachments (AT-CHAT-02, AT-CHAT-08). */
data class RecipientPreview(
    val destinationHost: String,
    val modelDisplayName: String,
    val dialect: Dialect,
    val attachmentCount: Int,
    val totalBytes: Long,
    val deliveryModes: Map<String, DeliveryMode>,
)

enum class DeliveryMode {
    NATIVE_IMAGE,
    NATIVE_PDF,
    NATIVE_AUDIO,
    INLINE_TEXT,
    EXTRACTED_TEXT_FALLBACK,
    UNSUPPORTED,
}

data class MappedAttachmentResult(
    val parts: List<InferencePart>,
    val preview: RecipientPreview,
)

/**
 * Maps stored attachments to each route's native input or extracted-text fallback according to route
 * capabilities, with explicit recipient disclosure (T-R1-CORE-05, AT-CHAT-02, AT-CHAT-08).
 */
@OptIn(ExperimentalEncodingApi::class)
object AttachmentMapper {
    const val DEFAULT_MAX_IMAGE_BYTES: Long = 10L * 1024 * 1024
    const val DEFAULT_MAX_PDF_BYTES: Long = 25L * 1024 * 1024
    const val DEFAULT_MAX_TEXT_CHARS: Int = 120_000
    private const val MIN_TEXT_CHARS = 24_000
    private const val MAX_TEXT_CHARS = 1_000_000

    /**
     * How much of a text file goes to the model: about half its context window at roughly four characters a token,
     * so a 160k-character report fits a 128k-token model whole (live OpenAI qualification 2026-12-05 cut it at a fixed
     * 120k characters and the model invented the missing end).
     */
    fun textBudgetFor(resolved: ResolvedRoute): Int =
        (resolved.capabilities.contextWindow.toLong() * 2).coerceIn(MIN_TEXT_CHARS.toLong(), MAX_TEXT_CHARS.toLong()).toInt()

    /** Told to the model after a file that was cut, so it says the rest was not read instead of guessing it. */
    fun truncationNote(sent: Int, total: Int): String =
        "\n[Kira: only the first $sent of $total characters of this file were sent. The rest was not read: " +
            "tell the user so, and do not guess what it says.]"

    fun mapForRoute(
        resolved: ResolvedRoute,
        attachments: List<OutboundAttachment>,
        maxImageBytes: Long = DEFAULT_MAX_IMAGE_BYTES,
        maxPdfBytes: Long = DEFAULT_MAX_PDF_BYTES,
        maxTextChars: Int = textBudgetFor(resolved),
    ): Outcome<MappedAttachmentResult> {
        val caps = resolved.capabilities
        val parts = mutableListOf<InferencePart>()
        val modes = linkedMapOf<String, DeliveryMode>()

        for (att in attachments) {
            val mime = att.mimeType.lowercase()
            when {
                mime.startsWith("image/") -> {
                    if (!caps.vision) {
                        modes[att.fileName] = DeliveryMode.UNSUPPORTED
                        return Outcome.Failure(
                            KiraError.InvalidRequest("Model ${resolved.route.displayName} does not support image attachments (${att.fileName})"),
                        )
                    }
                    if (att.bytes.size.toLong() > maxImageBytes) {
                        return Outcome.Failure(
                            KiraError.InvalidRequest("Image ${att.fileName} exceeds limit of ${maxImageBytes / (1024 * 1024)} MB"),
                        )
                    }
                    modes[att.fileName] = DeliveryMode.NATIVE_IMAGE
                    parts += InferencePart.Attachment(
                        attachmentId = AttachmentId(att.sha256),
                        mime = att.mimeType,
                        filename = att.fileName,
                        base64Data = Base64.encode(att.bytes),
                    )
                }

                mime == "application/pdf" -> {
                    if (caps.pdf && att.bytes.size.toLong() <= maxPdfBytes) {
                        modes[att.fileName] = DeliveryMode.NATIVE_PDF
                        parts += InferencePart.Attachment(
                            attachmentId = AttachmentId(att.sha256),
                            mime = att.mimeType,
                            filename = att.fileName,
                            base64Data = Base64.encode(att.bytes),
                        )
                    } else if (!att.extractedText.isNullOrBlank()) {
                        modes[att.fileName] = DeliveryMode.EXTRACTED_TEXT_FALLBACK
                        val text = att.extractedText.take(maxTextChars)
                        val truncatedNote = if (att.extractedText.length > maxTextChars) truncationNote(text.length, att.extractedText.length) else ""
                        parts += InferencePart.Text(
                            "Attachment PDF (${att.fileName}, ${att.pageCount ?: "?"} pages, extracted text):\n$text$truncatedNote",
                        )
                    } else {
                        modes[att.fileName] = DeliveryMode.UNSUPPORTED
                        return Outcome.Failure(
                            KiraError.InvalidRequest("Model ${resolved.route.displayName} cannot read PDF ${att.fileName} natively and no extracted text is available"),
                        )
                    }
                }

                mime.startsWith("audio/") -> {
                    if (!caps.audioIn) {
                        modes[att.fileName] = DeliveryMode.UNSUPPORTED
                        return Outcome.Failure(
                            KiraError.InvalidRequest("Model ${resolved.route.displayName} does not support audio input (${att.fileName})"),
                        )
                    }
                    modes[att.fileName] = DeliveryMode.NATIVE_AUDIO
                    parts += InferencePart.Attachment(
                        attachmentId = AttachmentId(att.sha256),
                        mime = att.mimeType,
                        filename = att.fileName,
                        base64Data = Base64.encode(att.bytes),
                    )
                }

                mime.startsWith("text/") || mime == "application/json" || mime == "application/xml" -> {
                    modes[att.fileName] = DeliveryMode.INLINE_TEXT
                    val full = att.bytes.decodeToString()
                    val text = full.take(maxTextChars)
                    val truncatedNote = if (full.length > maxTextChars) truncationNote(text.length, full.length) else ""
                    parts += InferencePart.Text("Attachment (${att.fileName}):\n$text$truncatedNote")
                }

                else -> {
                    modes[att.fileName] = DeliveryMode.UNSUPPORTED
                    return Outcome.Failure(
                        KiraError.InvalidRequest("Unsupported attachment type: ${att.mimeType} (${att.fileName})"),
                    )
                }
            }
        }

        val host = runCatching {
            val stripped = resolved.account.baseUrl.substringAfter("://")
            stripped.substringBefore("/").substringBefore("?")
        }.getOrDefault(resolved.account.baseUrl)

        return Outcome.Success(
            MappedAttachmentResult(
                parts = parts,
                preview = RecipientPreview(
                    destinationHost = host,
                    modelDisplayName = resolved.route.displayName,
                    dialect = resolved.account.dialect,
                    attachmentCount = attachments.size,
                    totalBytes = attachments.sumOf { it.bytes.size.toLong() },
                    deliveryModes = modes,
                ),
            ),
        )
    }
}
