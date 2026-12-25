package dev.kira.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraProgress
import dev.kira.ui.designsystem.components.KiraSectionHeader
import dev.kira.ui.designsystem.components.KiraSheet
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.app_lock_cancelled
import dev.kira.ui.designsystem.resources.app_lock_needs_screen_lock
import dev.kira.ui.designsystem.resources.app_lock_not_verified
import dev.kira.ui.designsystem.resources.app_lock_turned_off
import dev.kira.ui.designsystem.resources.app_lock_turned_on
import dev.kira.ui.designsystem.resources.backup_export
import dev.kira.ui.designsystem.resources.backup_passphrase_hint
import dev.kira.ui.designsystem.resources.backup_restore
import dev.kira.ui.designsystem.resources.backup_restore_file
import dev.kira.ui.designsystem.resources.backup_restore_note
import dev.kira.ui.designsystem.resources.backup_save_file
import dev.kira.ui.designsystem.resources.backup_sheet_body
import dev.kira.ui.designsystem.resources.close
import dev.kira.ui.designsystem.resources.settings_backup_exported
import dev.kira.ui.designsystem.resources.settings_backup_failed
import dev.kira.ui.designsystem.resources.settings_backup_file_too_large
import dev.kira.ui.designsystem.resources.settings_backup_none
import dev.kira.ui.designsystem.resources.settings_backup_restored
import dev.kira.ui.designsystem.resources.settings_backup_save_failed
import dev.kira.ui.designsystem.resources.settings_backup_saved_file
import dev.kira.ui.designsystem.resources.settings_backup_short_passphrase
import dev.kira.ui.designsystem.resources.settings_backup_too_large_to_export
import dev.kira.ui.designsystem.resources.settings_backup_unreadable_file
import dev.kira.ui.designsystem.resources.settings_backup_wrong_passphrase
import dev.kira.ui.designsystem.resources.settings_browser_data_clear_failed
import dev.kira.ui.designsystem.resources.settings_browser_data_cleared
import dev.kira.ui.designsystem.resources.settings_diagnostics_failed
import dev.kira.ui.designsystem.resources.settings_diagnostics_ready
import dev.kira.ui.designsystem.resources.store_recovery_body
import dev.kira.ui.designsystem.resources.store_recovery_restore_device
import dev.kira.ui.designsystem.resources.store_recovery_title
import dev.kira.ui.designsystem.theme.Kira
import org.jetbrains.compose.resources.stringResource

/** Backup passphrases shorter than this are refused by the backup service. */
const val MIN_BACKUP_PASSPHRASE: Int = 8

/** Why a backup export or restore did not complete. Each maps to its own localized message. */
enum class BackupFailure { SHORT_PASSPHRASE, WRONG_PASSPHRASE, NO_BACKUP, FAILED, UNREADABLE_FILE, FILE_TOO_LARGE, ARCHIVE_TOO_LARGE }

