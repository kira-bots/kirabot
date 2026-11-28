package dev.kira.platform.sharein

import java.io.File
import java.nio.file.Files

/** Desktop file/text share intake helper with bounded reads (Issue #10). */
object DesktopShareIntake {
    private const val MAX_SHARE_BYTES = 50L * 1024L * 1024L

    fun fromFile(file: File): SharedPayload.Binary? {
        if (!file.isFile || file.length() > MAX_SHARE_BYTES) return null
        val mime = runCatching { Files.probeContentType(file.toPath()) }.getOrNull() ?: "application/octet-stream"
        return SharedPayload.Binary(mime, file.name, file.readBytes())
    }
}
