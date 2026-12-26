package dev.kira.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraSegmentedControl
import dev.kira.ui.designsystem.i18n.KiraLanguage
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.dark_appearance
import dev.kira.ui.designsystem.resources.hold_non_urgent_reminder_notifications_overn
import dev.kira.ui.designsystem.resources.language
import dev.kira.ui.designsystem.resources.language_arabic
import dev.kira.ui.designsystem.resources.language_english
import dev.kira.ui.designsystem.resources.low_glare_charcoal_theme_for_comfortable
import dev.kira.ui.designsystem.resources.quiet_hours
import dev.kira.ui.designsystem.resources.settings_push_needs_apns
import dev.kira.ui.designsystem.resources.settings_push_needs_relay
import dev.kira.ui.designsystem.resources.settings_push_ready_summary
import dev.kira.ui.designsystem.resources.settings_push_status_fallback
import dev.kira.ui.designsystem.resources.settings_push_title
import dev.kira.ui.designsystem.resources.settings_section_display
import dev.kira.ui.designsystem.resources.settings_section_notifications
import dev.kira.ui.kit.theme.Kira
import org.jetbrains.compose.resources.stringResource

internal fun LazyListScope.appearanceSettingsSection(
    state: SettingsScreenState,
    lang: KiraLanguage,
    onSelectLanguage: (KiraLanguage) -> Unit,
    onToggleDarkTheme: (Boolean) -> Unit,
    onToggleQuietHours: (Boolean) -> Unit,
    onOpenPushSheet: () -> Unit,
) {
    item(key = "appearance-card") {
        val colors = Kira.colors
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SettingsSectionLabel(stringResource(Res.string.settings_section_display))
            KiraCard(containerColor = colors.surfaceVariant) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(Res.string.language),
                        style = Kira.typography.label.copy(fontWeight = FontWeight.Medium),
                        color = colors.onSurface,
                    )
                    KiraSegmentedControl(
                        options = listOf(stringResource(Res.string.language_english), stringResource(Res.string.language_arabic)),
                        selectedIndex = if (lang == KiraLanguage.EN) 0 else 1,
                        onSelect = { idx -> onSelectLanguage(if (idx == 0) KiraLanguage.EN else KiraLanguage.AR) },
                        modifier = Modifier.fillMaxWidth(),
                        optionTagPrefix = "settings.lang",
                    )
                }
                KiraDivider()
                SettingsToggleRow(
                    title = stringResource(Res.string.dark_appearance),
                    subtitle = stringResource(Res.string.low_glare_charcoal_theme_for_comfortable),
                    checked = state.darkTheme,
                    onCheckedChange = onToggleDarkTheme,
                    testTag = "settings.dark",
                )
            }
        }
    }
    item(key = "notifications-card") {
        val colors = Kira.colors
        val isPushRegistered = state.pushNativeStatus.startsWith("registered:")
        val pushSummary = when {
            isPushRegistered && state.pushRelayUrl.isNotBlank() ->
                stringResource(Res.string.settings_push_ready_summary)
            !isPushRegistered && state.pushNativeStatus.startsWith("fallback") ->
                stringResource(Res.string.settings_push_needs_apns)
            state.pushRelayUrl.isBlank() ->
                stringResource(Res.string.settings_push_needs_relay)
            else -> stringResource(Res.string.settings_push_status_fallback)
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SettingsSectionLabel(stringResource(Res.string.settings_section_notifications))
            KiraCard(containerColor = colors.surfaceVariant) {
                SettingsToggleRow(
                    title = stringResource(Res.string.quiet_hours),
                    subtitle = stringResource(Res.string.hold_non_urgent_reminder_notifications_overn),
                    checked = state.quietHoursEnabled,
                    onCheckedChange = onToggleQuietHours,
                    testTag = "settings.quiet",
                )
                KiraDivider()
                SettingsGroupRow(
                    title = stringResource(Res.string.settings_push_title),
                    subtitle = pushSummary,
                    icon = KiraIconKind.INBOX,
                    badgeTint = if (isPushRegistered && state.pushRelayUrl.isNotBlank()) colors.success else colors.warning,
                    onClick = onOpenPushSheet,
                    modifier = Modifier.testTag("settings.push.open"),
                )
            }
        }
    }
}
