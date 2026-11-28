package dev.kira.core.database

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal actual object StoreFiles {
    actual fun exists(path: String): Boolean = File(path).exists()

    actual fun copy(from: String, to: String) {
        Files.copy(File(from).toPath(), File(to).toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    actual fun delete(path: String) {
        File(path).delete()
    }

    actual fun list(directory: String): List<String> = File(directory).list()?.toList().orEmpty()
}
