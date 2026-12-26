package dev.kira.core.testing

import dev.kira.security.secrets.SecretRef
import dev.kira.security.secrets.SecretStore
import dev.kira.security.secrets.SecretStoreException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Test double for [SecretStore]. [failWith] makes every call fail, to exercise error paths. */
class InMemorySecretStore : SecretStore {
    private val mutex = Mutex()
    private val values = mutableMapOf<String, ByteArray>()
    var failWith: SecretStoreException.Kind? = null

    private fun check() {
        failWith?.let { throw SecretStoreException(it, "injected failure") }
    }

    override suspend fun put(ref: SecretRef, value: ByteArray) = mutex.withLock {
        check()
        values[ref.value] = value.copyOf()
    }

    override suspend fun get(ref: SecretRef): ByteArray? = mutex.withLock {
        check()
        values[ref.value]?.copyOf()
    }

    override suspend fun delete(ref: SecretRef) = mutex.withLock {
        check()
        values.remove(ref.value)
        Unit
    }

    override suspend fun list(prefix: String): List<SecretRef> = mutex.withLock {
        check()
        values.keys.filter { it.startsWith(prefix) }.sorted().map(::SecretRef)
    }
}
