package dev.kira.core.database

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Atomic disk-backed encrypted blob storage for JVM desktop (T-R1-CORE-02, Issue #7). */
class FileBlobStorage(private val rootDir: File) : BlobStorage {
    override fun writeAtomic(relativePath: String, bytes: ByteArray) {
        val target = resolveSafe(relativePath)
        val parent = requireNotNull(target.parentFile) { "blob target has no parent directory" }
        parent.mkdirs()
        val tmpPath = Files.createTempFile(parent.toPath(), ".${target.name}.", ".tmp")
        try {
            Files.write(tmpPath, bytes)
            try {
                Files.move(tmpPath, target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: Exception) {
                Files.move(tmpPath, target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (t: Throwable) {
            runCatching { Files.deleteIfExists(tmpPath) }
            throw t
        }
    }

    override fun read(relativePath: String): ByteArray? {
        val target = resolveSafe(relativePath)
        return if (target.isFile) target.readBytes() else null
    }

    override fun exists(relativePath: String): Boolean = resolveSafe(relativePath).isFile

    override fun delete(relativePath: String): Boolean {
        val target = resolveSafe(relativePath)
        return target.isFile && target.delete()
    }

    private fun resolveSafe(relativePath: String): File {
        require(relativePath.isNotBlank()) { "blob path must not be blank" }
        val rootCanon = rootDir.canonicalFile
        val resolved = File(rootCanon, relativePath).canonicalFile
        require(resolved != rootCanon && resolved.path.startsWith(rootCanon.path + File.separator)) {
            "blob path escapes root directory"
        }
        return resolved
    }
}
