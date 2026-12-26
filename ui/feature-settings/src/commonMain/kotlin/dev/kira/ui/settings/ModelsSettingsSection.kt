@file:OptIn(ExperimentalLayoutApi::class)

package dev.kira.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraSegmentedControl
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.model_setup
import dev.kira.ui.designsystem.resources.settings_chat_naming_model_auto
import dev.kira.ui.designsystem.resources.settings_chat_naming_sheet_title
import dev.kira.ui.designsystem.resources.settings_chat_naming_summary_auto
import dev.kira.ui.designsystem.resources.settings_chat_naming_summary_manual
import dev.kira.ui.designsystem.resources.settings_connect_a_model_provider
import dev.kira.ui.designsystem.resources.settings_context_balanced
import dev.kira.ui.designsystem.resources.settings_context_compact
import dev.kira.ui.designsystem.resources.settings_context_extended
import dev.kira.ui.designsystem.resources.settings_context_full
import dev.kira.ui.designsystem.resources.settings_context_size_subtitle
import dev.kira.ui.designsystem.resources.settings_context_size_title
import dev.kira.ui.designsystem.resources.settings_decision_model
import dev.kira.ui.designsystem.resources.settings_decision_model_enabled_subtitle
import dev.kira.ui.designsystem.resources.settings_decision_model_enabled_title
import dev.kira.ui.designsystem.resources.settings_decision_model_off
import dev.kira.ui.designsystem.resources.settings_default_chat_model
import dev.kira.ui.designsystem.resources.settings_default_chat_model_auto
import dev.kira.ui.designsystem.resources.settings_fast_model
import dev.kira.ui.designsystem.resources.settings_fast_model_auto
import dev.kira.ui.designsystem.resources.settings_image_gen_model
import dev.kira.ui.designsystem.resources.settings_image_gen_model_auto
import dev.kira.ui.designsystem.resources.settings_section_behavior
import dev.kira.ui.designsystem.resources.settings_section_provider
import dev.kira.ui.designsystem.resources.settings_section_roles
import dev.kira.ui.designsystem.resources.settings_show_message_cost_subtitle
import dev.kira.ui.designsystem.resources.settings_show_message_cost_title
import dev.kira.ui.designsystem.resources.settings_thinking_effort
import dev.kira.ui.designsystem.resources.settings_thinking_effort_subtitle
import dev.kira.ui.designsystem.resources.settings_thinking_not_supported
import dev.kira.ui.designsystem.resources.settings_usage_budget_label
import dev.kira.ui.designsystem.resources.settings_usage_budget_off
import dev.kira.ui.designsystem.resources.settings_usage_cached
import dev.kira.ui.designsystem.resources.settings_usage_call_tokens_one
import dev.kira.ui.designsystem.resources.settings_usage_calls_tokens
import dev.kira.ui.designsystem.resources.settings_usage_subtitle
import dev.kira.ui.designsystem.resources.settings_usage_title
import dev.kira.ui.designsystem.resources.settings_usage_window_30d
import dev.kira.ui.designsystem.resources.settings_usage_window_7d
import dev.kira.ui.designsystem.resources.thinking_high
import dev.kira.ui.designsystem.resources.thinking_low
import dev.kira.ui.designsystem.resources.thinking_max
import dev.kira.ui.designsystem.resources.thinking_medium
import dev.kira.ui.designsystem.resources.thinking_minimal
import dev.kira.ui.designsystem.resources.thinking_none
import dev.kira.ui.designsystem.resources.thinking_xhigh
import dev.kira.ui.kit.theme.Kira
import org.jetbrains.compose.resources.stringResource

