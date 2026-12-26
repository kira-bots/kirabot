package dev.kira.core.database

import dev.kira.core.common.SecureRandomSource
import dev.kira.security.secrets.SecretRef
import dev.kira.security.secrets.SecretStore
import dev.kira.security.secrets.SecretStoreException
import dev.kira.security.secrets.UserAuthAvailability
import dev.kira.security.secrets.UserAuthResult
import dev.kira.security.secrets.UserPresenceVault
import dev.kira.security.secrets.notSuccess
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

    /** App lock is on: the key is in the [UserPresenceVault] and needs the user (AT-SEC-18). */
    data object NeedsUserAuth : StoreKeyResult

    /** The user did not authenticate. [cancelled] when they dismissed the prompt. The key stays sealed. */
    data class AuthFailed(val cancelled: Boolean, val reason: String) : StoreKeyResult
}

/**
 * Obtains the 256-bit store key (architecture §5.2). The key is generated once with the platform CSPRNG
 * and kept only in the platform [SecretStore], which wraps it with a hardware-backed key where available.
 *
 * With app lock on (T-R1-SEC-02, AT-SEC-18) the key is kept only in the [vault] under
 * [SecretRef.STORE_KEY_LOCKED], so the store cannot be opened until the user authenticates.
 */
class StoreKeyProvider(
    private val secrets: SecretStore,
    private val vault: UserPresenceVault = UserPresenceVault.Unsupported,
    private val random: Random = SecureRandomSource.random,
) : StoreKeySource {
    override suspend fun obtain(storeFileExists: Boolean, unlockReason: String?): StoreKeyResult {
        if (vault.contains(SecretRef.STORE_KEY_LOCKED)) {
            val reason = unlockReason ?: return StoreKeyResult.NeedsUserAuth
            when (val opened = vault.unseal(SecretRef.STORE_KEY_LOCKED, reason)) {
                UserAuthResult.Cancelled -> return StoreKeyResult.AuthFailed(cancelled = true, reason = "cancelled")
                is UserAuthResult.Failed -> return StoreKeyResult.AuthFailed(cancelled = false, reason = opened.reason)
                // The screen lock was removed or reset, so the platform destroyed the key that sealed the store key.
                UserAuthResult.Invalidated -> return StoreKeyResult.Lost
                is UserAuthResult.Success -> {
                    val sealed = opened.value
                    if (sealed != null) {
                        try {
                            checkSize(sealed)
                            // A plain copy next to the sealed one is left by an interrupted switch. Lock stays on,
                            // so the plain copy goes: fail closed, and the user can turn the lock off again.
                            secrets.delete(SecretRef.STORE_KEY)
                            return StoreKeyResult.Ready(StoreKey(sealed), created = false)
                        } finally {
                            sealed.fill(0)
                        }
                    }
                }
            }
        }
        val existing = secrets.get(SecretRef.STORE_KEY)
        if (existing != null) {
            try {
                checkSize(existing)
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

    override suspend fun discardLostKey() {
        // A sealed key whose device credential was reset can never be unsealed again; a plain key that no longer
        // opens the store is equally useless. Both go, so a new key is created for the new store.
        vault.delete(SecretRef.STORE_KEY_LOCKED)
        secrets.delete(SecretRef.STORE_KEY)
    }

    private fun checkSize(key: ByteArray) {
        if (key.size != StoreKey.SIZE) {
            throw SecretStoreException(SecretStoreException.Kind.CORRUPTED, "store key has the wrong length")
        }
    }
}

/**
 * Turns app lock on and off by moving the store key between the plain [SecretStore] and the [UserPresenceVault]
 * (T-R1-SEC-02, AT-SEC-18). Each switch writes the new copy and checks it before removing the old one, so an
 * interruption never loses the key; [StoreKeyProvider] resolves a leftover pair in favour of the lock.
 */
class StoreKeyLock(
    private val secrets: SecretStore,
    private val vault: UserPresenceVault,
) {
    suspend fun availability(): UserAuthAvailability = vault.availability()

    suspend fun isOn(): Boolean = vault.contains(SecretRef.STORE_KEY_LOCKED)

    /** Asks the user to authenticate, then seals the store key. The store must already be open. */
    suspend fun turnOn(reason: String): UserAuthResult<Unit> {
        if (isOn()) return UserAuthResult.Success(Unit)
        if (vault.availability() != UserAuthAvailability.AVAILABLE) return UserAuthResult.Failed("no device credential")
        val auth = vault.authenticate(reason)
        if (auth !is UserAuthResult.Success) return auth
        val plain = secrets.get(SecretRef.STORE_KEY) ?: return UserAuthResult.Failed("the store key is not available")
        try {
            val sealed = vault.seal(SecretRef.STORE_KEY_LOCKED, plain, reason)
            if (sealed !is UserAuthResult.Success) return sealed
            val check = vault.unseal(SecretRef.STORE_KEY_LOCKED, reason)
            val same = (check as? UserAuthResult.Success)?.value?.let { readBack ->
                readBack.contentEquals(plain).also { readBack.fill(0) }
            } == true
            if (!same) {
                vault.delete(SecretRef.STORE_KEY_LOCKED)
                return (check as? UserAuthResult.Failed) ?: UserAuthResult.Failed("the sealed key could not be read back")
            }
            secrets.delete(SecretRef.STORE_KEY)
            return UserAuthResult.Success(Unit)
        } finally {
            plain.fill(0)
        }
    }

    /**
     * Asks the user to authenticate, then moves the store key back to the plain secret store. Turning the lock off
     * always asks, even right after an unlock: the platform's short re-use window would otherwise let the sealed read
     * pass silently, and whether the user is asked would depend on timing.
     */
    suspend fun turnOff(reason: String): UserAuthResult<Unit> {
        if (!isOn()) return UserAuthResult.Success(Unit)
        val auth = vault.authenticate(reason)
        if (auth !is UserAuthResult.Success) return auth
        val opened = vault.unseal(SecretRef.STORE_KEY_LOCKED, reason)
        if (opened !is UserAuthResult.Success) return opened.notSuccess()
        val plain = opened.value ?: return UserAuthResult.Failed("the sealed key is missing")
        try {
            secrets.put(SecretRef.STORE_KEY, plain)
            val readBack = secrets.get(SecretRef.STORE_KEY)
            val same = readBack?.contentEquals(plain) == true
            readBack?.fill(0)
            if (!same) return UserAuthResult.Failed("the store key did not persist")
            vault.delete(SecretRef.STORE_KEY_LOCKED)
            return UserAuthResult.Success(Unit)
        } finally {
            plain.fill(0)
        }
    }

    /** Re-locks the open app: the user authenticates again (used after the app was in the background). */
    suspend fun authenticate(reason: String): UserAuthResult<Unit> = vault.authenticate(reason)
}
