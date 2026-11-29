package dev.kira.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraExploreRow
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
    val appVersion: String = "1.0.0-rc.2",
    val darkTheme: Boolean = true,
    val appLockEnabled: Boolean = false,
    val quietHoursEnabled: Boolean = false,
    val egressLog: List<EgressRowUi> = emptyList(),
    val statusMessage: String? = null,
)

/** Glassmorphic Settings, Privacy audit view ("Where did my data go?"), backup, diagnostics & MCP (T-R1-CORE-06). */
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
    val colors = Kira.colors

    Box(
        modifier = modifier.fillMaxSize().testTag("settings.root"),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 820.dp)
                .padding(horizontal = KiraSpacing.l, vertical = KiraSpacing.m),
            verticalArrangement = Arrangement.spacedBy(16.dp),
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
                    Text("Appearance & Language", style = Kira.typography.title, color = colors.onSurface)
                    KiraSegmentedControl(
                        options = listOf("English", "العربية (RTL)"),
                        selectedIndex = if (lang == KiraLanguage.EN) 0 else 1,
                        onSelect = { idx -> onSelectLanguage(if (idx == 0) KiraLanguage.EN else KiraLanguage.AR) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    SettingsToggleRow(
                        title = "Obsidian dark theme",
                        subtitle = "Deep carbon canvas with aurora highlights",
                        checked = state.darkTheme,
                        onCheckedChange = onToggleDarkTheme,
                    )
                    Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(colors.borderSubtle))
                    SettingsToggleRow(
                        title = "Biometric app lock",
                        subtitle = "Require Face ID, Touch ID, or device unlock on resume",
                        checked = state.appLockEnabled,
                        onCheckedChange = onToggleAppLock,
                    )
                    Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(colors.borderSubtle))
                    SettingsToggleRow(
                        title = "Quiet hours",
                        subtitle = "Mute non-urgent reminder nudges overnight",
                        checked = state.quietHoursEnabled,
                        onCheckedChange = onToggleQuietHours,
                    )
                }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Tools & Vault",
                        style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                    KiraExploreRow(
                        title = strings.mcpTitle,
                        subtitle = "Manage MCP servers, tool policies & drift pinning",
                        icon = KiraIconKind.MCP,
                        accentColor = colors.primary,
                        onClick = onOpenMcp,
                        modifier = Modifier.testTag("settings.mcp"),
                    )
                    KiraExploreRow(
                        title = strings.backupTitle,
                        subtitle = "Argon2id + XChaCha20-Poly1305 encrypted snapshot",
                        icon = KiraIconKind.LOCK,
                        accentColor = colors.accent,
                        onClick = onExportBackup,
                        modifier = Modifier.testTag("settings.backup"),
                    )
                    KiraExploreRow(
                        title = strings.diagnosticsTitle,
                        subtitle = "Fail-closed redacted bundle (zero secrets or content)",
                        icon = KiraIconKind.SHIELD,
                        accentColor = colors.glowTertiary,
                        onClick = onExportDiagnostics,
                        modifier = Modifier.testTag("settings.diagnostics"),
                    )
                    KiraExploreRow(
                        title = strings.galleryLabel,
                        subtitle = "Inspect adaptive components, RTL & contrast",
                        icon = KiraIconKind.LAYERS,
                        accentColor = colors.warning,
                        onClick = onOpenGallery,
                        modifier = Modifier.testTag("settings.gallery"),
                    )
                }
            }
            item {
                KiraSectionHeader(
                    strings.privacyViewTitle,
                    subtitle = "Live allowlisted egress audit log (metadata only, zero bodies)",
                    icon = KiraIconKind.SHIELD,
                )
            }
            if (state.egressLog.isEmpty()) {
                item {
                    KiraCard {
                        Text("No outbound network requests recorded yet.", style = Kira.typography.body, color = colors.onSurfaceVariant)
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
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
            }
            item { Spacer(Modifier.height(8.dp)) }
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
