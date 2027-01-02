package dev.kira.app

import dev.kira.app.di.KiraRuntime
import dev.kira.app.di.PlatformServices
import dev.kira.core.database.StoreSession
import dev.kira.core.logging.KiraLog
import dev.kira.core.logging.LogLevel
import dev.kira.core.logging.LogRingBuffer
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.domain.backup.BackupService
import dev.kira.domain.backup.DiagnosticsService
import dev.kira.domain.backup.RestoreReport
import dev.kira.ui.kit.files.FileSaveOutcome
import dev.kira.ui.kit.files.FileSaver
import dev.kira.ui.settings.BackupFailure
import dev.kira.ui.settings.MIN_BACKUP_PASSPHRASE
import dev.kira.ui.settings.SettingsStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile

/**
 * Coordinates encrypted backup export/restore, file-based backup transfer, key-loss store recovery,
 * and redacted diagnostics bundle export.
 */
internal class BackupCoordinator(
    private val controller: KiraAppController,
) {
    @Volatile
    private var cachedBackupAvailable: Boolean? = null

    internal fun hasBackupCached(rt: KiraRuntime): Boolean =
        cachedBackupAvailable ?: rt.backupVault.hasBackup().also { cachedBackupAvailable = it }

    /** Opens the restore sheet for a store whose key is lost (#128). */
    fun openStoreRecovery() {
        if (controller.runtime != null || controller._ui.value.storeIssue != StoreIssue.KEY_LOST) return
        val available = runCatchingCancellable { controller.koin.get<PlatformServices>().blobs.exists(LocalBackupVault.PATH) }.getOrDefault(false)
        controller._ui.update { it.copy(storeRecovery = it.storeRecovery ?: StoreRecoveryUi(backupAvailable = available)) }
    }

    fun dismissStoreRecovery() {
        controller._ui.update { s -> if (s.storeRecovery?.busy == true) s else s.copy(storeRecovery = null) }
    }

    /**
     * Restores a backup when the store's key is lost (#128): this device's archive, or a file from [open]. The archive
     * is checked with [passphrase] first, without any store, so a wrong passphrase, a damaged file or a cancelled
     * picker changes nothing. Only then is the unreadable store set aside (kept beside the new one, never deleted),
     * a new encrypted store created, and the backup restored into it.
     */
    fun recoverFromBackup(
        passphrase: String,
        open: (suspend () -> FilePickResult)? = null,
        maxBytes: Int = MAX_BACKUP_FILE_BYTES,
    ): Job? {
        val sheet = controller._ui.value.storeRecovery ?: return null
        if (sheet.busy || controller.runtime != null || controller._ui.value.storeIssue != StoreIssue.KEY_LOST) return null
        controller._ui.update { it.copy(storeRecovery = sheet.copy(busy = true, status = null)) }
        return controller.scope.launch {
            var status: SettingsStatus? = null
            try {
                status = controller.startMutex.withLock { recoverFromBackupLocked(passphrase, open, maxBytes) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                KiraLog.e("Backup", "recoverFromBackup failed: ${t::class.simpleName}: ${t.message}")
                status = SettingsStatus.BackupFailed(BackupFailure.FAILED)
            } finally {
                controller._ui.update { s ->
                    if (controller.runtime != null && status is SettingsStatus.BackupRestored) {
                        s.copy(storeRecovery = null, settings = s.settings.copy(status = status))
                    } else {
                        s.copy(storeRecovery = s.storeRecovery?.copy(busy = false, status = status))
                    }
                }
            }
        }
    }

    private suspend fun recoverFromBackupLocked(
        passphrase: String,
        open: (suspend () -> FilePickResult)?,
        maxBytes: Int,
    ): SettingsStatus? {
        if (controller.runtime != null) return null
        val platform = controller.koin.get<PlatformServices>()
        val bytes = if (open == null) {
            withContext(Dispatchers.Default) { platform.blobs.read(LocalBackupVault.PATH) }
                ?: return SettingsStatus.BackupFailed(BackupFailure.NO_BACKUP)
        } else {
            when (val picked = open()) {
                FilePickResult.Cancelled -> return null
                FilePickResult.Unreadable, FilePickResult.PermissionDenied, FilePickResult.Unavailable ->
                    return SettingsStatus.BackupFailed(BackupFailure.UNREADABLE_FILE)
                is FilePickResult.Picked -> {
                    if (picked.file.bytes.size > maxBytes) return SettingsStatus.BackupFailed(BackupFailure.FILE_TOO_LARGE)
                    picked.file.bytes
                }
                is FilePickResult.PickedMany -> {
                    val first = picked.files.firstOrNull() ?: return null
                    if (first.bytes.size > maxBytes) return SettingsStatus.BackupFailed(BackupFailure.FILE_TOO_LARGE)
                    first.bytes
                }
            }
        }
        val verified = withContext(Dispatchers.Default) { BackupService(platform.clock).verifyEncrypted(bytes, passphrase) }
        if (verified is Outcome.Failure) return SettingsStatus.BackupFailed(backupFailure(verified.error, passphrase))
        val logs = controller.koin.getOrNull<LogRingBuffer>()
        // The archive opens. From here the store is set aside and replaced, so leaving midway is not allowed.
        return withContext(NonCancellable) {
            val next = controller.koin.get<StoreSession>().startOverAfterKeyLoss()
            logs?.log(LogLevel.WARN, "store", "key loss recovery: ${StoreIssue.diagnostic(next)}")
            val rt = controller.startLocked(seedPopulated = false)
                ?: return@withContext SettingsStatus.BackupFailed(BackupFailure.FAILED)
            restoredStatus(rt, rt.backupVault.restoreFrom(bytes, passphrase), passphrase)
        }
    }

    fun exportDiagnosticsSummary() {
        val rt = controller.runtime ?: return
        val hasDiskLogs = KiraLog.diskLogBytes() > 0L
        if (!hasDiskLogs) {
            when (val res = rt.diagnosticsService.exportRedactedBundle()) {
                is Outcome.Success -> {
                    val bundle = res.value
                    val text = buildString {
                        appendLine("=== KIRA DIAGNOSTICS MANIFEST ===")
                        appendLine(bundle.manifestJson)
                        appendLine()
                        appendLine("=== REDACTED LOGS ===")
                        appendLine(bundle.redactedLogs.ifBlank { "(none)" })
                        appendLine()
                        appendLine("=== RECENT EGRESS CSV ===")
                        append(bundle.recentEgressCsv)
                    }
                    runCatchingCancellable {
                        val bytes = text.encodeToByteArray()
                        val blobs = controller.koin.get<PlatformServices>().blobs
                        blobs.writeAtomic("diagnostics/kira-debug-logs.jsonl", bytes)
                        blobs.writeAtomic("diagnostics/latest-diagnostics.txt", bytes)
                    }
                    controller._ui.update {
                        it.copy(
                            settings = it.settings.copy(
                                status = SettingsStatus.DiagnosticsReady(bundle.characters),
                                diagnosticsBundleText = text.take(DiagnosticsService.DEFAULT_PREVIEW_CHARS),
                                debugDiskBytes = KiraLog.diskLogBytes(),
                            ),
                        )
                    }
                }
                is Outcome.Failure -> {
                    controller._ui.update { it.copy(settings = it.settings.copy(status = SettingsStatus.DiagnosticsFailed)) }
                }
            }
            return
        }
        controller.scope.launch(Dispatchers.Default) {
            val daemonLines = buildList {
                if (rt.daemonClient.supported) {
                    val daemons = runCatchingCancellable {
                        withContext(Dispatchers.Default) {
                            rt.store.daemons.list().filter { it.enabled != 0L }
                        }
                    }.getOrDefault(emptyList())
                    for (daemon in daemons) {
                        val res = runCatchingCancellable {
                            rt.daemonClient.callRpc(
                                daemon.id,
                                "diagnostics.export",
                                kotlinx.serialization.json.buildJsonObject {
                                    put("limit", kotlinx.serialization.json.JsonPrimitive(200))
                                },
                            )
                        }.getOrNull()
                        if (res is Outcome.Success) {
                            val recs = res.value["records"] as? kotlinx.serialization.json.JsonArray
                            recs?.forEach { el -> add(el.toString()) }
                        }
                    }
                }
            }
            val fullBuffer = StringBuilder(65_536)
            when (
                val res = rt.diagnosticsService.exportFullDebugLogs(
                    maxPreviewChars = DiagnosticsService.DEFAULT_PREVIEW_CHARS,
                    daemonForensicLines = daemonLines,
                ) { chunk ->
                    fullBuffer.append(chunk)
                }
            ) {
                is Outcome.Success -> {
                    val summary = res.value
                    val fullBytes = fullBuffer.toString().encodeToByteArray()
                    runCatchingCancellable {
                        val blobs = controller.koin.get<PlatformServices>().blobs
                        blobs.writeAtomic("diagnostics/kira-debug-logs.jsonl", fullBytes)
                        blobs.writeAtomic("diagnostics/latest-diagnostics.txt", fullBytes)
                    }
                    controller._ui.update {
                        it.copy(
                            settings = it.settings.copy(
                                status = SettingsStatus.DiagnosticsReady(summary.totalBytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()),
                                diagnosticsBundleText = summary.previewText,
                                debugDiskBytes = KiraLog.diskLogBytes(),
                            ),
                        )
                    }
                }
                is Outcome.Failure -> {
                    controller._ui.update { it.copy(settings = it.settings.copy(status = SettingsStatus.DiagnosticsFailed)) }
                }
            }
        }
    }

    /** Saves or shares the latest redacted diagnostics report (full JSONL file when present) via the host OS share/save sheet. */
    fun saveDiagnosticsToFile(saver: FileSaver) {
        val preview = controller._ui.value.settings.diagnosticsBundleText
        controller.scope.launch {
            val bytes = withContext(Dispatchers.Default) {
                runCatchingCancellable { controller.koin.get<PlatformServices>().blobs.read("diagnostics/kira-debug-logs.jsonl") }.getOrNull()
                    ?: preview?.encodeToByteArray()
            } ?: return@launch
            saver.save("kira-debug-logs.jsonl", "application/x-ndjson", bytes)
        }
    }

    /** Encrypts the store with [passphrase] and keeps the archive on this device (AT-BACKUP-01). */
    fun exportEncryptedBackup(passphrase: String) {
        val rt = controller.runtime ?: return
        runBackupOperation(rt) {
            when (val out = rt.backupVault.export(passphrase)) {
                is Outcome.Success -> SettingsStatus.BackupExported(
                    chats = out.value.chats,
                    memories = out.value.memories,
                    notes = out.value.notes,
                    kilobytes = (out.value.bytes + 1023) / 1024,
                )
                is Outcome.Failure -> SettingsStatus.BackupFailed(
                    if (out.error.isTooLarge()) BackupFailure.ARCHIVE_TOO_LARGE else backupFailure(out.error, passphrase),
                )
            }
        }
    }

    /**
     * Restores the device's backup. A wrong passphrase or damaged archive fails before any write, so the store is
     * unchanged and the reason is shown, never a success (#37).
     */
    fun restoreEncryptedBackup(passphrase: String) {
        val rt = controller.runtime ?: return
        runBackupOperation(rt) { restoredStatus(rt, rt.backupVault.restore(passphrase), passphrase) }
    }

    /**
     * Copies the device's encrypted backup to a file the user picks. The archive stays encrypted with the passphrase
     * it was made with; a cancelled dialog changes nothing and shows nothing.
     */
    fun saveBackupToFile(saver: FileSaver) {
        val rt = controller.runtime ?: return
        runBackupOperation(rt) {
            when (val archive = rt.backupVault.archive()) {
                is Outcome.Failure -> SettingsStatus.BackupFailed(backupFailure(archive.error, ""))
                is Outcome.Success -> {
                    val outcome = try {
                        saver.save(BACKUP_FILE_NAME, BACKUP_MIME_TYPE, archive.value)
                    } catch (c: CancellationException) {
                        throw c
                    } catch (t: Throwable) {
                        KiraLog.e("Backup", "saveBackupToFile failed: ${t::class.simpleName}: ${t.message}")
                        FileSaveOutcome.FAILED
                    }
                    when (outcome) {
                        FileSaveOutcome.SAVED -> SettingsStatus.BackupSavedToFile
                        FileSaveOutcome.FAILED -> SettingsStatus.BackupFileSaveFailed
                        FileSaveOutcome.CANCELLED -> null
                    }
                }
            }
        }
    }

    /**
     * Restores a backup file the user picks, for example one saved on another device. Like [restoreEncryptedBackup],
     * a wrong passphrase or a damaged file fails before any write.
     */
    fun restoreBackupFromFile(passphrase: String, open: suspend () -> FilePickResult, maxBytes: Int = MAX_BACKUP_FILE_BYTES) {
        val rt = controller.runtime ?: return
        runBackupOperation(rt) {
            when (val picked = open()) {
                FilePickResult.Cancelled -> null
                FilePickResult.Unreadable, FilePickResult.PermissionDenied, FilePickResult.Unavailable ->
                    SettingsStatus.BackupFailed(BackupFailure.UNREADABLE_FILE)
                is FilePickResult.Picked -> if (picked.file.bytes.size > maxBytes) {
                    SettingsStatus.BackupFailed(BackupFailure.FILE_TOO_LARGE)
                } else {
                    restoredStatus(rt, rt.backupVault.restoreFrom(picked.file.bytes, passphrase), passphrase)
                }
                is FilePickResult.PickedMany -> {
                    val first = picked.files.firstOrNull()
                    if (first == null) {
                        null
                    } else if (first.bytes.size > maxBytes) {
                        SettingsStatus.BackupFailed(BackupFailure.FILE_TOO_LARGE)
                    } else {
                        restoredStatus(rt, rt.backupVault.restoreFrom(first.bytes, passphrase), passphrase)
                    }
                }
            }
        }
    }

    private suspend fun restoredStatus(rt: KiraRuntime, out: Outcome<RestoreReport>, passphrase: String): SettingsStatus {
        val status = when (out) {
            is Outcome.Success -> SettingsStatus.BackupRestored(
                chats = out.value.chatsRestored,
                memories = out.value.memoriesRestored,
                notes = out.value.notesRestored,
                quarantined = out.value.mcpServersQuarantined + out.value.t3MachinesQuarantined,
            )
            is Outcome.Failure -> SettingsStatus.BackupFailed(backupFailure(out.error, passphrase))
        }
        if (status is SettingsStatus.BackupRestored) {
            rt.syncAllDestinations()
            controller.refreshAll()
        }
        return status
    }

    /** Runs one backup action at a time. A null status (a cancelled dialog) leaves no result line. */
    private fun runBackupOperation(rt: KiraRuntime, operation: suspend () -> SettingsStatus?) {
        if (controller._ui.value.settings.backupBusy) return
        controller._ui.update { it.copy(settings = it.settings.copy(backupBusy = true, status = null)) }
        controller.scope.launch {
            try {
                val status = operation()
                val hasBackup = rt.backupVault.hasBackup()
                cachedBackupAvailable = hasBackup
                controller._ui.update {
                    it.copy(settings = it.settings.copy(status = status, backupAvailable = hasBackup, backupBusy = false))
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                KiraLog.e("Backup", "Backup operation failed: ${t::class.simpleName}: ${t.message}")
                val hasBackup = runCatchingCancellable { rt.backupVault.hasBackup() }.getOrDefault(cachedBackupAvailable ?: false)
                cachedBackupAvailable = hasBackup
                controller._ui.update {
                    it.copy(
                        settings = it.settings.copy(
                            status = SettingsStatus.BackupFailed(BackupFailure.FAILED),
                            backupAvailable = hasBackup,
                            backupBusy = false,
                        ),
                    )
                }
            } finally {
                if (controller._ui.value.settings.backupBusy) {
                    controller._ui.update { it.copy(settings = it.settings.copy(backupBusy = false)) }
                }
            }
        }
    }

    private fun KiraError.isTooLarge() = this is KiraError.Storage && detail == LocalBackupVault.TOO_LARGE

    private fun backupFailure(error: KiraError, passphrase: String): BackupFailure = when {
        error is KiraError.Storage && error.detail == LocalBackupVault.NO_BACKUP -> BackupFailure.NO_BACKUP
        error.isTooLarge() -> BackupFailure.FILE_TOO_LARGE
        error is KiraError.InvalidRequest && passphrase.length < MIN_BACKUP_PASSPHRASE -> BackupFailure.SHORT_PASSPHRASE
        error is KiraError.Auth -> BackupFailure.WRONG_PASSPHRASE
        else -> BackupFailure.FAILED
    }
}
