package dev.kira.core.database

import dev.kira.core.secrets.SecretRef
import dev.kira.core.secrets.SecretStoreException
import dev.kira.core.testing.InMemorySecretStore
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class StoreKeyProviderTest {
    private val secrets = InMemorySecretStore()
    private val provider = StoreKeyProvider(secrets)

    @Test fun createsOnceThenReturnsTheSameKey() = runTest {
        val first = provider.obtain(storeFileExists = false)
        assertIs<StoreKeyResult.Ready>(first)
        assertTrue(first.created)
        val second = provider.obtain(storeFileExists = true)
        assertIs<StoreKeyResult.Ready>(second)
        assertFalse(second.created)
        assertEquals(first.key.rawKeyLiteral(), second.key.rawKeyLiteral())
        assertEquals(StoreKey.SIZE, secrets.get(SecretRef.STORE_KEY)!!.size)
    }

    @Test fun reportsLostWhenTheStoreExistsWithoutItsKey() = runTest {
        assertEquals(StoreKeyResult.Lost, provider.obtain(storeFileExists = true))
        assertEquals(null, secrets.get(SecretRef.STORE_KEY)) // nothing was created over the old store
    }

    @Test fun rejectsAMalformedStoredKey() = runTest {
        secrets.put(SecretRef.STORE_KEY, ByteArray(7))
        val e = assertFailsWith<SecretStoreException> { provider.obtain(storeFileExists = true) }
        assertEquals(SecretStoreException.Kind.CORRUPTED, e.kind)
    }

    @Test fun surfacesPlatformFailures() = runTest {
        secrets.failWith = SecretStoreException.Kind.INVALIDATED
        val e = assertFailsWith<SecretStoreException> { provider.obtain(storeFileExists = false) }
        assertEquals(SecretStoreException.Kind.INVALIDATED, e.kind)
    }

    @Test fun keyIsRedactedInText() = runTest {
        val ready = provider.obtain(storeFileExists = false) as StoreKeyResult.Ready
        assertEquals("StoreKey(redacted)", ready.key.toString())
    }
}
