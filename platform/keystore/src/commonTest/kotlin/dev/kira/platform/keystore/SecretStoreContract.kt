package dev.kira.platform.keystore

import dev.kira.core.secrets.SecretRef
import dev.kira.core.secrets.SecretStore
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The behavior every platform [SecretStore] must have. Each run uses its own namespace and cleans up. */
abstract class SecretStoreContract {
    abstract val store: SecretStore

    /** False when this host has no secret service and the run does not require one; the tests then pass vacuously. */
    open val available: Boolean = true

    private val ns = "test-${Random.nextLong().toULong()}"

    private fun ref(name: String) = SecretRef("$ns/$name")

    @AfterTest fun cleanUp() = runTest {
        if (!available) return@runTest
        store.list("$ns/").forEach { store.delete(it) }
    }

    @Test fun putGetReplaceDelete() = runTest {
        if (!available) return@runTest
        val value = Random.nextBytes(48)
        store.put(ref("a"), value)
        assertContentEquals(value, store.get(ref("a")))
        val replaced = "second value with ünïcödé".encodeToByteArray()
        store.put(ref("a"), replaced)
        assertContentEquals(replaced, store.get(ref("a")))
        store.delete(ref("a"))
        assertNull(store.get(ref("a")))
        store.delete(ref("a")) // deleting a missing secret is fine
    }

    @Test fun listsByPrefixOnly() = runTest {
        if (!available) return@runTest
        store.put(ref("provider/one"), byteArrayOf(1))
        store.put(ref("provider/two"), byteArrayOf(2))
        store.put(ref("mcp/three"), byteArrayOf(3))
        assertEquals(
            listOf(ref("provider/one"), ref("provider/two")),
            store.list("$ns/provider/").sortedBy { it.value },
        )
        assertEquals(3, store.list("$ns/").size)
    }

    @Test fun storesBinaryAndEmptyValues() = runTest {
        if (!available) return@runTest
        val binary = ByteArray(256) { it.toByte() }
        store.put(ref("bin"), binary)
        assertContentEquals(binary, store.get(ref("bin")))
        store.put(ref("empty"), ByteArray(0))
        assertContentEquals(ByteArray(0), store.get(ref("empty")))
    }

    @Test fun missingSecretIsNull() = runTest {
        if (!available) return@runTest
        assertNull(store.get(ref("never-written")))
    }
}
