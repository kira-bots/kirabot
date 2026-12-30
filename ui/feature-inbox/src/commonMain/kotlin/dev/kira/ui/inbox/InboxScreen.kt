@file:OptIn(ExperimentalLayoutApi::class)

package dev.kira.ui.inbox

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraEmptyState
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraPlainIconButton
import dev.kira.ui.designsystem.components.KiraPrimaryPillButton
import dev.kira.ui.kit.components.KiraSectionActionHeader
import dev.kira.ui.designsystem.components.KiraSectionHeader
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.LocalKiraOverlayInsets
import dev.kira.ui.designsystem.components.KiraVectorIcon
import dev.kira.ui.designsystem.components.formatReminderDueLabel
import dev.kira.ui.designsystem.components.normalizeReminderDueString
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.reminder_state_scheduled
import dev.kira.ui.designsystem.resources.reminder_state_snoozed
import dev.kira.ui.designsystem.resources.reminder_state_delivered
import dev.kira.ui.designsystem.resources.reminder_state_done
import dev.kira.ui.designsystem.resources.reminder_state_missed
import dev.kira.ui.designsystem.resources.reminder_state_cancelled
import dev.kira.ui.designsystem.resources.activity
import dev.kira.ui.designsystem.resources.all_caught_up
import dev.kira.ui.designsystem.resources.inbox_action_denied_fmt
import dev.kira.ui.designsystem.resources.inbox_commitment_reminder_prompt
import dev.kira.ui.designsystem.resources.inbox_dismiss_named
import dev.kira.ui.designsystem.resources.inbox_recent_actions
import dev.kira.ui.designsystem.resources.inbox_status_denied
import dev.kira.ui.designsystem.resources.inbox_status_succeeded
import dev.kira.ui.designsystem.resources.inbox_status_unknown
import dev.kira.ui.designsystem.resources.done
import dev.kira.ui.designsystem.resources.finished_coding_runs_missed_reminders_and
import dev.kira.ui.designsystem.resources.reminders_today_count
import dev.kira.ui.designsystem.resources.reminders_scheduled_count
import dev.kira.ui.designsystem.resources.reminders
import dev.kira.ui.designsystem.resources.schedule_reminders_and_workspace_updates
import dev.kira.ui.designsystem.resources.snooze_15m
import dev.kira.ui.designsystem.resources.urgent
import dev.kira.ui.designsystem.resources.worklog_tool_failed
import dev.kira.ui.designsystem.resources.your_schedule_is_clear_today
import dev.kira.ui.kit.theme.Kira
import dev.kira.ui.kit.theme.KiraSpacing
import kotlinx.datetime.LocalDateTime
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

@Immutable
data class ReminderUi(
    val id: String,
    val title: String,
    val whenLabel: String,
    val state: String,
)

@Immutable
data class InboxItemUi(
    val id: String,
    val kind: String,
    val title: String,
    val body: String,
    val priority: String,
)

@Immutable
data class ActivityLogUi(
    val id: String,
    val title: String,
    val detail: String,
    val status: String,
)

@Immutable
data class InboxScreenState(
    val todayCalendarSummary: List<String> = emptyList(),
    val reminders: List<ReminderUi> = emptyList(),
    val inboxItems: List<InboxItemUi> = emptyList(),
    val upcomingReminderCount: Int = 0,
    val recentActivity: List<ActivityLogUi> = emptyList(),
) {
    /** Reminders still to fire, at any time: the Reminders header's count (#135). Completed ones are not counted. */
    val scheduledReminderCount: Int get() = reminders.count { it.state == "scheduled" || it.state == "snoozed" }
}

