package dev.kira.core.secrets

/** Whether the device can prove the user is present (T-R1-SEC-02, AT-SEC-18). */
enum class UserAuthAvailability {
    /** A biometric or the device credential (PIN, pattern, password, passcode) can be asked for. */
    AVAILABLE,

    /** The platform supports it, but the device has no screen lock set up. */
    NO_DEVICE_CREDENTIAL,

    /** This platform build has no user-authentication prompt. App lock is not offered. */
    UNSUPPORTED,
}

/** The outcome of a step that needs the user to authenticate. */
sealed interface UserAuthResult<out T> {
    data class Success<T>(val value: T) : UserAuthResult<T>

    /** The user dismissed the prompt. Nothing changed. */
    data object Cancelled : UserAuthResult<Nothing>

    /** The prompt could not be shown, or the user could not be verified (for example locked out). */
    data class Failed(val reason: String) : UserAuthResult<Nothing>

    /**
     * The platform permanently invalidated the protecting key, for example because the device's screen lock was
     * removed. What was sealed can never be read again.
     */
    data object Invalidated : UserAuthResult<Nothing>
}

/** Carries a result that is not a success over to a step with another value type. A success cannot be retyped. */
fun <T> UserAuthResult<*>.notSuccess(): UserAuthResult<T> = when (this) {
    is UserAuthResult.Success -> error("a successful result carries a value of its own type")
    UserAuthResult.Cancelled -> UserAuthResult.Cancelled
    is UserAuthResult.Failed -> this
    UserAuthResult.Invalidated -> UserAuthResult.Invalidated
}

/**
 * Keeps small secrets that can be read only after the user authenticates with a biometric or the device
 * credential (T-R1-SEC-02, AT-SEC-18). With app lock on, the store key lives only here, so the encrypted store
 * cannot be opened without the user.
 *
 * - Android: an AES-GCM Keystore key created with `setUserAuthenticationRequired`, unlocked by `BiometricPrompt`
 *   with the device-credential fallback.
 * - iOS: a Keychain item with `SecAccessControl` user presence, read with an authenticated `LAContext`.
 *
 * [Unsupported] is the honest default for platforms without a prompt: it never claims the user authenticated.
 */
interface UserPresenceVault {
    suspend fun availability(): UserAuthAvailability

    /** Shows the system prompt. Succeeds only when the user authenticated. */
    suspend fun authenticate(reason: String): UserAuthResult<Unit>

    /** Stores [value] under [ref] so that reading it needs user authentication. May prompt. */
    suspend fun seal(ref: SecretRef, value: ByteArray, reason: String): UserAuthResult<Unit>

    /** Reads [ref] after the user authenticates. Returns `Success(null)` when nothing is stored. */
    suspend fun unseal(ref: SecretRef, reason: String): UserAuthResult<ByteArray?>

    /** True when [ref] is stored, without prompting. */
    suspend fun contains(ref: SecretRef): Boolean

    suspend fun delete(ref: SecretRef)

    /** A platform with no user-authentication prompt. Everything that would need one fails. */
    object Unsupported : UserPresenceVault {
        private const val REASON = "user authentication is not available on this platform"

        override suspend fun availability() = UserAuthAvailability.UNSUPPORTED
        override suspend fun authenticate(reason: String) = UserAuthResult.Failed(REASON)
        override suspend fun seal(ref: SecretRef, value: ByteArray, reason: String) = UserAuthResult.Failed(REASON)
        override suspend fun unseal(ref: SecretRef, reason: String) = UserAuthResult.Failed(REASON)
        override suspend fun contains(ref: SecretRef) = false
        override suspend fun delete(ref: SecretRef) = Unit
    }
}