/** The result line for diagnostics, backup and restore. Failures use the danger tone, never the success one. */
@Composable
internal fun SettingsStatusPill(status: SettingsStatus, modifier: Modifier = Modifier) {
    val (text, tone) = when (status) {
        is SettingsStatus.DiagnosticsReady ->
            stringResource(Res.string.settings_diagnostics_ready, status.characters) to KiraPillTone.SUCCESS
        SettingsStatus.DiagnosticsFailed -> stringResource(Res.string.settings_diagnostics_failed) to KiraPillTone.DANGER
        is SettingsStatus.BackupExported -> stringResource(
            Res.string.settings_backup_exported,
            status.chats,
            status.memories,
            status.notes,
            status.kilobytes,
        ) to KiraPillTone.SUCCESS
        is SettingsStatus.BackupRestored -> stringResource(
            Res.string.settings_backup_restored,
            status.chats,
            status.memories,
            status.notes,
            status.quarantined,
        ) to KiraPillTone.SUCCESS
        is SettingsStatus.BackupFailed -> stringResource(
            when (status.reason) {
                BackupFailure.SHORT_PASSPHRASE -> Res.string.settings_backup_short_passphrase
                BackupFailure.WRONG_PASSPHRASE -> Res.string.settings_backup_wrong_passphrase
                BackupFailure.NO_BACKUP -> Res.string.settings_backup_none
                BackupFailure.FAILED -> Res.string.settings_backup_failed
                BackupFailure.UNREADABLE_FILE -> Res.string.settings_backup_unreadable_file
                BackupFailure.FILE_TOO_LARGE -> Res.string.settings_backup_file_too_large
                BackupFailure.ARCHIVE_TOO_LARGE -> Res.string.settings_backup_too_large_to_export
            },
        ) to KiraPillTone.DANGER
        SettingsStatus.BackupSavedToFile -> stringResource(Res.string.settings_backup_saved_file) to KiraPillTone.SUCCESS
        SettingsStatus.BackupFileSaveFailed -> stringResource(Res.string.settings_backup_save_failed) to KiraPillTone.DANGER
        is SettingsStatus.AppLockChanged ->
            stringResource(if (status.on) Res.string.app_lock_turned_on else Res.string.app_lock_turned_off) to KiraPillTone.SUCCESS
        is SettingsStatus.AppLockUnchanged -> stringResource(
            when (status.reason) {
                AppLockFailure.CANCELLED -> Res.string.app_lock_cancelled
                AppLockFailure.NOT_VERIFIED -> Res.string.app_lock_not_verified
                AppLockFailure.NEEDS_SCREEN_LOCK -> Res.string.app_lock_needs_screen_lock
            },
        ) to KiraPillTone.DANGER
        SettingsStatus.BrowserDataCleared ->
            stringResource(Res.string.settings_browser_data_cleared) to KiraPillTone.SUCCESS
        SettingsStatus.BrowserDataClearFailed ->
            stringResource(Res.string.settings_browser_data_clear_failed) to KiraPillTone.DANGER
    }
    KiraStatusPill(text, tone = tone, showDot = true, modifier = modifier)
}

/**
 * Makes or restores the device's encrypted backup (AT-BACKUP-01). The passphrase lives only in this sheet's state
 * and is cleared when the sheet closes.
 */
@Composable
internal fun BackupSheet(
    status: SettingsStatus?,
    backupAvailable: Boolean,
    busy: Boolean,
    onExport: (String) -> Unit,
    onRestore: (String) -> Unit,
    onDismiss: () -> Unit,
    onSaveToFile: (() -> Unit)? = null,
    onRestoreFromFile: ((String) -> Unit)? = null,
) {
    val strings = LocalKiraStrings.current
    var passphrase by remember { mutableStateOf("") }
    val backupStatus = status?.takeIf {
        it is SettingsStatus.BackupExported || it is SettingsStatus.BackupRestored || it is SettingsStatus.BackupFailed ||
            it is SettingsStatus.BackupSavedToFile || it is SettingsStatus.BackupFileSaveFailed
    }
    KiraSheet(onDismiss = onDismiss, modifier = Modifier.testTag("settings.backup.sheet")) { close ->
        Column(
            modifier = Modifier.imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = strings.backupTitle,
                        style = Kira.typography.title,
                        color = Kira.colors.onSurface,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = stringResource(Res.string.backup_sheet_body),
                        style = Kira.typography.caption,
                        color = Kira.colors.onSurfaceVariant,
                    )
                }
                KiraCircleIconButton(
                    icon = KiraIconKind.CLOSE,
                    contentDescriptionText = stringResource(Res.string.close),
                    onClick = {
                        passphrase = ""
                        close()
                    },
                    sizeDp = 34,
                    modifier = Modifier.testTag("settings.backup.close"),
                )
            }
            KiraTextField(
                value = passphrase,
                onValueChange = { passphrase = it },
                placeholder = stringResource(Res.string.backup_passphrase_hint),
                leadingIcon = KiraIconKind.LOCK,
                singleLine = true,
                password = true,
                enabled = !busy,
                inputModifier = Modifier.testTag("settings.backup.passphrase"),
            )
            backupStatus?.let { SettingsStatusPill(it, modifier = Modifier.testTag("settings.backup.status")) }
            if (busy) KiraProgress()
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                KiraButton(
                    text = stringResource(Res.string.backup_export),
                    onClick = { onExport(passphrase) },
                    enabled = passphrase.isNotEmpty() && !busy,
                    style = KiraButtonStyle.Primary,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp).testTag("settings.backup.export"),
                )
                KiraButton(
                    text = stringResource(Res.string.backup_restore),
                    onClick = { onRestore(passphrase) },
                    enabled = passphrase.isNotEmpty() && backupAvailable && !busy,
                    style = KiraButtonStyle.Secondary,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp).testTag("settings.backup.restore"),
                )
                onSaveToFile?.let { save ->
                    KiraButton(
                        text = stringResource(Res.string.backup_save_file),
                        onClick = save,
                        enabled = backupAvailable && !busy,
                        style = KiraButtonStyle.Secondary,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp).testTag("settings.backup.save_file"),
                    )
                }
                onRestoreFromFile?.let { restoreFile ->
                    KiraButton(
                        text = stringResource(Res.string.backup_restore_file),
                        onClick = { restoreFile(passphrase) },
                        enabled = passphrase.isNotEmpty() && !busy,
                        style = KiraButtonStyle.Secondary,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp).testTag("settings.backup.restore_file"),
                    )
                }
            }
            Text(
                text = stringResource(Res.string.backup_restore_note),
                style = Kira.typography.caption,
                color = Kira.colors.onSurfaceVariant,
            )
        }
    }
}

