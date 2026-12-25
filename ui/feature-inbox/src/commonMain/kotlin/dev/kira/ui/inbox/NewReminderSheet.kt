@file:OptIn(ExperimentalLayoutApi::class)

package dev.kira.ui.inbox

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraDatePicker
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraListRow
import dev.kira.ui.designsystem.components.KiraSheet
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.components.KiraTimePicker
import dev.kira.ui.designsystem.i18n.KiraLanguage
import dev.kira.ui.designsystem.i18n.LocalKiraLanguage
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.close
import dev.kira.ui.designsystem.resources.reminder_date
import dev.kira.ui.designsystem.resources.reminder_in_hour
import dev.kira.ui.designsystem.resources.reminder_tomorrow_morning
import dev.kira.ui.designsystem.resources.reminder_date_label
import dev.kira.ui.designsystem.resources.reminder_months
import dev.kira.ui.designsystem.resources.reminder_failed
import dev.kira.ui.designsystem.resources.reminder_past
import dev.kira.ui.designsystem.resources.reminder_schedule
import dev.kira.ui.designsystem.resources.reminder_time
import dev.kira.ui.designsystem.resources.reminder_title
import dev.kira.ui.designsystem.theme.Kira
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.plus
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import org.jetbrains.compose.resources.stringArrayResource
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

