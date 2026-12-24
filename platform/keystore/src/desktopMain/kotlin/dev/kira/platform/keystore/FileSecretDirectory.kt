package dev.kira.platform.keystore

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.util.Base64
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

/** One file per secret, named by the base64url of its reference, written atomically. */
internal class FileSecretDirectory(private val dir: Path) {
    fun path(ref: String): Path = dir.resolve(encoder.encodeToString(ref.encodeToByteArray()))

    fun read(ref: String): ByteArray? = path(ref).takeIf { it.exists() }?.let(Files::readAllBytes)

    fun write(ref: String, bytes: ByteArray) {
        ensureDir()
        val tmp = Files.createTempFile(dir, ".w", ".tmp")
        try {
            runCatching { Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------")) }
            Files.write(tmp, bytes)
            Files.move(tmp, path(ref), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(tmp)
        }
    }

    fun delete(ref: String) {
        Files.deleteIfExists(path(ref))
    }

    fun refs(): List<String> = if (!dir.exists()) {
        emptyList()
    } else {
        dir.listDirectoryEntries().mapNotNull { p ->
            runCatching { decoder.decode(p.name).decodeToString() }.getOrNull()
        }
    }

    private fun ensureDir() {
        if (!dir.exists()) {
            Files.createDirectories(dir)
        }
        runCatching { Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwx------")) }
    }

    private companion object {
        val encoder: Base64.Encoder = Base64.getUrlEncoder().withoutPadding()
        val decoder: Base64.Decoder = Base64.getUrlDecoder()
    }
}
