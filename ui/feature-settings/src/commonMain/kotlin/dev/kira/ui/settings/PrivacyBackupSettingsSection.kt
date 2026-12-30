@file:OptIn(ExperimentalLayoutApi::class)

package dev.kira.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.app_lock
import dev.kira.ui.designsystem.resources.app_lock_needs_screen_lock
import dev.kira.ui.designsystem.resources.app_lock_warning
import dev.kira.ui.designsystem.resources.export_an_encrypted_snapshot_of_your
import dev.kira.ui.designsystem.resources.memory_search_by_meaning
import dev.kira.ui.designsystem.resources.memory_search_by_meaning_detail
import dev.kira.ui.designsystem.resources.no_outbound_network_requests_recorded_yet
import dev.kira.ui.designsystem.resources.outbound_connections_made_by_kira_hosts
import dev.kira.ui.designsystem.resources.require_biometric_or_device_unlock_when
import dev.kira.ui.designsystem.resources.settings_auto_delete_completed_subtitle
import dev.kira.ui.designsystem.resources.settings_auto_delete_completed_title
import dev.kira.ui.designsystem.resources.settings_clear_browser_data_subtitle
import dev.kira.ui.designsystem.resources.settings_clear_browser_data_title
import dev.kira.ui.kit.theme.Kira
import org.jetbrains.compose.resources.stringResource

internal fun LazyListScope.privacyBackupSettingsSection(
    state: SettingsScreenState,
    onToggleAppLock: (Boolean) -> Unit,
    onToggleMemorySearch: (Boolean) -> Unit,
    onToggleAutoDeleteCompleted: (Boolean) -> Unit,
    onOpenBackup: () -> Unit,
    onRequestClearBrowserData: (() -> Unit)?,
) {
    item(key = "privacy-card", contentType = "settings-card") {
        val colors = Kira.colors
        val strings = LocalKiraStrings.current
        KiraCard {
            var needsDivider = false
            if (state.appLockSupport != AppLockSupport.UNSUPPORTED || state.appLockEnabled) {
                val needsScreenLock = state.appLockSupport == AppLockSupport.NEEDS_SCREEN_LOCK && !state.appLockEnabled
                SettingsToggleRow(
                    title = stringResource(Res.string.app_lock),
                    subtitle = stringResource(
                        if (needsScreenLock) Res.string.app_lock_needs_screen_lock else Res.string.require_biometric_or_device_unlock_when,
                    ),
                    checked = state.appLockEnabled,
                    onCheckedChange = onToggleAppLock,
                    testTag = "settings.applock",
                    enabled = !needsScreenLock,
                )
                if (state.appLockEnabled) {
                    Text(
                        text = stringResource(Res.string.app_lock_warning),
                        style = Kira.typography.caption,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.testTag("settings.applock.warning"),
                    )
                }
                needsDivider = true
            }
            state.memorySearchProvider?.let { provider ->
                if (needsDivider) KiraDivider()
                SettingsToggleRow(
                    title = stringResource(Res.string.memory_search_by_meaning),
                    subtitle = stringResource(Res.string.memory_search_by_meaning_detail, provider),
                    checked = state.memorySearchOn,
                    onCheckedChange = onToggleMemorySearch,
                    testTag = "settings.memory-search",
                )
                needsDivider = true
            }
            if (needsDivider) KiraDivider()
            SettingsToggleRow(
                title = stringResource(Res.string.settings_auto_delete_completed_title),
                subtitle = stringResource(Res.string.settings_auto_delete_completed_subtitle),
                checked = state.autoDeleteCompleted,
                onCheckedChange = onToggleAutoDeleteCompleted,
                testTag = "settings.auto-delete-completed",
            )
            KiraDivider()
            SettingsGroupRow(
                title = strings.backupTitle,
                subtitle = stringResource(Res.string.export_an_encrypted_snapshot_of_your),
                icon = KiraIconKind.LOCK,
                badgeTint = colors.warning,
                onClick = onOpenBackup,
                modifier = Modifier.testTag("settings.backup"),
            )
            if (state.liveBrowserSupported && onRequestClearBrowserData != null) {
                KiraDivider()
                SettingsGroupRow(
                    title = stringResource(Res.string.settings_clear_browser_data_title),
                    subtitle = stringResource(Res.string.settings_clear_browser_data_subtitle),
                    icon = KiraIconKind.GLOBE,
                    badgeTint = colors.danger,
                    showChevron = false,
                    onClick = onRequestClearBrowserData,
                    modifier = Modifier.testTag("settings.browser.clear-data"),
                )
            }
        }
    }
    item(key = "egress-header", contentType = "section-header") {
        val colors = Kira.colors
        val strings = LocalKiraStrings.current
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            SettingsSectionLabel(strings.privacyViewTitle)
            Text(
                text = stringResource(Res.string.outbound_connections_made_by_kira_hosts),
                style = Kira.typography.caption,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
        }
    }
    if (state.egressLog.isEmpty()) {
        item(key = "egress-empty", contentType = "empty-card") {
            val colors = Kira.colors
            KiraCard {
                Text(
                    text = stringResource(Res.string.no_outbound_network_requests_recorded_yet),
                    style = Kira.typography.body,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    } else {
        val recent = state.egressLog.take(25)
        itemsIndexed(
            items = recent,
            key = { idx, row -> "egress:$idx:${row.origin}:${row.purpose}:${row.result}:${row.status}" },
            contentType = { _, _ -> "egress-row" },
        ) { idx, row ->
            val colors = Kira.colors
            Column(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    KiraStatusPill(row.purpose, tone = KiraPillTone.ACCENT)
                    KiraStatusPill(
                        text = row.result,
                        tone = when (row.result.uppercase()) {
                            "BLOCKED", "DENIED", "FAILED", "ERROR" -> KiraPillTone.DANGER
                            "COMPLETED", "OK", "ALLOWED" -> KiraPillTone.SUCCESS
                            else -> KiraPillTone.WARNING
                        },
                        showDot = true,
                    )
                    row.status?.let { KiraStatusPill("HTTP $it") }
                }
                Text(
                    text = row.origin,
                    style = Kira.typography.caption.copy(fontFamily = FontFamily.Monospace),
                    color = colors.onSurfaceVariant,
                )
                if (idx < recent.lastIndex) {
                    Spacer(Modifier.height(4.dp))
                    KiraDivider()
                }
            }
        }
    }
}
