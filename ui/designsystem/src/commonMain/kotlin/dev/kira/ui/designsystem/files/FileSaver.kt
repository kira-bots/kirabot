package dev.kira.ui.designsystem.files

/** What a host's save dialog did with a file Kira offered (C-11 export, AT-BACKUP-01). */
enum class FileSaveOutcome { SAVED, CANCELLED, FAILED }

/**
 * Saves bytes to a file the user picks with the platform's own dialog: the system document creator on Android, the
 * document picker's export mode on iOS and the native save dialog on desktop. Kira needs no storage permission.
 */
fun interface FileSaver {
    suspend fun save(suggestedName: String, mimeType: String, bytes: ByteArray): FileSaveOutcome
}

/** A file name from a chat title: letters, digits, spaces, `-` and `_` only, at most 60 characters. */
fun safeFileStem(title: String, fallback: String): String {
    val cleaned = title.filter { it.isLetterOrDigit() || it == ' ' || it == '-' || it == '_' }.trim().take(60).trim()
    return cleaned.ifEmpty { fallback }
}
