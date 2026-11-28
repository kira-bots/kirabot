package dev.kira.core.database

import dev.kira.core.common.SecureRandomSource
import dev.kira.core.secrets.SecretRef
import dev.kira.core.secrets.SecretStore
import dev.kira.core.secrets.SecretStoreException
import kotlin.random.Random

sealed interface StoreKeyResult {
    /** [created] is true on first run, when a new key was generated and saved. */
    class Ready(val key: StoreKey, val created: Boolean) : StoreKeyResult

    /**
     * The store file exists but its key is gone (for example the keystore was wiped or invalidated). The
     * data cannot be decrypted; the app offers restore from backup or a reset, and never silently creates a
     * new empty store over the old file.
     */
    data object Lost : StoreKeyResult
}

/**
 * Obtains the 256-bit store key (architecture §5.2). The key is generated once with the platform CSPRNG
 * and kept only in the platform [SecretStore], which wraps it with a hardware-backed key where available.
 */
class StoreKeyProvider(
    private val secrets: SecretStore,
    private val random: Random = SecureRandomSource.random,
) : StoreKeySource {
    override suspend fun obtain(storeFileExists: Boolean): StoreKeyResult {
        val existing = secrets.get(SecretRef.STORE_KEY)
        if (existing != null) {
            try {
                if (existing.size != StoreKey.SIZE) {
                    throw SecretStoreException(SecretStoreException.Kind.CORRUPTED, "store key has the wrong length")
                }
                return StoreKeyResult.Ready(StoreKey(existing), created = false)
            } finally {
                existing.fill(0)
            }
        }
        if (storeFileExists) return StoreKeyResult.Lost

        val fresh = random.nextBytes(StoreKey.SIZE)
        try {
            secrets.put(SecretRef.STORE_KEY, fresh)
            // Read back before the key is used to create a store: a key that did not persist would make the
            // new store unreadable after the next restart.
            val readBack = secrets.get(SecretRef.STORE_KEY)
                ?: throw SecretStoreException(SecretStoreException.Kind.PLATFORM, "store key did not persist")
            val same = readBack.contentEquals(fresh)
            readBack.fill(0)
            if (!same) throw SecretStoreException(SecretStoreException.Kind.CORRUPTED, "store key read-back mismatch")
            return StoreKeyResult.Ready(StoreKey(fresh), created = true)
        } finally {
            fresh.fill(0)
        }
    }
}
