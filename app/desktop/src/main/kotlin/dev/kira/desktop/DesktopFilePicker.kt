package dev.kira.desktop

import dev.kira.app.FilePickResult
import dev.kira.app.PICK_READ_LIMIT
import dev.kira.app.PickedFile
import dev.kira.app.mimeTypeForFileName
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
internal suspend fun pickDesktopFile(owner: Frame?, title: String): FilePickResult {
    val dialog = FileDialog(owner, title, FileDialog.LOAD).apply { isMultipleMode = false }
    dialog.isVisible = true
    val directory = dialog.directory
    val name = dialog.file
    dialog.dispose()
    if (directory == null || name == null) return FilePickResult.Cancelled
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
                while (total < PICK_READ_LIMIT) {
                    val n = input.read(buffer, 0, minOf(buffer.size, PICK_READ_LIMIT - total))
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
