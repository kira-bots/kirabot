package dev.kira.ui.inbox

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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraEmptyState
import dev.kira.ui.designsystem.components.KiraHeroPillButton
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraSectionHeader
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraVectorIcon
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraSpacing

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
data class InboxScreenState(
    val todayCalendarSummary: List<String> = emptyList(),
    val reminders: List<ReminderUi> = emptyList(),
    val inboxItems: List<InboxItemUi> = emptyList(),
)

/** Glassmorphic Today card, reminders list with snooze/done, and actionable activity inbox (T-R1-UI-10). */
@Composable
fun InboxScreen(
    state: InboxScreenState,
    onNewReminder: () -> Unit,
    onSnoozeReminder: (String) -> Unit,
    onDoneReminder: (String) -> Unit,
    onDismissInbox: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalKiraStrings.current
    Box(
        modifier = modifier.fillMaxSize().testTag("inbox.root"),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 820.dp)
                .padding(horizontal = KiraSpacing.l, vertical = KiraSpacing.m),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    KiraSectionHeader(
                        strings.inboxTitle,
                        subtitle = "Today schedule, local reminders, and T3 agent updates",
                        icon = KiraIconKind.INBOX,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        KiraStatusPill(
                            text = "${state.reminders.size} reminders",
                            tone = if (state.reminders.isNotEmpty()) KiraPillTone.ACCENT else KiraPillTone.NEUTRAL,
                            showDot = state.reminders.isNotEmpty(),
                        )
                        KiraHeroPillButton(
                            text = strings.addReminder,
                            icon = KiraIconKind.PLUS,
                            onClick = onNewReminder,
                            modifier = Modifier.testTag("inbox.reminder.add"),
                        )
                    }
                }
            }
            item {
                KiraCard(
                    modifier = Modifier.testTag("inbox.today"),
                    borderColor = Kira.colors.accent.copy(alpha = 0.25f),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        KiraVectorIcon(kind = KiraIconKind.CLOCK, tint = Kira.colors.accent, size = 18.dp)
                        Text(strings.todayTitle, style = Kira.typography.title.copy(fontWeight = FontWeight.Bold), color = Kira.colors.onSurface)
                    }
                    if (state.todayCalendarSummary.isEmpty() && state.reminders.isEmpty()) {
                        Text("Your schedule is clear today.", style = Kira.typography.body, color = Kira.colors.onSurfaceVariant)
                    } else {
                        state.todayCalendarSummary.forEach { ev ->
                            Text("• $ev", style = Kira.typography.body, color = Kira.colors.onSurface)
                        }
                    }
                }
            }
            if (state.reminders.isNotEmpty()) {
                item { KiraSectionHeader("Reminders") }
                items(state.reminders, key = { it.id }) { rem ->
                    KiraCard(modifier = Modifier.testTag("inbox.reminder.${rem.id}")) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(rem.title, style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold), color = Kira.colors.onSurface)
                            KiraStatusPill(
                                rem.state,
                                tone = if (rem.state == "missed") KiraPillTone.DANGER else KiraPillTone.ACCENT,
                                showDot = true,
                            )
                        }
                        Text(rem.whenLabel, style = Kira.typography.caption, color = Kira.colors.onSurfaceVariant)
                        Row(horizontalArrangement = Arrangement.spacedBy(KiraSpacing.s)) {
                            KiraButton("Snooze 15m", onClick = { onSnoozeReminder(rem.id) }, style = KiraButtonStyle.Secondary)
                            KiraButton("Done", onClick = { onDoneReminder(rem.id) })
                        }
                    }
                }
            }
            item { KiraSectionHeader("Activity") }
            if (state.inboxItems.isEmpty()) {
                item {
                    KiraEmptyState(
                        title = "Inbox is clear",
                        subtitle = "T3 thread completions, missed reminders, and opt-in commitment nudges appear here.",
                        icon = KiraIconKind.CHECK,
                    )
                }
            } else {
                items(state.inboxItems, key = { it.id }) { item ->
                    KiraCard(modifier = Modifier.testTag("inbox.item.${item.id}")) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(item.title, style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold), color = Kira.colors.onSurface)
                            if (item.priority == "high") KiraStatusPill("Urgent", tone = KiraPillTone.DANGER, showDot = true)
                        }
                        if (item.body.isNotBlank()) {
                            Text(item.body, style = Kira.typography.body, color = Kira.colors.onSurfaceVariant)
                        }
                        KiraButton("Dismiss", onClick = { onDismissInbox(item.id) }, style = KiraButtonStyle.Secondary)
                    }
                }
            }
            item { Spacer(Modifier.height(8.dp)) }
        }
    }
}
