package dev.kira.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraSectionHeader
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraSwitch
import dev.kira.ui.designsystem.i18n.KiraLanguage
import dev.kira.ui.designsystem.i18n.LocalKiraLanguage
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraSpacing

@Immutable
data class EgressRowUi(
    val origin: String,
    val purpose: String,
    val result: String,
    val status: Int?,
)

@Immutable
data class SettingsScreenState(
    val appVersion: String = "0.1.0",
    val darkTheme: Boolean = false,
    val appLockEnabled: Boolean = false,
    val quietHoursEnabled: Boolean = false,
    val egressLog: List<EgressRowUi> = emptyList(),
    val statusMessage: String? = null,
)

/** Settings, Privacy view ("Where did my data go?" from `egress_log`), diagnostics, backup, and gallery (T-R1-CORE-06). */
@Composable
fun SettingsScreen(
    state: SettingsScreenState,
    onSelectLanguage: (KiraLanguage) -> Unit,
    onToggleDarkTheme: (Boolean) -> Unit,
    onToggleAppLock: (Boolean) -> Unit,
    onToggleQuietHours: (Boolean) -> Unit,
    onExportBackup: () -> Unit,
    onExportDiagnostics: () -> Unit,
    onOpenMcp: () -> Unit,
    onOpenGallery: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalKiraStrings.current
    val lang = LocalKiraLanguage.current
    LazyColumn(
        modifier = modifier.fillMaxSize().padding(KiraSpacing.l).testTag("settings.root"),
        verticalArrangement = Arrangement.spacedBy(KiraSpacing.m),
    ) {
        item { KiraSectionHeader(strings.settingsTitle, subtitle = "Kira v${state.appVersion}") }
        state.statusMessage?.let { msg ->
            item { KiraStatusPill(msg, tone = KiraPillTone.SUCCESS) }
        }
        item {
            KiraCard {
                Text("Language & Appearance", style = Kira.typography.title, color = Kira.colors.onSurface)
                Row(horizontalArrangement = Arrangement.spacedBy(KiraSpacing.s)) {
                    KiraChip("English", lang == KiraLanguage.EN, { onSelectLanguage(KiraLanguage.EN) })
                    KiraChip("العربية (RTL)", lang == KiraLanguage.AR, { onSelectLanguage(KiraLanguage.AR) })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(KiraSpacing.m)) {
                    Text("Dark theme", style = Kira.typography.body, color = Kira.colors.onSurface)
                    KiraSwitch(state.darkTheme, onToggleDarkTheme)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(KiraSpacing.m)) {
                    Text("Biometric app lock", style = Kira.typography.body, color = Kira.colors.onSurface)
                    KiraSwitch(state.appLockEnabled, onToggleAppLock)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(KiraSpacing.m)) {
                    Text("Quiet hours", style = Kira.typography.body, color = Kira.colors.onSurface)
                    KiraSwitch(state.quietHoursEnabled, onToggleQuietHours)
                }
            }
        }
        item {
            KiraCard {
                Text("Integrations, Backup & Diagnostics", style = Kira.typography.title, color = Kira.colors.onSurface)
                Row(horizontalArrangement = Arrangement.spacedBy(KiraSpacing.s)) {
                    KiraButton(strings.mcpTitle, onClick = onOpenMcp, style = KiraButtonStyle.Secondary, modifier = Modifier.testTag("settings.mcp"))
                    KiraButton(strings.backupTitle, onClick = onExportBackup, style = KiraButtonStyle.Secondary, modifier = Modifier.testTag("settings.backup"))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(KiraSpacing.s)) {
                    KiraButton(strings.diagnosticsTitle, onClick = onExportDiagnostics, style = KiraButtonStyle.Secondary, modifier = Modifier.testTag("settings.diagnostics"))
                    KiraButton(strings.galleryLabel, onClick = onOpenGallery, style = KiraButtonStyle.Secondary, modifier = Modifier.testTag("settings.gallery"))
                }
            }
        }
        item { KiraSectionHeader(strings.privacyViewTitle, subtitle = "Live allowlisted egress log (metadata only, zero bodies)") }
        if (state.egressLog.isEmpty()) {
            item { KiraCard { Text("No network requests recorded yet.", style = Kira.typography.body, color = Kira.colors.onSurfaceVariant) } }
        } else {
            items(state.egressLog.take(25)) { row ->
                KiraCard {
                    Row(horizontalArrangement = Arrangement.spacedBy(KiraSpacing.s)) {
                        KiraStatusPill(row.purpose, tone = KiraPillTone.ACCENT)
                        KiraStatusPill(row.result, tone = if (row.result == "BLOCKED") KiraPillTone.DANGER else KiraPillTone.SUCCESS)
                        row.status?.let { KiraStatusPill("HTTP $it") }
                    }
                    Text(row.origin, style = Kira.typography.caption, color = Kira.colors.onSurfaceVariant)
                }
            }
        }
    }
}
