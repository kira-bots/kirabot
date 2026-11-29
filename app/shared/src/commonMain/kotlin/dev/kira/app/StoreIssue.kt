package dev.kira.app

import dev.kira.core.database.StoreSession
import dev.kira.core.secrets.SecretStoreException
import dev.kira.ui.chat.ChatIssue
import dev.kira.ui.designsystem.i18n.KiraStrings
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Why the encrypted store is not open, as the user should understand it (Issue #37). The UI shows the localized
 * text from [message]; internal details go only to the redacted diagnostics log. None of these states changes or
 * deletes stored data, and Retry re-runs the same open.
 */
enum class StoreIssue {
    /** The keychain or keystore can't be used right now, for example before the device's first unlock. */
    UNAVAILABLE,

    /** The store's key is gone or permanently invalidated on this device. */
    KEY_LOST,

    /** A newer Kira version wrote the data. */
    NEWER_VERSION,

    /** The schema upgrade failed. */
    UPGRADE_FAILED,

    /** The stored key exists but is unreadable or malformed. */
    KEY_UNREADABLE,

    /** Any other open failure. */
    FAILED,
    ;

    fun message(strings: KiraStrings): String = when (this) {
        UNAVAILABLE -> strings.storeUnavailable
        KEY_LOST -> strings.storeKeyLost
        NEWER_VERSION -> strings.storeNewerVersion
        UPGRADE_FAILED -> strings.storeUpgradeFailed
        KEY_UNREADABLE -> strings.storeKeyUnreadable
        FAILED -> strings.storeFailed
    }

    /** The chat banner that explains this issue; Retry stays available except when only an update helps. */
    fun chatIssue(): ChatIssue = when (this) {
        UNAVAILABLE -> ChatIssue.STORE_UNAVAILABLE
        KEY_LOST -> ChatIssue.STORE_KEY_MISSING
        NEWER_VERSION -> ChatIssue.STORE_UPDATE_REQUIRED
        UPGRADE_FAILED -> ChatIssue.STORE_MIGRATION_FAILED
        KEY_UNREADABLE -> ChatIssue.STORE_KEY_UNREADABLE
        FAILED -> ChatIssue.STORE_FAILED
    }

    companion object {
        fun from(state: StoreSession.State): StoreIssue? = when (state) {
            is StoreSession.State.Ready -> null
            StoreSession.State.KeyLost -> KEY_LOST
            is StoreSession.State.NewerSchema -> NEWER_VERSION
            is StoreSession.State.MigrationFailed -> UPGRADE_FAILED
            is StoreSession.State.Failed -> when (state.secretKind) {
                SecretStoreException.Kind.UNAVAILABLE -> UNAVAILABLE
                SecretStoreException.Kind.INVALIDATED -> KEY_LOST
                SecretStoreException.Kind.CORRUPTED -> KEY_UNREADABLE
                SecretStoreException.Kind.PLATFORM, null -> FAILED
            }
            StoreSession.State.Closed, StoreSession.State.Opening -> FAILED
        }

        /** Content-free description for the diagnostics log: state names and error kinds, never data or keys. */
        fun diagnostic(state: StoreSession.State): String = when (state) {
            is StoreSession.State.Failed -> "Failed(${state.error::class.simpleName}: ${state.error.detail.orEmpty()})"
            is StoreSession.State.NewerSchema -> "NewerSchema(found=${state.found}, supported=${state.supported})"
            is StoreSession.State.MigrationFailed ->
                "MigrationFailed(from=${state.from}, to=${state.to}, restored=${state.restored})"
            else -> state::class.simpleName.orEmpty()
        }
    }
}

/**
 * Lifecycle signals from the platform hosts (Issue #37): Android `onResume`, iOS did-become-active and
 * protected-data-available, desktop window focus. The app uses them to retry opening the store once the
 * keychain or keystore is reachable again.
 */
object KiraAppEvents {
    private val resumedEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val resumed: SharedFlow<Unit> = resumedEvents.asSharedFlow()

    fun notifyResumed() {
        resumedEvents.tryEmit(Unit)
    }
}