/** Clean Today schedule, reminders, and agent activity inbox (T-R1-UI-10). */
@Composable
fun InboxScreen(
    state: InboxScreenState,
    onNewReminder: suspend (title: String, localIso: String, zoneId: String) -> Boolean,
    onSnoozeReminder: (String) -> Unit,
    onDoneReminder: (String) -> Unit,
    onDismissInbox: (String) -> Unit,
    modifier: Modifier = Modifier,
    showHeaderTitle: Boolean = true,
) {
    val strings = LocalKiraStrings.current
    var editing by rememberSaveable { mutableStateOf(false) }
    val scheduled = state.scheduledReminderCount
    val overlay = LocalKiraOverlayInsets.current
    Box(
        modifier = modifier.fillMaxSize().testTag("inbox.root"),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            modifier = Modifier
                .widthIn(max = 760.dp)
                .fillMaxSize(),
            contentPadding = PaddingValues(
                start = KiraSpacing.l,
                end = KiraSpacing.l,
                top = overlay.calculateTopPadding() + KiraSpacing.m,
                bottom = overlay.calculateBottomPadding() + KiraSpacing.l,
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "inbox.header", contentType = "header") {
                val subtitleText = if (scheduled == 0) {
                    stringResource(Res.string.schedule_reminders_and_workspace_updates)
                } else {
                    pluralStringResource(Res.plurals.reminders_scheduled_count, scheduled, scheduled)
                }
                if (showHeaderTitle) {
                    KiraSectionActionHeader(
                        title = strings.inboxTitle,
                        subtitle = subtitleText,
                    ) {
                        KiraPrimaryPillButton(
                            text = strings.addReminder,
                            icon = KiraIconKind.PLUS,
                            onClick = { editing = true },
                            modifier = Modifier.testTag("inbox.reminder.add"),
                        )
                    }
                } else {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = subtitleText,
                            style = Kira.typography.body,
                            color = Kira.colors.onSurfaceVariant,
                        )
                        KiraPrimaryPillButton(
                            text = strings.addReminder,
                            icon = KiraIconKind.PLUS,
                            onClick = { editing = true },
                            modifier = Modifier.testTag("inbox.reminder.add"),
                        )
                    }
                }
            }

            item(key = "inbox.today", contentType = "today-card") {
                KiraCard(
                    modifier = Modifier.testTag("inbox.today"),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        KiraVectorIcon(kind = KiraIconKind.CLOCK, tint = Kira.colors.primary, size = 16.dp)
                        Text(
                            text = strings.todayTitle,
                            style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                            color = Kira.colors.onSurface,
                        )
                    }
                    if (state.todayCalendarSummary.isEmpty() && state.upcomingReminderCount == 0) {
                        Text(
                            text = stringResource(Res.string.your_schedule_is_clear_today),
                            style = Kira.typography.body,
                            color = Kira.colors.onSurfaceVariant,
                        )
                    }
                    if (state.upcomingReminderCount > 0) {
                        Text(
                            text = pluralStringResource(Res.plurals.reminders_today_count, state.upcomingReminderCount, state.upcomingReminderCount),
                            style = Kira.typography.body,
                            color = Kira.colors.onSurfaceVariant,
                        )
                    }
                    state.todayCalendarSummary.forEach { ev ->
                        Text(
                            text = "• $ev",
                            style = Kira.typography.body.copy(textDirection = TextDirection.Content),
                            color = Kira.colors.onSurface,
                        )
                    }
                }
            }

            if (state.reminders.isNotEmpty()) {
                item(key = "inbox.reminders.header", contentType = "section-header") { KiraSectionHeader(stringResource(Res.string.reminders)) }
                itemsIndexed(
                    items = state.reminders,
                    key = { _, rem -> "rem:${rem.id}" },
                    contentType = { _, _ -> "reminder-card" },
                ) { _, rem ->
                    val layoutStartAlign = if (LocalLayoutDirection.current == LayoutDirection.Rtl) TextAlign.Right else TextAlign.Left
                    KiraCard(modifier = Modifier.testTag("inbox.reminder.${rem.id}")) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = rem.title,
                                style = Kira.typography.body.copy(
                                    fontWeight = FontWeight.Medium,
                                    textDirection = TextDirection.Content,
                                ),
                                color = Kira.colors.onSurface,
                                textAlign = layoutStartAlign,
                                modifier = Modifier.weight(1f),
                            )
                            KiraStatusPill(
                                text = reminderStateLabel(rem.state),
                                tone = if (rem.state == "missed") KiraPillTone.DANGER else KiraPillTone.ACCENT,
                                showDot = true,
                            )
                        }
                        val due = remember(rem.whenLabel) { runCatching { LocalDateTime.parse(rem.whenLabel) }.getOrNull() }
                        val whenLabel = if (due != null) {
                            formatReminderDueLabel(reminderDateLabel(due.date), reminderTimeLabel(due.time))
                        } else {
                            normalizeReminderDueString(rem.whenLabel)
                        }
                        Text(
                            text = whenLabel,
                            style = Kira.typography.caption.copy(
                                textDirection = if (due != null) TextDirection.Content else TextDirection.Ltr,
                            ),
                            color = Kira.colors.onSurfaceVariant,
                        )
                        if (rem.state != "done" && rem.state != "cancelled") {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                itemVerticalAlignment = Alignment.CenterVertically,
                            ) {
                                KiraButton(
                                    text = stringResource(Res.string.snooze_15m),
                                    icon = KiraIconKind.CLOCK,
                                    onClick = { onSnoozeReminder(rem.id) },
                                    style = KiraButtonStyle.Secondary,
                                )
                                KiraPrimaryPillButton(
                                    text = stringResource(Res.string.done),
                                    icon = KiraIconKind.CHECK,
                                    onClick = { onDoneReminder(rem.id) },
                                )
                            }
                        }
                    }
                }
            }

            item(key = "inbox.activity.header", contentType = "section-header") { KiraSectionHeader(stringResource(Res.string.activity)) }

            if (state.inboxItems.isEmpty()) {
                item(key = "inbox.empty", contentType = "empty") {
                    KiraEmptyState(
                        title = stringResource(Res.string.all_caught_up),
                        subtitle = stringResource(Res.string.finished_coding_runs_missed_reminders_and),
                        icon = KiraIconKind.CHECK,
                    )
                }
            } else {
                itemsIndexed(
                    items = state.inboxItems,
                    key = { _, item -> "item:${item.id}" },
                    contentType = { _, _ -> "inbox-item" },
                ) { idx, item ->
                    val layoutStartAlign = if (LocalLayoutDirection.current == LayoutDirection.Rtl) TextAlign.Right else TextAlign.Left
                    val displayTitle = localizeInboxText(item.title)
                    val displayBody = localizeInboxText(item.body)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("inbox.item.${item.id}")
                            .padding(vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = displayTitle,
                                style = Kira.typography.body.copy(
                                    fontWeight = FontWeight.Medium,
                                    textDirection = TextDirection.Content,
                                ),
                                color = Kira.colors.onSurface,
                                textAlign = layoutStartAlign,
                                modifier = Modifier.weight(1f),
                            )
                            val dismissBg = if (Kira.colors.isDark) Kira.colors.surfaceVariant else Kira.colors.surfaceElevated
                            val dismissBorder = if (!Kira.colors.isDark) {
                                Modifier.border(1.dp, Kira.colors.outline.copy(alpha = 0.25f), CircleShape)
                            } else {
                                Modifier
                            }
                            KiraPlainIconButton(
                                contentDescription = stringResource(Res.string.inbox_dismiss_named, displayTitle),
                                onClick = { onDismissInbox(item.id) },
                                modifier = Modifier
                                    .size(44.dp)
                                    .testTag("inbox.dismiss.${item.id}"),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(32.dp)
                                        .background(dismissBg, CircleShape)
                                        .then(dismissBorder),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    KiraVectorIcon(
                                        kind = KiraIconKind.CLOSE,
                                        tint = Kira.colors.onSurfaceVariant,
                                        size = 16.dp,
                                    )
                                }
                            }
                        }
                        if (item.priority == "high") {
                            KiraStatusPill(stringResource(Res.string.urgent), tone = KiraPillTone.DANGER, showDot = true)
                        }
                        if (displayBody.isNotBlank()) {
                            Text(
                                text = displayBody,
                                style = Kira.typography.caption.copy(textDirection = TextDirection.Content),
                                color = Kira.colors.onSurfaceVariant,
                                textAlign = layoutStartAlign,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (idx < state.inboxItems.lastIndex) {
                            Spacer(Modifier.height(4.dp))
                            KiraDivider()
                        }
                    }
                }
            }

            if (state.recentActivity.isNotEmpty()) {
                item(key = "inbox.recent.header", contentType = "section-header") {
                    KiraSectionHeader(stringResource(Res.string.inbox_recent_actions))
                }
                itemsIndexed(
                    items = state.recentActivity,
                    key = { _, entry -> "act:${entry.id}" },
                    contentType = { _, _ -> "activity-log" },
                ) { idx, entry ->
                    val layoutStartAlign = if (LocalLayoutDirection.current == LayoutDirection.Rtl) TextAlign.Right else TextAlign.Left
                    val displayTitle = localizeInboxText(entry.title)
                    val displayDetail = localizeInboxText(entry.detail)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("inbox.activity.${entry.id}")
                            .padding(vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = displayTitle,
                                style = Kira.typography.body.copy(
                                    fontWeight = FontWeight.Medium,
                                    textDirection = TextDirection.Content,
                                ),
                                color = Kira.colors.onSurface,
                                textAlign = layoutStartAlign,
                                modifier = Modifier.weight(1f),
                            )
                            KiraStatusPill(
                                text = activityStatusLabel(entry.status),
                                tone = when (entry.status.lowercase()) {
                                    "failed", "denied", "outcome_unknown" -> KiraPillTone.DANGER
                                    "succeeded", "reconciled_succeeded" -> KiraPillTone.SUCCESS
                                    else -> KiraPillTone.NEUTRAL
                                },
                                showDot = true,
                            )
                        }
                        if (displayDetail.isNotBlank()) {
                            Text(
                                text = displayDetail,
                                style = Kira.typography.caption.copy(textDirection = TextDirection.Content),
                                color = Kira.colors.onSurfaceVariant,
                                textAlign = layoutStartAlign,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (idx < state.recentActivity.lastIndex) {
                            Spacer(Modifier.height(4.dp))
                            KiraDivider()
                        }
                    }
                }
            }

            item(key = "inbox.footer", contentType = "spacer") { Spacer(Modifier.height(8.dp)) }
        }
    }
    if (editing) NewReminderSheet(onSave = onNewReminder, onDismiss = { editing = false })
}

