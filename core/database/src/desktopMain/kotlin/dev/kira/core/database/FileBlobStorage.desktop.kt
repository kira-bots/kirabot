package dev.kira.core.database

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Atomic disk-backed encrypted blob storage for JVM desktop (T-R1-CORE-02, Issue #7). */
class FileBlobStorage(private val rootDir: File) : BlobStorage {
    override fun writeAtomic(relativePath: String, bytes: ByteArray) {
        val target = resolveSafe(relativePath)
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, ".${target.name}.tmp")
        tmp.writeBytes(bytes)
        try {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: Exception) {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    override fun read(relativePath: String): ByteArray? {
        val target = resolveSafe(relativePath)
        return if (target.isFile) target.readBytes() else null
    }

    override fun exists(relativePath: String): Boolean = resolveSafe(relativePath).isFile

    override fun delete(relativePath: String): Boolean = resolveSafe(relativePath).delete()

    private fun resolveSafe(relativePath: String): File {
        val rootCanon = rootDir.canonicalFile
        val resolved = File(rootCanon, relativePath).canonicalFile
        require(resolved.path.startsWith(rootCanon.path + File.separator) || resolved == rootCanon) {
            "blob path escapes root directory"
        }
        return resolved
    }
}
