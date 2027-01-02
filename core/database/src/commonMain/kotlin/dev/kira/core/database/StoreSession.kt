package dev.kira.core.database

import dev.kira.core.model.KiraError
import dev.kira.security.secrets.SecretStoreException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/**
 * Owns the process's one open store (T-R1-CORE-01). The app opens it once at start; screens observe [state]
 * and show the matching recovery screen when it is not [State.Ready]. Opening again after success returns the
 * same store; opening again after a failure retries without resetting anything.
 */
class StoreSession(
    private val opener: KiraStoreOpener,
    private val dispatcher: CoroutineDispatcher = storeDispatcher,
) {
    sealed interface State {
        data object Closed : State

        data object Opening : State

        /** [key] is the store key for deriving attachment keys; see [StoreOpenResult.Opened.key]. */
        class Ready(val data: KiraData, val recovery: RecoveryReport, val created: Boolean, val key: StoreKey) : State

        /** The key is gone: offer restore from backup or an explicit reset. */
        data object KeyLost : State

        /**
         * App lock is on and the store key is sealed until the user authenticates (AT-SEC-18). [failure] holds
         * the last unlock attempt when it did not succeed. Call [unlock].
         */
        data class Locked(val failure: StoreKeyResult.AuthFailed? = null) : State

        /** Written by a newer app version: the user must update. Nothing was changed. */
        data class NewerSchema(val found: Long, val supported: Long) : State

        /** The migration failed; when [restored] the store is back at its previous version. */
        data class MigrationFailed(val from: Long, val to: Long, val restored: Boolean) : State

        /**
         * Opening failed. [secretKind] is set when the platform secret store failed (for example a keychain that is
         * locked before first unlock reports [SecretStoreException.Kind.UNAVAILABLE]); such a failure leaves the
         * store and its key untouched, so [open] can simply be called again (Issue #37).
         */
        data class Failed(val error: KiraError, val secretKind: SecretStoreException.Kind? = null) : State
    }

    private val mutex = Mutex()
    private val current = MutableStateFlow<State>(State.Closed)
    val state: StateFlow<State> = current.asStateFlow()

    suspend fun open(): State = openWith(unlockReason = null)

    /** Opens a locked store after showing the platform prompt with [reason]. */
    suspend fun unlock(reason: String): State = openWith(unlockReason = reason)

    private suspend fun openWith(unlockReason: String?): State = mutex.withLock {
        val now = current.value
        if (now is State.Ready) return@withLock now
        current.value = State.Opening
        // The prompt runs on the caller's dispatcher (platform prompts need the main thread); file work does not.
        val next = try {
            openStore(unlockReason)
        } catch (e: CancellationException) {
            // Issue #118: a cancelled open leaves the session as it found it, so the next open can run.
            current.value = now
            throw e
        } catch (t: Throwable) {
            current.value = State.Failed(KiraError.Storage("open: ${t::class.simpleName}"))
            if (t is Error) throw t
            return@withLock current.value
        }
        current.value = next
        next
    }

    /**
     * After the key is lost (#128): sets the unreadable store aside, forgets the useless key and opens a new, empty
     * store, which a backup is then restored into. Refused unless the store is in [State.KeyLost] (or its key was
     * invalidated), so a readable store is never set aside. Returns the new state; the old files stay beside it.
     */
    suspend fun startOverAfterKeyLoss(): State = mutex.withLock {
        val now = current.value
        val lost = now is State.KeyLost ||
            (now is State.Failed && now.secretKind == SecretStoreException.Kind.INVALIDATED)
        if (!lost) return@withLock now
        current.value = State.Opening
        val next = try {
            opener.setAsideUnreadable(dispatcher)
            openStore(unlockReason = null)
        } catch (e: CancellationException) {
            current.value = now
            throw e
        } catch (e: Exception) {
            State.Failed(KiraError.Storage("set aside: ${e::class.simpleName}"))
        }
        current.value = next
        next
    }

    /** Closes the store and destroys the in-memory key copy. Collectors of the store's flows must be cancelled first. */
    suspend fun close() = mutex.withLock {
        val ready = current.value as? State.Ready
        current.value = State.Closed
        if (ready != null) {
            try {
                ready.data.store.close()
            } finally {
                ready.key.destroy()
            }
        }
    }

    private suspend fun openStore(unlockReason: String?): State = try {
        when (val result = opener.open(unlockReason, dispatcher)) {
            is StoreOpenResult.Opened ->
                State.Ready(KiraData(result.store, dispatcher), result.recovery, result.created, result.key)
            StoreOpenResult.KeyLost -> State.KeyLost
            is StoreOpenResult.Locked -> State.Locked(result.failure)
            is StoreOpenResult.NewerSchema -> State.NewerSchema(result.found, result.supported)
            is StoreOpenResult.MigrationFailed -> State.MigrationFailed(result.from, result.to, result.restored)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: StoreOpenException) {
        State.Failed(e.error)
    } catch (e: SecretStoreException) {
        State.Failed(KiraError.Storage("secret store: ${e.kind}"), secretKind = e.kind)
    } catch (t: Throwable) {
        if (t is Error) throw t
        State.Failed(KiraError.Storage("open: ${t::class.simpleName}"))
    }
}
