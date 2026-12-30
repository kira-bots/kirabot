@file:OptIn(ExperimentalLayoutApi::class)

package dev.kira.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.code_copy
import dev.kira.ui.designsystem.resources.create_a_redacted_troubleshooting_report_wit
import dev.kira.ui.designsystem.resources.diagnostics_copied
import dev.kira.ui.designsystem.resources.diagnostics_save_file
import dev.kira.ui.designsystem.resources.inspect_design_primitives_dark_mode_and
import dev.kira.ui.designsystem.resources.settings_debug_clear_logs
import dev.kira.ui.designsystem.resources.settings_debug_export_full
import dev.kira.ui.designsystem.resources.settings_debug_mode_subtitle
import dev.kira.ui.designsystem.resources.settings_debug_mode_title
import dev.kira.ui.designsystem.resources.settings_debug_sink_summary_off
import dev.kira.ui.designsystem.resources.settings_debug_sink_summary_on
import dev.kira.ui.designsystem.resources.settings_debug_sink_title
import dev.kira.ui.designsystem.resources.settings_section_debugging
import dev.kira.ui.designsystem.resources.settings_section_support
import dev.kira.ui.designsystem.resources.settings_version_subtitle
import dev.kira.ui.designsystem.resources.setup_guide
import dev.kira.ui.kit.theme.Kira
import org.jetbrains.compose.resources.stringResource

internal fun LazyListScope.diagnosticsSettingsSection(
    state: SettingsScreenState,
    diagnosticsStatus: SettingsStatus?,
    diagnosticsResultPosition: BringIntoViewRequester,
    revealDiagnosticsResult: Boolean,
    onRevealHandled: () -> Unit,
    showGallery: Boolean,
    onToggleDeepDebugMode: (Boolean) -> Unit,
    onClearDebugLogs: () -> Unit,
    onOpenDebugSinkSheet: () -> Unit,
    onExportDiagnostics: () -> Unit,
    onSaveDiagnosticsToFile: (() -> Unit)?,
    onOpenOnboarding: (() -> Unit)?,
    onOpenGallery: () -> Unit,
) {
    item(key = "diag-debug-mode", contentType = "settings-card") {
        val colors = Kira.colors
        val sinkSummary = if (state.debugSinkEnabled && state.debugSinkUrl.isNotBlank()) {
            stringResource(Res.string.settings_debug_sink_summary_on)
        } else {
            stringResource(Res.string.settings_debug_sink_summary_off)
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SettingsSectionLabel(stringResource(Res.string.settings_section_debugging))
            KiraCard {
                SettingsToggleRow(
                    title = stringResource(Res.string.settings_debug_mode_title),
                    subtitle = stringResource(Res.string.settings_debug_mode_subtitle),
                    checked = state.deepDebugMode,
                    onCheckedChange = onToggleDeepDebugMode,
                    testTag = "settings.debug.mode",
                )
                if (state.debugDiskBytes > 0L) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        KiraStatusPill(
                            text = "${(state.debugDiskBytes / 1024L).coerceAtLeast(1L)} KB",
                            tone = KiraPillTone.ACCENT,
                            modifier = Modifier.testTag("settings.debug.ring-size"),
                        )
                        KiraButton(
                            text = stringResource(Res.string.settings_debug_clear_logs),
                            onClick = onClearDebugLogs,
                            style = KiraButtonStyle.Secondary,
                            icon = KiraIconKind.DELETE,
                            modifier = Modifier.testTag("settings.debug.clear"),
                        )
                    }
                }
                KiraDivider()
                SettingsGroupRow(
                    title = stringResource(Res.string.settings_debug_sink_title),
                    subtitle = sinkSummary,
                    icon = KiraIconKind.SHARE,
                    badgeTint = if (state.debugSinkEnabled) colors.primary else colors.onSurfaceVariant,
                    onClick = onOpenDebugSinkSheet,
                    modifier = Modifier.testTag("settings.debug.sink.open"),
                )
            }
        }
    }
    item(key = "diag-export-card", contentType = "settings-card") {
        val colors = Kira.colors
        val strings = LocalKiraStrings.current
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SettingsSectionLabel(stringResource(Res.string.settings_section_support))
            KiraCard {
                SettingsGroupRow(
                    title = stringResource(Res.string.settings_debug_export_full),
                    subtitle = stringResource(Res.string.create_a_redacted_troubleshooting_report_wit),
                    icon = KiraIconKind.SHIELD,
                    badgeTint = colors.primary,
                    onClick = onExportDiagnostics,
                    modifier = Modifier.testTag("settings.diagnostics"),
                )
                diagnosticsStatus?.let { result ->
                    val clipboard = LocalClipboardManager.current
                    var diagnosticsCopied by remember(state.diagnosticsBundleText) { mutableStateOf(false) }
                    Column(
                        modifier = Modifier
                            .padding(horizontal = 6.dp)
                            .bringIntoViewRequester(diagnosticsResultPosition),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SettingsStatusPill(
                            result,
                            modifier = Modifier
                                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                        )
                        val bundleText = state.diagnosticsBundleText
                        if (result is SettingsStatus.DiagnosticsReady && !bundleText.isNullOrBlank()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                KiraButton(
                                    text = stringResource(if (diagnosticsCopied) Res.string.diagnostics_copied else Res.string.code_copy),
                                    onClick = {
                                        clipboard.setText(AnnotatedString(bundleText))
                                        diagnosticsCopied = true
                                    },
                                    style = KiraButtonStyle.Secondary,
                                    icon = if (diagnosticsCopied) KiraIconKind.CHECK else KiraIconKind.COPY,
                                    modifier = Modifier.testTag("settings.diagnostics.copy"),
                                )
                                onSaveDiagnosticsToFile?.let { saveFile ->
                                    KiraButton(
                                        text = stringResource(Res.string.diagnostics_save_file),
                                        onClick = saveFile,
                                        style = KiraButtonStyle.Secondary,
                                        icon = KiraIconKind.SHARE,
                                        modifier = Modifier.testTag("settings.diagnostics.save"),
                                    )
                                }
                            }
                        }
                    }
                    LaunchedEffect(revealDiagnosticsResult, result) {
                        if (revealDiagnosticsResult) {
                            diagnosticsResultPosition.bringIntoView()
                            onRevealHandled()
                        }
                    }
                }
                onOpenOnboarding?.let { open ->
                    KiraDivider()
                    SettingsGroupRow(
                        title = stringResource(Res.string.setup_guide),
                        subtitle = null,
                        icon = KiraIconKind.SPARKLES,
                        badgeTint = colors.accent,
                        onClick = open,
                        modifier = Modifier.testTag("settings.onboarding"),
                    )
                }
                if (showGallery) {
                    KiraDivider()
                    SettingsGroupRow(
                        title = strings.galleryLabel,
                        subtitle = stringResource(Res.string.inspect_design_primitives_dark_mode_and),
                        icon = KiraIconKind.LAYERS,
                        badgeTint = colors.onSurfaceVariant,
                        onClick = onOpenGallery,
                        modifier = Modifier.testTag("settings.gallery"),
                    )
                }
            }
        }
    }
    item(key = "diag-version", contentType = "version-footer") {
        val colors = Kira.colors
        Text(
            text = stringResource(Res.string.settings_version_subtitle, state.appVersion),
            style = Kira.typography.caption,
            color = colors.onSurfaceVariant.copy(alpha = 0.72f),
            modifier = Modifier.padding(horizontal = 6.dp),
        )
    }
}
