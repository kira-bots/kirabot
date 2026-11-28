package dev.kira.core.database

import co.touchlab.sqliter.DatabaseFileContext
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fread

class IosEncryptedStoreTest : EncryptedStoreContract() {
    override val factory: EncryptedDriverFactory = NativeEncryptedDriverFactory()

    @OptIn(ExperimentalForeignApi::class)
    override fun fileHeader(name: String): ByteArray {
        val path = DatabaseFileContext.databasePath(name, null)
        val file = fopen(path, "rb") ?: error("cannot open $path")
        try {
            val header = ByteArray(16)
            header.usePinned { fread(it.addressOf(0), 1u, 16u, file) }
            return header
        } finally {
            fclose(file)
        }
    }

    override fun cipherQuery(): String = "SELECT sqlite3mc_version()"
}