internal fun LazyListScope.modelsSettingsSection(
    state: SettingsScreenState,
    onOpenModelSetup: () -> Unit,
    onOpenSheet: (String) -> Unit,
    onToggleDecisionModelEnabled: (Boolean) -> Unit,
    onSelectThinkingEffort: (String) -> Unit,
    onSelectChatContextSize: (String) -> Unit,
    onToggleShowMessageCost: (Boolean) -> Unit,
    onSetMonthlyBudgetDollars: ((Int?) -> Unit)?,
) {
    item(key = "models-entry") {
        val colors = Kira.colors
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SettingsSectionLabel(stringResource(Res.string.settings_section_provider))
            KiraCard(containerColor = colors.surfaceVariant) {
                SettingsGroupRow(
                    title = stringResource(Res.string.model_setup),
                    subtitle = state.activeModel ?: stringResource(Res.string.settings_connect_a_model_provider),
                    icon = if (state.activeModel == null) KiraIconKind.PLUS else KiraIconKind.EDIT,
                    badgeTint = colors.primary,
                    onClick = onOpenModelSetup,
                    modifier = Modifier.testTag("settings.models"),
                )
            }
        }
    }
    item(key = "models-roles") {
        val colors = Kira.colors
        val namingModeLabel = stringResource(
            if (state.chatNamingAutoRename) Res.string.settings_chat_naming_summary_auto else Res.string.settings_chat_naming_summary_manual,
        )
        val namingSummary = buildString {
            append(state.chatNamingModel ?: stringResource(Res.string.settings_chat_naming_model_auto))
            append(" · ")
            append(namingModeLabel)
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SettingsSectionLabel(stringResource(Res.string.settings_section_roles))
            KiraCard(containerColor = colors.surfaceVariant) {
                SettingsGroupRow(
                    title = stringResource(Res.string.settings_default_chat_model),
                    subtitle = state.defaultChatModel ?: stringResource(Res.string.settings_default_chat_model_auto),
                    icon = KiraIconKind.SPARKLES,
                    badgeTint = colors.primary,
                    onClick = { onOpenSheet("default_chat") },
                    modifier = Modifier.testTag("settings.default-chat-model"),
                )
                KiraDivider()
                SettingsGroupRow(
                    title = stringResource(Res.string.settings_fast_model),
                    subtitle = state.fastModel ?: stringResource(Res.string.settings_fast_model_auto),
                    icon = KiraIconKind.CLOCK,
                    badgeTint = colors.accent,
                    onClick = { onOpenSheet("fast_model") },
                    modifier = Modifier.testTag("settings.fast-model"),
                )
                KiraDivider()
                SettingsGroupRow(
                    title = stringResource(Res.string.settings_image_gen_model),
                    subtitle = state.imageGenModel ?: stringResource(Res.string.settings_image_gen_model_auto),
                    icon = KiraIconKind.PHOTO,
                    badgeTint = colors.success,
                    onClick = { onOpenSheet("image_gen_model") },
                    modifier = Modifier.testTag("settings.image-gen-model"),
                )
                KiraDivider()
                SettingsGroupRow(
                    title = stringResource(Res.string.settings_chat_naming_sheet_title),
                    subtitle = namingSummary,
                    icon = KiraIconKind.EDIT,
                    badgeTint = colors.warning,
                    onClick = { onOpenSheet("chat_naming_sheet") },
                    modifier = Modifier.testTag("settings.chat-naming.open"),
                )
                KiraDivider()
                SettingsToggleRow(
                    title = stringResource(Res.string.settings_decision_model_enabled_title),
                    subtitle = stringResource(Res.string.settings_decision_model_enabled_subtitle),
                    checked = state.decisionModelEnabled,
                    onCheckedChange = onToggleDecisionModelEnabled,
                    testTag = "settings.decision-model.enabled",
                )
                KiraDivider()
                SettingsGroupRow(
                    title = stringResource(Res.string.settings_decision_model),
                    subtitle = if (state.decisionModelEnabled) {
                        state.decisionModel ?: stringResource(Res.string.settings_decision_model_off)
                    } else {
                        stringResource(Res.string.settings_decision_model_off)
                    },
                    icon = KiraIconKind.SPARKLES,
                    badgeTint = colors.primary,
                    onClick = { onOpenSheet("decision_model") },
                    modifier = Modifier.testTag("settings.decision-model"),
                )
            }
        }
    }
    item(key = "models-config") {
        val colors = Kira.colors
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SettingsSectionLabel(stringResource(Res.string.settings_section_behavior))
            KiraCard(containerColor = colors.surfaceVariant) {
                val effortValues = state.supportedThinkingEfforts
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(Res.string.settings_thinking_effort),
                        style = Kira.typography.body.copy(fontWeight = FontWeight.Medium),
                        color = colors.onSurface,
                    )
                    Text(
                        text = if (effortValues.isEmpty()) {
                            stringResource(Res.string.settings_thinking_not_supported)
                        } else {
                            stringResource(Res.string.settings_thinking_effort_subtitle)
                        },
                        style = Kira.typography.caption,
                        color = colors.onSurfaceVariant,
                        modifier = if (effortValues.isEmpty()) Modifier.testTag("settings.thinking.unsupported") else Modifier,
                    )
                    when {
                        effortValues.size == 1 -> {
                            KiraStatusPill(
                                text = settingsThinkingEffortLabel(effortValues.first()),
                                tone = KiraPillTone.ACCENT,
                                modifier = Modifier.testTag("settings.thinking.${effortValues.first()}"),
                            )
                        }
                        effortValues.size in 2..4 -> {
                            val effortLabels = effortValues.map { settingsThinkingEffortLabel(it) }
                            val selectedEffortIdx = effortValues.indexOf(state.thinkingEffort.lowercase()).coerceAtLeast(0)
                            KiraSegmentedControl(
                                options = effortLabels,
                                selectedIndex = selectedEffortIdx,
                                onSelect = { idx -> onSelectThinkingEffort(effortValues[idx]) },
                                modifier = Modifier.fillMaxWidth(),
                                optionTagPrefix = "settings.thinking",
                            )
                        }
                        effortValues.size >= 5 -> {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                effortValues.forEach { effort ->
                                    KiraChip(
                                        label = settingsThinkingEffortLabel(effort),
                                        selected = state.thinkingEffort.equals(effort, ignoreCase = true),
                                        onClick = { onSelectThinkingEffort(effort) },
                                        modifier = Modifier.testTag("settings.thinking.$effort"),
                                    )
                                }
                            }
                        }
                    }
                }
                KiraDivider()
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(Res.string.settings_context_size_title),
                        style = Kira.typography.body.copy(fontWeight = FontWeight.Medium),
                        color = colors.onSurface,
                    )
                    Text(
                        text = stringResource(Res.string.settings_context_size_subtitle),
                        style = Kira.typography.caption,
                        color = colors.onSurfaceVariant,
                    )
                    val presetKeys = listOf("compact", "balanced", "extended", "full")
                    val presetLabels = listOf(
                        stringResource(Res.string.settings_context_compact),
                        stringResource(Res.string.settings_context_balanced),
                        stringResource(Res.string.settings_context_extended),
                        stringResource(Res.string.settings_context_full),
                    )
                    val selectedPresetIdx = presetKeys.indexOf(state.chatContextSize.lowercase()).let { if (it >= 0) it else 1 }
                    KiraSegmentedControl(
                        options = presetLabels,
                        selectedIndex = selectedPresetIdx,
                        onSelect = { idx -> onSelectChatContextSize(presetKeys[idx]) },
                        modifier = Modifier.fillMaxWidth(),
                        optionTagPrefix = "settings.context-size",
                    )
                }
                KiraDivider()
                SettingsToggleRow(
                    title = stringResource(Res.string.settings_show_message_cost_title),
                    subtitle = stringResource(Res.string.settings_show_message_cost_subtitle),
                    checked = state.showMessageCost,
                    onCheckedChange = onToggleShowMessageCost,
                    testTag = "settings.show-message-cost",
                )
            }
        }
    }
    item(key = "usage") {
        val colors = Kira.colors
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(Res.string.settings_usage_title),
                style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            KiraCard(
                containerColor = colors.surfaceVariant,
                modifier = Modifier.testTag("settings.usage.card"),
            ) {
                Text(
                    text = stringResource(Res.string.settings_usage_subtitle),
                    style = Kira.typography.caption,
                    color = colors.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    UsageWindowMetric(
                        label = stringResource(Res.string.settings_usage_window_7d),
                        costMicros = state.usage.costMicros7d,
                        calls = state.usage.calls7d,
                        tokens = state.usage.tokens7d,
                        cachedTokens = state.usage.cachedTokens7d,
                        modifier = Modifier.weight(1f),
                    )
                    UsageWindowMetric(
                        label = stringResource(Res.string.settings_usage_window_30d),
                        costMicros = state.usage.costMicros30d,
                        calls = state.usage.calls30d,
                        tokens = state.usage.tokens30d,
                        cachedTokens = state.usage.cachedTokens30d,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (onSetMonthlyBudgetDollars != null) {
                    KiraDivider()
                    Text(
                        text = stringResource(Res.string.settings_usage_budget_label),
                        style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                        color = colors.onSurface,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        listOf<Int?>(null, 10, 25, 50, 100).forEach { limit ->
                            KiraChip(
                                label = if (limit == null) stringResource(Res.string.settings_usage_budget_off) else "$$limit",
                                selected = state.usage.monthlyBudgetDollars == limit,
                                onClick = { onSetMonthlyBudgetDollars(limit) },
                                modifier = Modifier.testTag("settings.budget.${limit ?: "off"}"),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun settingsThinkingEffortLabel(effort: String): String = when (effort.lowercase()) {
    "none" -> stringResource(Res.string.thinking_none)
    "minimal" -> stringResource(Res.string.thinking_minimal)
    "low" -> stringResource(Res.string.thinking_low)
    "medium" -> stringResource(Res.string.thinking_medium)
    "high" -> stringResource(Res.string.thinking_high)
    "xhigh" -> stringResource(Res.string.thinking_xhigh)
    "max" -> stringResource(Res.string.thinking_max)
    else -> effort.replaceFirstChar { it.uppercase() }
}

@Composable
private fun UsageWindowMetric(
    label: String,
    costMicros: Long,
    calls: Int,
    tokens: Long,
    cachedTokens: Long,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
            color = Kira.colors.onSurfaceVariant,
        )
        Text(
            text = formatUsdMicros(costMicros),
            style = Kira.typography.title,
            color = Kira.colors.onSurface,
        )
        Text(
            text = stringResource(
                if (calls == 1) Res.string.settings_usage_call_tokens_one else Res.string.settings_usage_calls_tokens,
                calls,
                formatCompactTokens(tokens),
            ),
            style = Kira.typography.caption,
            color = Kira.colors.onSurfaceVariant,
        )
        if (cachedTokens > 0L) {
            Text(
                text = stringResource(Res.string.settings_usage_cached, formatCompactTokens(cachedTokens)),
                style = Kira.typography.caption,
                color = Kira.colors.primary,
            )
        }
    }
}

private fun formatUsdMicros(micros: Long): String {
    val cents = (micros.coerceAtLeast(0L) + 5_000L) / 10_000L
    val dollars = cents / 100L
    val remCents = (cents % 100L).toString().padStart(2, '0')
    return "$$dollars.$remCents"
}

private fun formatCompactTokens(tokens: Long): String = when {
    tokens >= 1_000_000L -> "${tokens / 1_000_000L}.${(tokens % 1_000_000L) / 100_000L}M"
    tokens >= 1_000L -> "${tokens / 1_000L}.${(tokens % 1_000L) / 100L}k"
    else -> tokens.toString()
}
