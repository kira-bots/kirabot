package dev.kira.core.database

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Until SQLCipher (or SQLite3MC) replaces the system SQLite in the iOS link, `PRAGMA cipher_version` is
 * empty and the store must refuse to open. When the cipher is linked, this test is replaced by the full
 * [EncryptedStoreContract] (T-R1-DATA-01 iOS follow-up).
 */
class NativeFailClosedTest {
    @Test fun refusesToOpenWithoutACipher() {
        val factory = NativeEncryptedDriverFactory()
        val name = "fail-closed-${Random.nextLong().toULong()}.db"
        try {
            val e = assertFailsWith<StoreOpenException> {
                factory.open(name, StoreKey(Random.nextBytes(StoreKey.SIZE)), SpikeSchema)
            }
            assertTrue("cipher unavailable" in (e.error.detail ?: ""), e.error.detail)
        } finally {
            factory.delete(name)
        }
    }
}
