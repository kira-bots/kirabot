package dev.kira.core.database

import java.io.File
import java.nio.file.Files

class JvmEncryptedStoreTest : EncryptedStoreContract() {
    private val directory: File = Files.createTempDirectory("kira-store").toFile().apply { deleteOnExit() }

    override val factory: EncryptedDriverFactory = JvmEncryptedDriverFactory(directory)

    override fun fileHeader(name: String): ByteArray = File(directory, name).inputStream().use { it.readNBytes(16) }

    override fun cipherQuery(): String = "SELECT sqlite3mc_version()"
}
