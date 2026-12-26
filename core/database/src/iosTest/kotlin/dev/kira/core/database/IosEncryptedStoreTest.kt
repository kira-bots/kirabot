package dev.kira.core.database

import co.touchlab.sqliter.DatabaseFileContext
import dev.kira.security.crypto.SymmetricCrypto
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.test.runTest
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fread
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals

class IosEncryptedStoreTest : EncryptedStoreContract() {
    override val factory: EncryptedDriverFactory = NativeEncryptedDriverFactory()

    @Test
    fun encryptsAttachmentBytesWhileSqlCipherIsLinked() = runTest {
        val name = "linked-crypto-${Random.Default.nextLong().toULong()}.db"
        val driver = factory.open(name, StoreKey(Random.Default.nextBytes(StoreKey.SIZE)), SpikeSchema)
        try {
            driver.insertNote(1, "Encrypted database and attachment")
            val plaintext = ByteArray(96) { it.toByte() }
            val key = Random.Default.nextBytes(StoreKey.SIZE)
            val associatedData = "a".repeat(64).encodeToByteArray()
            val ciphertext = SymmetricCrypto.encrypt(plaintext, key, associatedData)
            assertContentEquals(plaintext, SymmetricCrypto.decrypt(ciphertext, key, associatedData))
        } finally {
            driver.close()
            factory.delete(name)
        }
    }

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
