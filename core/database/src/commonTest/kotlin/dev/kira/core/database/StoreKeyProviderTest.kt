package dev.kira.core.database

import dev.kira.security.secrets.SecretRef
import dev.kira.security.secrets.SecretStoreException
import dev.kira.security.secrets.UserAuthAvailability
import dev.kira.security.secrets.UserAuthResult
import dev.kira.security.secrets.UserPresenceVault
import dev.kira.core.testing.FakeUserPresenceVault
import dev.kira.core.testing.InMemorySecretStore
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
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

/** App lock binds the store key to user authentication (T-R1-SEC-02, AT-SEC-18, #56). */
class StoreKeyLockTest {
    private val secrets = InMemorySecretStore()
    private val vault = FakeUserPresenceVault()
    private val provider = StoreKeyProvider(secrets, vault)
    private val lock = StoreKeyLock(secrets, vault)

    private suspend fun createdKey(): ByteArray =
        (provider.obtain(storeFileExists = false) as StoreKeyResult.Ready).key.rawKeyLiteral().encodeToByteArray()

    @Test fun withLockOnTheKeyIsReleasedOnlyAfterTheUserAuthenticates() = runTest {
        val original = createdKey()
        assertIs<UserAuthResult.Success<Unit>>(lock.turnOn("Turn on app lock"))
        assertTrue(lock.isOn())
        assertNull(secrets.get(SecretRef.STORE_KEY), "no plain copy of the store key may remain")

        // A cold start without a prompt gets nothing.
        val before = vault.prompts
        assertEquals(StoreKeyResult.NeedsUserAuth, provider.obtain(storeFileExists = true))
        assertEquals(before, vault.prompts)

        // A cancelled or failed prompt releases nothing.
        vault.nextAnswer = FakeUserPresenceVault.Answer.CANCEL
        assertEquals(StoreKeyResult.AuthFailed(cancelled = true, reason = "cancelled"), provider.obtain(true, "Unlock Kira"))
        vault.nextAnswer = FakeUserPresenceVault.Answer.FAIL
        assertIs<StoreKeyResult.AuthFailed>(provider.obtain(true, "Unlock Kira")).also { assertFalse(it.cancelled) }

        // Authentication releases the same key.
        vault.nextAnswer = FakeUserPresenceVault.Answer.AUTHENTICATE
        val unlocked = assertIs<StoreKeyResult.Ready>(provider.obtain(true, "Unlock Kira"))
        assertEquals(original.decodeToString(), unlocked.key.rawKeyLiteral())
        assertEquals("Unlock Kira", vault.reasons.last())
    }

    @Test fun turningOnNeedsAWorkingPromptAndKeepsThePlainKeyWhenItFails() = runTest {
        createdKey()
        vault.nextAnswer = FakeUserPresenceVault.Answer.CANCEL
        assertEquals(UserAuthResult.Cancelled, lock.turnOn("Turn on app lock"))
        assertFalse(lock.isOn())
        assertNotNull(secrets.get(SecretRef.STORE_KEY))

        vault.nextAnswer = FakeUserPresenceVault.Answer.AUTHENTICATE
        vault.availabilityValue = UserAuthAvailability.NO_DEVICE_CREDENTIAL
        assertIs<UserAuthResult.Failed>(lock.turnOn("Turn on app lock"))
        assertFalse(lock.isOn())
        assertNotNull(secrets.get(SecretRef.STORE_KEY))
    }

    @Test fun unsupportedPlatformsNeverClaimAnAuthentication() = runTest {
        val unsupported = StoreKeyLock(secrets, UserPresenceVault.Unsupported)
        createdKey()
        assertIs<UserAuthResult.Failed>(unsupported.turnOn("Turn on app lock"))
        assertIs<UserAuthResult.Failed>(UserPresenceVault.Unsupported.authenticate("Unlock"))
        assertFalse(unsupported.isOn())
    }

    @Test fun turningOffNeedsTheUserAndRestoresThePlainKey() = runTest {
        val original = createdKey()
        lock.turnOn("on")
        vault.nextAnswer = FakeUserPresenceVault.Answer.CANCEL
        assertEquals(UserAuthResult.Cancelled, lock.turnOff("off"))
        assertTrue(lock.isOn())
        vault.nextAnswer = FakeUserPresenceVault.Answer.AUTHENTICATE
        assertIs<UserAuthResult.Success<Unit>>(lock.turnOff("off"))
        assertFalse(lock.isOn())
        val ready = assertIs<StoreKeyResult.Ready>(provider.obtain(storeFileExists = true))
        assertEquals(original.decodeToString(), ready.key.rawKeyLiteral())
    }

    @Test fun eachSwitchAsksExactlyOnceEvenRightAfterAnUnlock() = runTest {
        // The platform vaults release sealed values for a few seconds after any prompt. Turning the lock off must still
        // ask: otherwise a recent unlock lets it pass silently (seen on the Android emulator, run 46386920664).
        vault.reusesRecentAuthentication = true
        createdKey()
        var before = vault.prompts
        assertIs<UserAuthResult.Success<Unit>>(lock.turnOn("on"))
        assertEquals(before + 1, vault.prompts, "turning on asks once; the read-back check reuses that prompt")

        assertIs<UserAuthResult.Success<Unit>>(lock.authenticate("Unlock Kira"))
        before = vault.prompts
        vault.nextAnswer = FakeUserPresenceVault.Answer.CANCEL
        assertEquals(UserAuthResult.Cancelled, lock.turnOff("off"))
        assertEquals(before + 1, vault.prompts, "turning off asks even right after an unlock")
        assertTrue(lock.isOn())

        vault.nextAnswer = FakeUserPresenceVault.Answer.AUTHENTICATE
        before = vault.prompts
        assertIs<UserAuthResult.Success<Unit>>(lock.turnOff("off"))
        assertEquals(before + 1, vault.prompts)
        assertFalse(lock.isOn())
    }

    @Test fun anInterruptedSwitchResolvesToLockedAndDropsThePlainCopy() = runTest {
        val original = createdKey()
        // Crash between sealing and deleting the plain copy: both exist.
        vault.seal(SecretRef.STORE_KEY_LOCKED, secrets.get(SecretRef.STORE_KEY)!!, "on")
        assertEquals(StoreKeyResult.NeedsUserAuth, provider.obtain(storeFileExists = true))
        val ready = assertIs<StoreKeyResult.Ready>(provider.obtain(true, "Unlock Kira"))
        assertEquals(original.decodeToString(), ready.key.rawKeyLiteral())
        assertNull(secrets.get(SecretRef.STORE_KEY))
    }

    @Test fun aKeyInvalidatedByTheScreenLockReportsTheStoreKeyAsLost() = runTest {
        createdKey()
        lock.turnOn("on")
        vault.nextAnswer = FakeUserPresenceVault.Answer.INVALIDATED
        assertEquals(StoreKeyResult.Lost, provider.obtain(true, "Unlock Kira"))
        // Nothing replaces the sealed key with a fresh one: the old store stays untouched for a restore.
        assertTrue(lock.isOn())
        assertNull(secrets.get(SecretRef.STORE_KEY))
    }
}
