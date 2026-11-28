package dev.kira.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraSectionHeader
import dev.kira.ui.designsystem.components.KiraSegmentedControl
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
    val appVersion: String = "1.0.0-rc.1",
    val darkTheme: Boolean = true,
    val appLockEnabled: Boolean = false,
    val quietHoursEnabled: Boolean = false,
    val egressLog: List<EgressRowUi> = emptyList(),
    val statusMessage: String? = null,
)

/** Flagship grouped Settings, Privacy audit view ("Where did my data go?"), backup, diagnostics & MCP (T-R1-CORE-06). */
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
    Box(
        modifier = modifier.fillMaxSize().background(Kira.colors.surface).testTag("settings.root"),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().widthIn(max = 820.dp).padding(KiraSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(KiraSpacing.l),
        ) {
            item {
                KiraSectionHeader(
                    strings.settingsTitle,
                    subtitle = "Kira v${state.appVersion} · Local-first encrypted store",
                    icon = KiraIconKind.SETTINGS,
                )
            }
            state.statusMessage?.let { msg ->
                item { KiraStatusPill(msg, tone = KiraPillTone.SUCCESS, showDot = true) }
            }
            item {
                KiraCard {
                    Text("Appearance & Language", style = Kira.typography.title, color = Kira.colors.onSurface)
                    KiraSegmentedControl(
                        options = listOf("English", "العربية (RTL)"),
                        selectedIndex = if (lang == KiraLanguage.EN) 0 else 1,
                        onSelect = { idx -> onSelectLanguage(if (idx == 0) KiraLanguage.EN else KiraLanguage.AR) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    SettingsToggleRow(
                        title = "Dark theme",
                        subtitle = "Obsidian dark canvas optimized for focus",
                        checked = state.darkTheme,
                        onCheckedChange = onToggleDarkTheme,
                    )
                    Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(Kira.colors.borderSubtle))
                    SettingsToggleRow(
                        title = "Biometric app lock",
                        subtitle = "Require Face ID, Touch ID, or device unlock on resume",
                        checked = state.appLockEnabled,
                        onCheckedChange = onToggleAppLock,
                    )
                    Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(Kira.colors.borderSubtle))
                    SettingsToggleRow(
                        title = "Quiet hours",
                        subtitle = "Mute non-urgent reminder nudges overnight",
                        checked = state.quietHoursEnabled,
                        onCheckedChange = onToggleQuietHours,
                    )
                }
            }
            item {
                KiraCard {
                    Text("Integrations, Backup & Diagnostics", style = Kira.typography.title, color = Kira.colors.onSurface)
                    Text(
                        "Manage MCP tool servers, create Argon2id + XChaCha20-Poly1305 encrypted backups, or export fail-closed redacted diagnostics.",
                        style = Kira.typography.caption,
                        color = Kira.colors.onSurfaceVariant,
                    )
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
            item {
                KiraSectionHeader(
                    strings.privacyViewTitle,
                    subtitle = "Live allowlisted egress audit log (metadata only, zero request or response bodies)",
                    icon = KiraIconKind.SHIELD,
                )
            }
            if (state.egressLog.isEmpty()) {
                item {
                    KiraCard {
                        Text("No outbound network requests recorded yet.", style = Kira.typography.body, color = Kira.colors.onSurfaceVariant)
                    }
                }
            } else {
                items(state.egressLog.take(25)) { row ->
                    KiraCard {
                        Row(horizontalArrangement = Arrangement.spacedBy(KiraSpacing.s)) {
                            KiraStatusPill(row.purpose, tone = KiraPillTone.ACCENT)
                            KiraStatusPill(
                                row.result,
                                tone = if (row.result == "BLOCKED") KiraPillTone.DANGER else KiraPillTone.SUCCESS,
                                showDot = true,
                            )
                            row.status?.let { KiraStatusPill("HTTP $it") }
                        }
                        Text(
                            row.origin,
                            style = Kira.typography.caption.copy(fontFamily = FontFamily.Monospace),
                            color = Kira.colors.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold), color = Kira.colors.onSurface)
            Text(subtitle, style = Kira.typography.caption, color = Kira.colors.onSurfaceVariant)
        }
        KiraSwitch(checked, onCheckedChange)
    }
}
