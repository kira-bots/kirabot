package dev.kira.core.testing

import dev.kira.core.secrets.SecretRef
import dev.kira.core.secrets.UserAuthAvailability
import dev.kira.core.secrets.UserAuthResult
import dev.kira.core.secrets.UserPresenceVault

/**
 * Test double for [UserPresenceVault]. [nextAnswer] decides what the next prompt returns; [prompts] counts how
 * often the user was asked. Values are released only through a prompt that answered "authenticated".
 */
class FakeUserPresenceVault(
    var availabilityValue: UserAuthAvailability = UserAuthAvailability.AVAILABLE,
) : UserPresenceVault {
    enum class Answer { AUTHENTICATE, CANCEL, FAIL, INVALIDATED }

    private val values = mutableMapOf<String, ByteArray>()
    var nextAnswer: Answer = Answer.AUTHENTICATE
    var prompts: Int = 0
        private set
    val reasons = mutableListOf<String>()

    private fun prompt(reason: String): UserAuthResult<Unit> {
        prompts++
        reasons += reason
        if (availabilityValue != UserAuthAvailability.AVAILABLE) return UserAuthResult.Failed("unavailable")
        return when (nextAnswer) {
            Answer.AUTHENTICATE -> UserAuthResult.Success(Unit)
            Answer.CANCEL -> UserAuthResult.Cancelled
            Answer.FAIL -> UserAuthResult.Failed("not recognized")
            Answer.INVALIDATED -> UserAuthResult.Invalidated
        }
    }

    override suspend fun availability() = availabilityValue

    override suspend fun authenticate(reason: String) = prompt(reason)

    override suspend fun seal(ref: SecretRef, value: ByteArray, reason: String): UserAuthResult<Unit> {
        if (availabilityValue != UserAuthAvailability.AVAILABLE) return UserAuthResult.Failed("unavailable")
        values[ref.value] = value.copyOf()
        return UserAuthResult.Success(Unit)
    }

    override suspend fun unseal(ref: SecretRef, reason: String): UserAuthResult<ByteArray?> =
        when (val auth = prompt(reason)) {
            is UserAuthResult.Success -> UserAuthResult.Success(values[ref.value]?.copyOf())
            UserAuthResult.Cancelled -> UserAuthResult.Cancelled
            is UserAuthResult.Failed -> auth
            UserAuthResult.Invalidated -> UserAuthResult.Invalidated
        }

    override suspend fun contains(ref: SecretRef) = ref.value in values

    override suspend fun delete(ref: SecretRef) {
        values.remove(ref.value)
    }

    /** The raw sealed bytes, for assertions only. */
    fun peek(ref: SecretRef): ByteArray? = values[ref.value]?.copyOf()
}