@Composable
private fun reminderStateLabel(state: String): String = when (state) {
    "scheduled" -> stringResource(Res.string.reminder_state_scheduled)
    "snoozed" -> stringResource(Res.string.reminder_state_snoozed)
    "delivered" -> stringResource(Res.string.reminder_state_delivered)
    "done" -> stringResource(Res.string.reminder_state_done)
    "missed" -> stringResource(Res.string.reminder_state_missed)
    "cancelled" -> stringResource(Res.string.reminder_state_cancelled)
    else -> state
}

@Composable
private fun activityStatusLabel(status: String): String = when (status.lowercase()) {
    "succeeded", "reconciled_succeeded" -> stringResource(Res.string.inbox_status_succeeded)
    "denied" -> stringResource(Res.string.inbox_status_denied)
    "outcome_unknown" -> stringResource(Res.string.inbox_status_unknown)
    "failed" -> stringResource(Res.string.worklog_tool_failed)
    else -> status.replace('_', ' ').replaceFirstChar { it.uppercase() }
}

@Composable
private fun localizeInboxText(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return raw
    if (trimmed.equals("Want a reminder for this commitment?", ignoreCase = true)) {
        return stringResource(Res.string.inbox_commitment_reminder_prompt)
    }
    val deniedPrefix = "Action denied:"
    if (trimmed.startsWith(deniedPrefix, ignoreCase = true)) {
        val action = trimmed.substring(deniedPrefix.length).trim()
        if (action.isNotEmpty()) {
            return stringResource(Res.string.inbox_action_denied_fmt, action)
        }
    }
    return raw
}
