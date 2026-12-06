package dev.kira.app

import dev.kira.core.database.BlobStorage
import dev.kira.core.database.KiraStore
import dev.kira.core.database.storeDispatcher
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.domain.backup.BackupService
import dev.kira.domain.backup.RestoreReport
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/**
 * The encrypted backup the Settings screen makes and restores (T-R1-DATA-04, AT-BACKUP-01).
 *
 * [BackupService] encrypts with the user's passphrase (Argon2id and XChaCha20-Poly1305). The archive is kept in
 * the app's private blob storage at [PATH]. A wrong passphrase or a damaged archive fails with
 * [KiraError.Auth] before anything is written, so a failed restore never changes the store.
 */
/** The name Kira suggests when the user saves the backup to a file. */
const val BACKUP_FILE_NAME: String = "kira-backup.kirabackup"
const val BACKUP_MIME_TYPE: String = "application/octet-stream"

/**
 * The one size contract for backups (Issue #132): export refuses to make an archive larger than this, and a backup
 * file larger than this is refused before it is read into memory for a restore. So every export restores.
 */
const val MAX_BACKUP_FILE_BYTES: Int = 512 * 1024 * 1024

class LocalBackupVault(
    private val blobs: BlobStorage,
    private val service: BackupService,
    private val store: KiraStore,
    /** [MAX_BACKUP_FILE_BYTES] in the app; tests inject a small limit to reach the boundary. */
    val maxArchiveBytes: Int = MAX_BACKUP_FILE_BYTES,
) {
    data class Exported(val bytes: Int, val chats: Int, val memories: Int, val notes: Int)
    private val operation = Mutex()

    fun hasBackup(): Boolean = runCatching { blobs.exists(PATH) }.getOrDefault(false)

    suspend fun export(passphrase: String): Outcome<Exported> = runOperation {
        when (val out = service.exportEncryptedWithSummary(store, passphrase)) {
            is Outcome.Success -> {
                val archive = out.value
                // Refused before the write, so the previous archive stays as it was.
                if (archive.bytes.size > maxArchiveBytes) return@runOperation Outcome.Failure(KiraError.Storage(TOO_LARGE))
                blobs.writeAtomic(PATH, archive.bytes)
                Outcome.Success(Exported(archive.bytes.size, archive.chats, archive.memories, archive.notes))
            }
            is Outcome.Failure -> out
        }
    }

    suspend fun restore(passphrase: String): Outcome<RestoreReport> = runOperation {
        val bytes = blobs.read(PATH) ?: return@runOperation Outcome.Failure(KiraError.Storage(NO_BACKUP))
        service.restoreEncrypted(store, bytes, passphrase)
    }

    /** The device's encrypted archive as it is stored, to save to a file the user picks. */
    suspend fun archive(): Outcome<ByteArray> = runOperation {
        blobs.read(PATH)?.let { Outcome.Success(it) } ?: Outcome.Failure(KiraError.Storage(NO_BACKUP))
    }

    /**
     * Restores an archive the user picked from a file, for example one made on another device. It goes through the
     * same decryption and checks as [restore], so a wrong passphrase or a damaged file changes nothing.
     */
    suspend fun restoreFrom(bytes: ByteArray, passphrase: String): Outcome<RestoreReport> = runOperation {
        if (bytes.size > maxArchiveBytes) return@runOperation Outcome.Failure(KiraError.Storage(TOO_LARGE))
        service.restoreEncrypted(store, bytes, passphrase)
    }

    private suspend fun <T> runOperation(block: suspend () -> Outcome<T>): Outcome<T> = withContext(storeDispatcher) {
        operation.withLock {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Outcome.Failure(KiraError.Storage(e::class.simpleName))
            }
        }
    }

    companion object {
        const val PATH: String = "backups/latest.kirabackup"

        /** Detail of the failure [restore] returns when no backup exists. */
        const val NO_BACKUP: String = "no_backup"

        /** Detail of the failure [export] and [restoreFrom] return for an archive over [maxArchiveBytes]. */
        const val TOO_LARGE: String = "too_large"
    }
}
