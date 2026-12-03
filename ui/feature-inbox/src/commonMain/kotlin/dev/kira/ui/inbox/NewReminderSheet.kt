package dev.kira.ui.inbox

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraDatePicker
import dev.kira.ui.designsystem.components.KiraListRow
import dev.kira.ui.designsystem.components.KiraSectionHeader
import dev.kira.ui.designsystem.components.KiraSheet
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.components.KiraTimePicker
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.reminder_date
import dev.kira.ui.designsystem.resources.reminder_failed
import dev.kira.ui.designsystem.resources.reminder_past
import dev.kira.ui.designsystem.resources.reminder_schedule
import dev.kira.ui.designsystem.resources.reminder_time
import dev.kira.ui.designsystem.resources.reminder_title
import dev.kira.ui.designsystem.theme.Kira
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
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
    val initial = remember { (Clock.System.now() + 1.hours).toLocalDateTime(zone) }
    var title by rememberSaveable { mutableStateOf("") }
    // The native date pickers exchange UTC day keys, independent of the reminder's local time zone.
    var day by rememberSaveable { mutableStateOf(initial.date.atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()) }
    var hour by rememberSaveable { mutableStateOf(initial.hour) }
    var minute by rememberSaveable { mutableStateOf(initial.minute) }
    var picker by rememberSaveable { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var past by remember { mutableStateOf(false) }
    val date = Instant.fromEpochMilliseconds(day).toLocalDateTime(TimeZone.UTC).date
    val time = LocalTime(hour, minute)
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    KiraSheet(onDismiss = { if (!saving) onDismiss() }, modifier = Modifier.testTag("inbox.reminder.sheet")) { close ->
        Column(
            modifier = Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            KiraSectionHeader(strings.addReminder)
            KiraTextField(
                value = title,
                onValueChange = { title = it },
                placeholder = stringResource(Res.string.reminder_title),
                singleLine = true,
                enabled = !saving,
                inputModifier = Modifier.testTag("inbox.reminder.title"),
            )
            KiraListRow(
                title = stringResource(Res.string.reminder_date),
                subtitle = date.toString(),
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
                }, modifier = Modifier.horizontalScroll(rememberScrollState()).width(360.dp))
            }
            KiraListRow(
                title = stringResource(Res.string.reminder_time),
                subtitle = "$time · ${zone.id}",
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
                })
            }
            if (failed || past) {
                Text(stringResource(if (past) Res.string.reminder_past else Res.string.reminder_failed), color = Kira.colors.danger)
            }
            KiraButton(
                text = stringResource(Res.string.reminder_schedule),
                enabled = title.isNotBlank() && !saving,
                busy = saving,
                modifier = Modifier.testTag("inbox.reminder.save"),
                onClick = {
                    val due = LocalDateTime(date, time)
                    past = due.toInstant(zone) <= Clock.System.now()
                    if (!past && !saving) {
                        saving = true
                        failed = false
                        focus.clearFocus()
                        scope.launch {
                            try {
                                if (onSave(title.trim(), due.toString(), zone.id)) close() else failed = true
                            } finally {
                                saving = false
                            }
                        }
                    }
                },
            )
            KiraButton(strings.cancel, onClick = close, enabled = !saving, style = KiraButtonStyle.Secondary)
        }
    }
}
