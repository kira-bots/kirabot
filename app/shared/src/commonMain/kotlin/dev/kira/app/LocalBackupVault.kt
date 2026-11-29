package dev.kira.app

import dev.kira.core.database.BlobStorage
import dev.kira.core.database.KiraStore
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.domain.backup.BackupService
import dev.kira.domain.backup.RestoreReport

/**
 * The encrypted backup the Settings screen makes and restores (T-R1-DATA-04, AT-BACKUP-01).
 *
 * [BackupService] encrypts with the user's passphrase (Argon2id and XChaCha20-Poly1305). The archive is kept in
 * the app's private blob storage at [PATH]. A wrong passphrase or a damaged archive fails with
 * [KiraError.Auth] before anything is written, so a failed restore never changes the store.
 */
class LocalBackupVault(
    private val blobs: BlobStorage,
    private val service: BackupService,
    private val store: KiraStore,
) {
    data class Exported(val bytes: Int, val chats: Int, val memories: Int, val notes: Int)

    fun hasBackup(): Boolean = runCatching { blobs.read(PATH) != null }.getOrDefault(false)

    suspend fun export(passphrase: String): Outcome<Exported> {
        val bytes = when (val out = service.exportEncrypted(store, passphrase)) {
            is Outcome.Success -> out.value
            is Outcome.Failure -> return out
        }
        runCatching { blobs.writeAtomic(PATH, bytes) }
            .onFailure { return Outcome.Failure(KiraError.Storage("backup write failed: ${it::class.simpleName}")) }
        val snap = store.backups.captureSnapshot()
        return Outcome.Success(Exported(bytes.size, snap.chats.size, snap.memories.size, snap.notes.size))
    }

    suspend fun restore(passphrase: String): Outcome<RestoreReport> {
        val bytes = runCatching { blobs.read(PATH) }.getOrNull()
            ?: return Outcome.Failure(KiraError.Storage(NO_BACKUP))
        return service.restoreEncrypted(store, bytes, passphrase)
    }

    companion object {
        const val PATH: String = "backups/latest.kirabackup"

        /** Detail of the failure [restore] returns when no backup exists. */
        const val NO_BACKUP: String = "no_backup"
    }
}
