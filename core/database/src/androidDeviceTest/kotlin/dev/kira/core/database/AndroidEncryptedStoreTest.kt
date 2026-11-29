package dev.kira.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class AndroidEncryptedStoreTest : EncryptedStoreContract() {
    private val context: Context = ApplicationProvider.getApplicationContext()

    override val factory: EncryptedDriverFactory = AndroidEncryptedDriverFactory(context)

    override fun fileHeader(name: String): ByteArray = context.getDatabasePath(name).inputStream().use { input ->
        ByteArray(16).also { input.read(it) }
    }

    @Test fun pooledReaderCanOpenDuringAnEncryptedWrite() = runTest {
        val name = "concurrent-${UUID.randomUUID()}.db"
        val keys = storeKeySource { StoreKeyResult.Ready(StoreKey(Random.nextBytes(StoreKey.SIZE)), created = true) }
        val opened = assertIs<StoreOpenResult.Opened>(KiraStoreOpener(factory, keys, "test", name).open())
        val store = opened.store
        val writeStarted = CountDownLatch(1)
        val finishWrite = CountDownLatch(1)
        val writer = Executors.newSingleThreadExecutor()
        try {
            val pendingWrite = writer.submit {
                store.write {
                    store.spaces.create("Work")
                    writeStarted.countDown()
                    check(finishWrite.await(10, SECONDS))
                }
            }
            try {
                assertTrue(writeStarted.await(10, SECONDS))
                assertEquals(listOf(SpaceRepository.PERSONAL_NAME), store.spaces.list().map { it.name })
            } finally {
                finishWrite.countDown()
                pendingWrite.get(10, SECONDS)
            }
            assertEquals(setOf(SpaceRepository.PERSONAL_NAME, "Work"), store.spaces.list().map { it.name }.toSet())
        } finally {
            writer.shutdownNow()
            store.close()
            factory.delete(name)
        }
    }
}
