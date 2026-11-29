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
import androidx.compose.foundation.lazy.itemsIndexed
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
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraEmptyState
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraPrimaryPillButton
import dev.kira.ui.designsystem.components.KiraSectionHeader
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraVectorIcon
import dev.kira.ui.designsystem.i18n.KiraLanguage
import dev.kira.ui.designsystem.i18n.LocalKiraLanguage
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

/** Clean Today schedule, reminders, and agent activity inbox (T-R1-UI-10). */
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
    val isAr = LocalKiraLanguage.current == KiraLanguage.AR
    Box(
        modifier = modifier.fillMaxSize().testTag("inbox.root"),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .padding(horizontal = KiraSpacing.l, vertical = KiraSpacing.m),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    KiraSectionHeader(
                        title = strings.inboxTitle,
                        subtitle = if (state.reminders.isEmpty()) {
                            if (isAr) "الجدول والتذكيرات وتحديثات مساحات العمل" else "Schedule, reminders, and workspace updates"
                        } else {
                            if (isAr) "${state.reminders.size} تذكيرات مجدولة" else "${state.reminders.size} reminders scheduled"
                        },
                        modifier = Modifier.weight(1f),
                    )
                    KiraPrimaryPillButton(
                        text = strings.addReminder,
                        icon = KiraIconKind.PLUS,
                        onClick = onNewReminder,
                        modifier = Modifier.testTag("inbox.reminder.add"),
                    )
                }
            }

            item {
                KiraCard(
                    modifier = Modifier.testTag("inbox.today"),
                    containerColor = Kira.colors.surfaceVariant,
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
                    if (state.todayCalendarSummary.isEmpty() && state.reminders.isEmpty()) {
                        Text(
                            text = if (isAr) "جدولك فارغ اليوم." else "Your schedule is clear today.",
                            style = Kira.typography.body,
                            color = Kira.colors.onSurfaceVariant,
                        )
                    } else if (state.todayCalendarSummary.isEmpty()) {
                        Text(
                            text = if (isAr) "لديك ${state.reminders.size} تذكيرات نشطة اليوم." else "You have ${state.reminders.size} active reminder(s) today.",
                            style = Kira.typography.body,
                            color = Kira.colors.onSurfaceVariant,
                        )
                    } else {
                        state.todayCalendarSummary.forEach { ev ->
                            Text("• $ev", style = Kira.typography.body, color = Kira.colors.onSurface)
                        }
                    }
                }
            }

            if (state.reminders.isNotEmpty()) {
                item { KiraSectionHeader(if (isAr) "التذكيرات" else "Reminders") }
                itemsIndexed(state.reminders, key = { _, rem -> rem.id }) { idx, rem ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("inbox.reminder.${rem.id}")
                            .padding(vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = rem.title,
                                style = Kira.typography.body.copy(fontWeight = FontWeight.Medium),
                                color = Kira.colors.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            KiraStatusPill(
                                text = rem.state,
                                tone = if (rem.state == "missed") KiraPillTone.DANGER else KiraPillTone.ACCENT,
                                showDot = true,
                            )
                        }
                        Text(rem.whenLabel, style = Kira.typography.caption, color = Kira.colors.onSurfaceVariant)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            KiraButton(if (isAr) "غفوة 15د" else "Snooze 15m", onClick = { onSnoozeReminder(rem.id) }, style = KiraButtonStyle.Secondary)
                            KiraButton(if (isAr) "تم" else "Done", onClick = { onDoneReminder(rem.id) })
                        }
                        if (idx < state.reminders.lastIndex) {
                            Spacer(Modifier.height(4.dp))
                            KiraDivider()
                        }
                    }
                }
            }

            item { KiraSectionHeader(if (isAr) "النشاط" else "Activity") }

            if (state.inboxItems.isEmpty()) {
                item {
                    KiraEmptyState(
                        title = if (isAr) "لا توجد تحديثات جديدة" else "All caught up",
                        subtitle = if (isAr) {
                            "ستظهر هنا مهام الوكلاء المكتملة والتذكيرات الفائتة والتنبيهات."
                        } else {
                            "Finished coding runs, missed reminders, and follow-up nudges will appear here."
                        },
                        icon = KiraIconKind.CHECK,
                    )
                }
            } else {
                itemsIndexed(state.inboxItems, key = { _, item -> item.id }) { idx, item ->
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
                                text = item.title,
                                style = Kira.typography.body.copy(fontWeight = FontWeight.Medium),
                                color = Kira.colors.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            if (item.priority == "high") {
                                KiraStatusPill(if (isAr) "عاجل" else "Urgent", tone = KiraPillTone.DANGER, showDot = true)
                            }
                        }
                        if (item.body.isNotBlank()) {
                            Text(item.body, style = Kira.typography.caption, color = Kira.colors.onSurfaceVariant)
                        }
                        KiraButton(if (isAr) "إخفاء" else "Dismiss", onClick = { onDismissInbox(item.id) }, style = KiraButtonStyle.Secondary)
                        if (idx < state.inboxItems.lastIndex) {
                            Spacer(Modifier.height(4.dp))
                            KiraDivider()
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(8.dp)) }
        }
    }
}
