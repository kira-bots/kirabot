package dev.kira.core.database

import dev.kira.core.model.KiraError
import dev.kira.core.secrets.SecretStoreException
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

        class Ready(val data: KiraData, val recovery: RecoveryReport, val created: Boolean) : State

        /** The key is gone: offer restore from backup or an explicit reset. */
        data object KeyLost : State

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

    suspend fun open(): State = mutex.withLock {
        val now = current.value
        if (now is State.Ready) return@withLock now
        current.value = State.Opening
        val next = withContext(dispatcher) { openStore() }
        current.value = next
        next
    }

    /** Closes the store. Collectors of the store's flows must be cancelled first. */
    suspend fun close() = mutex.withLock {
        (current.value as? State.Ready)?.data?.store?.close()
        current.value = State.Closed
    }

    private suspend fun openStore(): State = try {
        when (val result = opener.open()) {
            is StoreOpenResult.Opened ->
                State.Ready(KiraData(result.store, dispatcher), result.recovery, result.created)
            StoreOpenResult.KeyLost -> State.KeyLost
            is StoreOpenResult.NewerSchema -> State.NewerSchema(result.found, result.supported)
            is StoreOpenResult.MigrationFailed -> State.MigrationFailed(result.from, result.to, result.restored)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: StoreOpenException) {
        State.Failed(e.error)
    } catch (e: SecretStoreException) {
        State.Failed(KiraError.Storage("secret store: ${e.kind}"), secretKind = e.kind)
    }
}