/**
 * Restores a backup when the store's key is lost (#128). The passphrase is checked against the archive before
 * anything changes; the unreadable data is kept beside the new store, never deleted.
 */
@Composable
fun StoreRecoverySheet(
    status: SettingsStatus?,
    backupAvailable: Boolean,
    busy: Boolean,
    onRestore: (String) -> Unit,
    onDismiss: () -> Unit,
    onRestoreFromFile: ((String) -> Unit)? = null,
) {
    val strings = LocalKiraStrings.current
    var passphrase by remember { mutableStateOf("") }
    KiraSheet(onDismiss = onDismiss, modifier = Modifier.testTag("store.recovery.sheet")) { close ->
        Column(
            modifier = Modifier.imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            KiraSectionHeader(
                title = stringResource(Res.string.store_recovery_title),
                subtitle = stringResource(Res.string.store_recovery_body),
            )
            KiraTextField(
                value = passphrase,
                onValueChange = { passphrase = it },
                placeholder = stringResource(Res.string.backup_passphrase_hint),
                leadingIcon = KiraIconKind.LOCK,
                singleLine = true,
                password = true,
                enabled = !busy,
                inputModifier = Modifier.testTag("store.recovery.passphrase"),
            )
            status?.let { SettingsStatusPill(it, modifier = Modifier.testTag("store.recovery.status")) }
            if (busy) KiraProgress()
            if (backupAvailable) {
                KiraButton(
                    text = stringResource(Res.string.store_recovery_restore_device),
                    onClick = { onRestore(passphrase) },
                    enabled = passphrase.isNotEmpty() && !busy,
                    modifier = Modifier.fillMaxWidth().testTag("store.recovery.restore"),
                )
            }
            onRestoreFromFile?.let { restoreFile ->
                KiraButton(
                    text = stringResource(Res.string.backup_restore_file),
                    onClick = { restoreFile(passphrase) },
                    enabled = passphrase.isNotEmpty() && !busy,
                    style = if (backupAvailable) KiraButtonStyle.Secondary else KiraButtonStyle.Primary,
                    modifier = Modifier.testTag("store.recovery.restore_file"),
                )
            }
            KiraButton(
                text = strings.cancel,
                onClick = {
                    passphrase = ""
                    close()
                },
                enabled = !busy,
                style = KiraButtonStyle.Secondary,
                modifier = Modifier.testTag("store.recovery.close"),
            )
        }
    }
}
