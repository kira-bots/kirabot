package dev.kira.desktop

import dev.kira.app.FilePickResult
import dev.kira.app.PICK_READ_LIMIT
import dev.kira.app.PickedFile
import dev.kira.app.mimeTypeForFileName
import dev.kira.app.FileSaveResult
import java.awt.FileDialog
import java.awt.Frame
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The desktop attach dialog (AT-CHAT-02): the platform's native file dialog, opened from the composition's
 * thread, which is the AWT event thread. The file is read off that thread, at most [PICK_READ_LIMIT] bytes.
 */
internal suspend fun pickDesktopFile(owner: Frame?, title: String, readLimit: Int = PICK_READ_LIMIT): FilePickResult {
    val selected = withContext(Dispatchers.Main) {
        val dialog = FileDialog(owner, title, FileDialog.LOAD).apply { isMultipleMode = false }
        try {
            dialog.isVisible = true
            val directory = dialog.directory
            val name = dialog.file
            if (directory == null || name == null) null else directory to name
        } finally {
            dialog.dispose()
        }
    } ?: return FilePickResult.Cancelled
    val (directory, name) = selected
    val file = File(directory, name)
    return withContext(Dispatchers.IO) {
        runCatching {
            val type = runCatching { Files.probeContentType(file.toPath()) }.getOrNull()
                ?.takeUnless { it == "application/octet-stream" }
                ?: mimeTypeForFileName(name)
            val bytes = file.inputStream().use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(64 * 1024)
                var total = 0
                while (total < readLimit) {
                    val n = input.read(buffer, 0, minOf(buffer.size, readLimit - total))
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    total += n
                }
                out.toByteArray()
            }
            FilePickResult.Picked(PickedFile(name, type, bytes))
        }.getOrElse { FilePickResult.Unreadable }
    }
}

/**
 * The desktop save dialog for chat exports and backups (C-11, AT-BACKUP-01). The file is written off the AWT event
 * thread; an existing file is replaced only after the dialog's own overwrite confirmation.
 */
internal suspend fun saveDesktopFile(owner: Frame?, title: String, suggestedName: String, bytes: ByteArray): FileSaveResult {
    val selected = withContext(Dispatchers.Main) {
        val dialog = FileDialog(owner, title, FileDialog.SAVE).apply { file = suggestedName }
        try {
            dialog.isVisible = true
            val directory = dialog.directory
            val name = dialog.file
            if (directory == null || name == null) null else directory to name
        } finally {
            dialog.dispose()
        }
    } ?: return FileSaveResult.CANCELLED
    val (directory, name) = selected
    return withContext(Dispatchers.IO) {
        runCatching { File(directory, name).writeBytes(bytes) }
            .fold(onSuccess = { FileSaveResult.SAVED }, onFailure = { FileSaveResult.FAILED })
    }
}
