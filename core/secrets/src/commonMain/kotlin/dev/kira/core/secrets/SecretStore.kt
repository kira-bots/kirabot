package dev.kira.core.secrets

/**
 * Platform-protected storage for credentials and the store key (T-R1-SEC-01, architecture §5.2 and §13).
 *
 * Implementations: Android Keystore (AES-GCM wrapping key, StrongBox when available), the Apple Keychain
 * (`AfterFirstUnlockThisDeviceOnly`), and on desktop the macOS Keychain, Windows DPAPI or the Linux Secret
 * Service. Values never touch the database, logs or backups unless the user opts in to credential backup.
 *
 * Calls may block on platform services; implementations run them off the caller's thread.
 */
interface SecretStore {
    /** Stores or replaces the value for [ref]. */
    suspend fun put(ref: SecretRef, value: ByteArray)

    /** Returns a copy of the value for [ref], or null when there is none. Callers should zero it after use. */
    suspend fun get(ref: SecretRef): ByteArray?

    /** Removes [ref]. Removing a missing secret is not an error. */
    suspend fun delete(ref: SecretRef)

    /** All stored references under [prefix], for example `provider/`. */
    suspend fun list(prefix: String = ""): List<SecretRef>
}

/**
 * An opaque reference such as `provider/01J…` or `t3/01J…`. Only references are stored in the database
 * (as `secret_ref`), never values.
 */
data class SecretRef(val value: String) {
    init {
        require(value.isNotEmpty() && value.length <= 200) { "secret refs are 1..200 characters" }
        require(value.all { it.isLetterOrDigit() || it in "/-_." }) { "secret refs use letters, digits and / - _ ." }
        require(!value.startsWith("/") && "//" !in value && ".." !in value) { "malformed secret ref" }
    }

    override fun toString(): String = value

    companion object {
        /** The SQLCipher store key. */
        val STORE_KEY = SecretRef("store/key-v1")

        /** The store key while app lock is on, kept only in the [UserPresenceVault] (AT-SEC-18). */
        val STORE_KEY_LOCKED = SecretRef("store/key-v1-locked")

        fun provider(accountId: String) = SecretRef("provider/$accountId")

        fun t3Machine(machineId: String) = SecretRef("t3/$machineId")

        fun mcpServer(serverId: String) = SecretRef("mcp/$serverId")
    }
}

/** Failures of the platform secret service. */
class SecretStoreException(val kind: Kind, message: String, cause: Throwable? = null) : Exception(message, cause) {
    enum class Kind {
        /** No usable secret service (for example no keyring daemon on Linux). */
        UNAVAILABLE,

        /** The wrapping key was invalidated (for example after biometric re-enrollment). Secrets need re-entry. */
        INVALIDATED,

        /** A stored value failed authentication or could not be decoded. */
        CORRUPTED,

        /** Any other platform error, with the platform status in the message. */
        PLATFORM,
    }
}
