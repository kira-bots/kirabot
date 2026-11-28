package dev.kira.core.database

import java.nio.file.Files

class JvmKiraStoreTest : KiraStoreContract() {
    override val factory: EncryptedDriverFactory =
        JvmEncryptedDriverFactory(Files.createTempDirectory("kira-store-v1").toFile().apply { deleteOnExit() })
}