@OptIn(ExperimentalTime::class)
@Composable
internal fun NewReminderSheet(onSave: suspend (String, String, String) -> Boolean, onDismiss: () -> Unit) {
    val strings = LocalKiraStrings.current
    val zone = remember { TimeZone.currentSystemDefault() }
    val openedAt = remember { Clock.System.now() }
    val initial = remember { (openedAt + 1.hours).toLocalDateTime(zone) }
    val tomorrow = remember { openedAt.toLocalDateTime(zone).date.plus(1, DateTimeUnit.DAY) }
    var title by rememberSaveable { mutableStateOf("") }
    // The native date pickers exchange UTC day keys, independent of the reminder's local time zone.
    var day by rememberSaveable { mutableStateOf(initial.date.atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()) }
    var hour by rememberSaveable { mutableStateOf(initial.hour) }
    var minute by rememberSaveable { mutableStateOf(initial.minute) }
    var picker by rememberSaveable { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    var past by remember { mutableStateOf(false) }
    val date = Instant.fromEpochMilliseconds(day).toLocalDateTime(TimeZone.UTC).date
    val time = LocalTime(hour, minute)
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    KiraSheet(
        onDismiss = { if (!saving || saved) onDismiss() },
        canDismiss = !saving || saved,
        modifier = Modifier.testTag("inbox.reminder.sheet"),
    ) { close ->
        Column(
            modifier = Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = strings.addReminder,
                    style = Kira.typography.title,
                    color = Kira.colors.onSurface,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                KiraCircleIconButton(
                    icon = KiraIconKind.CLOSE,
                    contentDescriptionText = stringResource(Res.string.close),
                    onClick = close,
                    enabled = !saving,
                    sizeDp = 34,
                )
            }
            KiraTextField(
                value = title,
                onValueChange = { title = it },
                placeholder = stringResource(Res.string.reminder_title),
                singleLine = true,
                enabled = !saving,
                inputModifier = Modifier.testTag("inbox.reminder.title"),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                KiraChip(
                    label = stringResource(Res.string.reminder_in_hour),
                    selected = date == initial.date && hour == initial.hour && minute == initial.minute,
                    onClick = {
                        if (!saving) {
                            day = initial.date.atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()
                            hour = initial.hour
                            minute = initial.minute
                            past = false
                            picker = null
                            focus.clearFocus()
                        }
                    },
                    modifier = Modifier.testTag("inbox.reminder.oneHour"),
                )
                KiraChip(
                    label = stringResource(Res.string.reminder_tomorrow_morning),
                    selected = date == tomorrow && hour == 9 && minute == 0,
                    onClick = {
                        if (!saving) {
                            day = tomorrow.atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()
                            hour = 9
                            minute = 0
                            past = false
                            picker = null
                            focus.clearFocus()
                        }
                    },
                    modifier = Modifier.testTag("inbox.reminder.tomorrow"),
                )
            }
            KiraListRow(
                title = stringResource(Res.string.reminder_date),
                subtitle = reminderDateLabel(date),
                onClick = {
                    if (!saving) {
                        focus.clearFocus()
                        picker = if (picker == "date") null else "date"
                    }
                },
                modifier = Modifier.testTag("inbox.reminder.date"),
            )
            if (picker == "date") {
                KiraDatePicker(day, { selected ->
                    if (selected != null) day = selected
                    past = false
                }, modifier = Modifier.widthIn(max = 360.dp).fillMaxWidth().testTag("inbox.reminder.calendar"))
            }
            KiraListRow(
                title = stringResource(Res.string.reminder_time),
                subtitle = "${reminderTimeLabel(time)} · ${displayZoneLabel(zone.id)}",
                onClick = {
                    if (!saving) {
                        focus.clearFocus()
                        picker = if (picker == "time") null else "time"
                    }
                },
                modifier = Modifier.testTag("inbox.reminder.time"),
            )
            if (picker == "time") {
                KiraTimePicker(hour, minute, true, { h, m ->
                    hour = h
                    minute = m
                    past = false
                }, modifier = Modifier.testTag("inbox.reminder.clock"))
            }
            if (failed || past) {
                Text(stringResource(if (past) Res.string.reminder_past else Res.string.reminder_failed), color = Kira.colors.danger)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                KiraButton(
                    text = strings.cancel,
                    onClick = close,
                    enabled = !saving,
                    style = KiraButtonStyle.Secondary,
                    modifier = Modifier.weight(1f).heightIn(min = 42.dp).testTag("inbox.reminder.cancel"),
                )
                KiraButton(
                    text = stringResource(Res.string.reminder_schedule),
                    enabled = title.isNotBlank() && !saving,
                    busy = saving,
                    modifier = Modifier.weight(1f).heightIn(min = 42.dp).testTag("inbox.reminder.save"),
                    onClick = {
                        val due = LocalDateTime(date, time)
                        past = due.toInstant(zone) <= Clock.System.now()
                        if (!past && !saving) {
                            saving = true
                            failed = false
                            focus.clearFocus()
                            scope.launch {
                                try {
                                    saved = onSave(title.trim(), due.toString(), zone.id)
                                    if (saved) close() else failed = true
                                } catch (cancel: CancellationException) {
                                    throw cancel
                                } catch (_: Exception) {
                                    failed = true
                                } finally {
                                    if (!saved) saving = false
                                }
                            }
                        }
                    },
                )
            }
        }
    }
}

@Composable
internal fun reminderDateLabel(date: LocalDate): String {
    val months = stringArrayResource(Res.array.reminder_months)
    val language = LocalKiraLanguage.current
    return stringResource(
        Res.string.reminder_date_label,
        months[date.month.ordinal],
        date.day.toString().digits(language),
        date.year.toString().digits(language),
    )
}

@Composable
internal fun reminderTimeLabel(time: LocalTime): String {
    val hours = time.hour.toString().padStart(2, '0')
    val minutes = time.minute.toString().padStart(2, '0')
    return "$hours:$minutes".digits(LocalKiraLanguage.current)
}

private fun String.digits(language: KiraLanguage): String {
    if (language != KiraLanguage.AR) return this
    return map { if (it in '0'..'9') '٠' + (it - '0') else it }.joinToString("")
}

private fun displayZoneLabel(zoneId: String): String = when (zoneId) {
    "Etc/UTC", "Etc/GMT", "UTC", "GMT", "Z" -> "UTC"
    else -> zoneId
}
