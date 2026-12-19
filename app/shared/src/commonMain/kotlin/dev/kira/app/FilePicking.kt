package dev.kira.app

/** A file the user picked to attach. [bytes] holds at most [PICK_READ_LIMIT] bytes, enough to tell an oversized file. */
class PickedFile(
    val name: String,
    val mimeType: String,
    val bytes: ByteArray,
    /** True when platform camera capture already baked EXIF orientation and compressed the image. */
    val preNormalized: Boolean = false,
)

/** What a host's file/media picker returned (AT-CHAT-02). */
sealed interface FilePickResult {
    class Picked(val file: PickedFile) : FilePickResult

    class PickedMany(val files: List<PickedFile>) : FilePickResult

    data object Cancelled : FilePickResult

    /** The user chose a file, but the system could not open it, e.g. a cloud document that is offline. */
    data object Unreadable : FilePickResult

    /** Camera or media permission was denied by the user or OS policy. */
    data object PermissionDenied : FilePickResult

    /** Requested capture hardware (such as a camera) is unavailable on this device. */
    data object Unavailable : FilePickResult
}

/** Platform-native attachment pickers offered by the composer `+` button. */
data class AttachmentPickers(
    val pickCamera: (suspend () -> FilePickResult)? = null,
    val pickPhotos: (suspend () -> FilePickResult)? = null,
    val pickFiles: (suspend () -> FilePickResult)? = null,
) {
    val availableCount: Int get() = listOfNotNull(pickCamera, pickPhotos, pickFiles).size
}

/** Maximum number of files queued on a single outgoing message. */
const val MAX_PENDING_ATTACHMENTS: Int = 8

/**
 * Normalizes a captured or picked image BEFORE [dev.kira.core.database.AttachmentStore.put] strips EXIF metadata:
 * bakes EXIF rotation into upright pixels, downscales long edges above [maxLongEdgePx], and converts HEIC/JPEG/PNG
 * camera captures into compact JPEG at [jpegQuality]%. Animated GIFs and non-images pass through unchanged.
 */
expect fun normalizeImageForAttachment(
    bytes: ByteArray,
    mimeType: String,
    maxLongEdgePx: Int = 2048,
    jpegQuality: Int = 85,
): Pair<ByteArray, String>

/** What a host's save dialog did with the bytes it was given (chat exports and backups). */
enum class FileSaveResult { SAVED, CANCELLED, FAILED }

/** A host's save dialog: writes the bytes to a file the user picks, starting from the suggested name. */
typealias SaveFile = suspend (suggestedName: String, mimeType: String, bytes: ByteArray) -> FileSaveResult

/** Images go to vision models as they are, so they keep a lower limit than documents (T-R1-CORE-05). */
const val MAX_IMAGE_BYTES: Int = 10 * 1024 * 1024
const val MAX_FILE_BYTES: Int = 25 * 1024 * 1024

/** Pickers read one byte past the largest limit and stop, so a huge file is refused without loading it whole. */
const val PICK_READ_LIMIT: Int = MAX_FILE_BYTES + 1

/** The MIME types the pickers offer; the same set [dev.kira.domain.providers.InferenceHistory.checkSupported] takes. */
val PICKABLE_MIME_TYPES: List<String> = listOf("image/*", "application/pdf", "text/*", "application/json", "application/xml", "audio/*")

/** A MIME type from a file name, for hosts whose picker reports none. Unknown names give an octet stream. */
fun mimeTypeForFileName(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
    "png" -> "image/png"
    "jpg", "jpeg" -> "image/jpeg"
    "gif" -> "image/gif"
    "webp" -> "image/webp"
    "heic" -> "image/heic"
    "pdf" -> "application/pdf"
    "txt", "log" -> "text/plain"
    "md", "markdown" -> "text/markdown"
    "csv" -> "text/csv"
    "html", "htm" -> "text/html"
    "json" -> "application/json"
    "xml" -> "application/xml"
    "kt", "kts", "java", "py", "js", "ts", "swift", "c", "h", "cpp", "rs", "go", "sh", "yaml", "yml", "toml" -> "text/plain"
    "mp3" -> "audio/mpeg"
    "m4a" -> "audio/mp4"
    "wav" -> "audio/wav"
    "ogg", "opus" -> "audio/ogg"
    else -> "application/octet-stream"
}
