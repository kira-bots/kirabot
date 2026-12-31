@file:OptIn(ExperimentalLayoutApi::class)

package dev.kira.ui.memory

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraSheet
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.kit.components.kiraWindowSemantics
import dev.kira.ui.designsystem.i18n.KiraLanguage
import dev.kira.ui.designsystem.i18n.LocalKiraLanguage
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.i18n.localizedSpaceName
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.memory_confidence_fmt
import dev.kira.ui.designsystem.resources.memory_detail_close
import kotlin.math.roundToInt
import dev.kira.ui.designsystem.resources.memory_detail_date_time
import dev.kira.ui.designsystem.resources.memory_detail_edit
import dev.kira.ui.designsystem.resources.memory_detail_history
import dev.kira.ui.designsystem.resources.memory_detail_load_failed
import dev.kira.ui.designsystem.resources.memory_detail_loading
import dev.kira.ui.designsystem.resources.memory_detail_no_history
import dev.kira.ui.designsystem.resources.memory_detail_no_sources
import dev.kira.ui.designsystem.resources.active
import dev.kira.ui.designsystem.resources.memory_reason_user_edit
import dev.kira.ui.designsystem.resources.memory_detail_open_chat
import dev.kira.ui.designsystem.resources.memory_detail_open_source
import dev.kira.ui.designsystem.resources.memory_detail_pinned
import dev.kira.ui.designsystem.resources.memory_detail_recorded
import dev.kira.ui.designsystem.resources.memory_detail_sources
import dev.kira.ui.designsystem.resources.memory_detail_space
import dev.kira.ui.designsystem.resources.memory_detail_title
import dev.kira.ui.designsystem.resources.memory_detail_unavailable
import dev.kira.ui.designsystem.resources.memory_detail_updated
import dev.kira.ui.designsystem.resources.memory_detail_value
import dev.kira.ui.designsystem.resources.memory_edit_blank
import dev.kira.ui.designsystem.resources.memory_edit_failed
import dev.kira.ui.designsystem.resources.memory_edit_not_found
import dev.kira.ui.designsystem.resources.memory_edit_outside_space
import dev.kira.ui.designsystem.resources.memory_edit_save
import dev.kira.ui.designsystem.resources.memory_edit_title
import dev.kira.ui.designsystem.resources.memory_history_at
import dev.kira.ui.designsystem.resources.memory_history_by_kira
import dev.kira.ui.designsystem.resources.memory_history_by_you
import dev.kira.ui.designsystem.resources.memory_history_changed
import dev.kira.ui.designsystem.resources.memory_history_confirmed
import dev.kira.ui.designsystem.resources.memory_history_created
import dev.kira.ui.designsystem.resources.memory_history_edited
import dev.kira.ui.designsystem.resources.memory_history_retracted
import dev.kira.ui.designsystem.resources.memory_history_superseded
import dev.kira.ui.designsystem.resources.memory_history_updated
import dev.kira.ui.designsystem.resources.memory_reason_confirmed
import dev.kira.ui.designsystem.resources.memory_reason_conflict
import dev.kira.ui.designsystem.resources.memory_reason_newer
import dev.kira.ui.designsystem.resources.memory_reason_preference
import dev.kira.ui.designsystem.resources.memory_reason_replaced
import dev.kira.ui.designsystem.resources.memory_reason_uncertain
import dev.kira.ui.designsystem.resources.reminder_date_label
import dev.kira.ui.designsystem.resources.reminder_months
import dev.kira.ui.designsystem.resources.retry
import dev.kira.ui.designsystem.resources.sensitive
import dev.kira.ui.kit.theme.Kira
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringArrayResource
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Instant

@Composable
internal fun MemoryDetailSheet(
    memoryId: String,
    readDetail: suspend (String) -> MemoryDetailUi?,
    onEditMemory: suspend (String, String) -> MemoryEditResult,
    onOpenSource: (String, String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var readAttempt by remember { mutableIntStateOf(0) }
    var detail by remember { mutableStateOf<MemoryDetailUi?>(null) }
    var notice by remember { mutableStateOf<StringResource?>(Res.string.memory_detail_loading) }
    var editing by remember { mutableStateOf(false) }
    var showingContent by remember { mutableStateOf(true) }
    // NativeCmpKit can keep the sheet's composition alive during dismissal. The host owns the save job.
    val scope = rememberCoroutineScope()
    DisposableEffect(Unit) {
        onDispose {
            showingContent = false
            detail = null
        }
    }

    LaunchedEffect(readAttempt) {
        try {
            val loaded = readDetail(memoryId)?.takeIf { it.id == memoryId && (it.status == "active" || it.status == "pending_confirmation") }
            currentCoroutineContext().ensureActive()
            detail = loaded
            notice = if (loaded == null) Res.string.memory_detail_unavailable else null
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            notice = Res.string.memory_detail_load_failed
        }
    }

    val dismiss: () -> Unit = {
        showingContent = false
        detail = null
        onDismiss()
    }
    KiraSheet(onDismiss = dismiss, modifier = Modifier.testTag("memory.detail.sheet"), preferHalfHeight = false) {
        if (!showingContent) return@KiraSheet
        key(editing) {
            Column(
                modifier = Modifier
                    .kiraWindowSemantics()
                    .fillMaxWidth()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .testTag("memory.detail.scroll"),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val currentDetail = detail
                if (editing && currentDetail != null) {
                    MemoryValueEditor(
                        detail = currentDetail,
                        scope = scope,
                        onSave = { onEditMemory(memoryId, it) },
                        onCancel = { editing = false },
                        onAccepted = { result ->
                            if (result == MemoryEditResult.SAVED) {
                                detail = null
                                notice = Res.string.memory_detail_loading
                                readAttempt++
                            }
                            editing = false
                        },
                    )
                } else {
                    DetailHeading(stringResource(Res.string.memory_detail_title))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (currentDetail != null) {
                            KiraButton(
                                text = stringResource(Res.string.memory_detail_edit),
                                onClick = { editing = true },
                                modifier = Modifier.testTag("memory.detail.edit"),
                            )
                        }
                        KiraButton(
                            text = stringResource(Res.string.memory_detail_close),
                            onClick = dismiss,
                            style = KiraButtonStyle.Secondary,
                            modifier = Modifier.testTag("memory.detail.close"),
                        )
                    }

                    if (currentDetail != null) {
                        MemoryDetailContent(currentDetail) { chatId, messageId ->
                            if (showingContent) {
                                dismiss()
                                onOpenSource(chatId, messageId)
                            }
                        }
                    } else {
                        val message = notice
                        val failed = message == Res.string.memory_detail_load_failed
                        message?.let { DetailNotice(it, error = failed) }
                        if (failed) {
                            KiraButton(
                                text = stringResource(Res.string.retry),
                                onClick = {
                                    notice = Res.string.memory_detail_loading
                                    readAttempt++
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MemoryValueEditor(
    detail: MemoryDetailUi,
    scope: CoroutineScope,
    onSave: suspend (String) -> MemoryEditResult,
    onCancel: () -> Unit,
    onAccepted: (MemoryEditResult) -> Unit,
) {
    val originalSentence = detail.displayText.ifBlank { detail.value }
    var draft by remember { mutableStateOf(originalSentence) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<StringResource?>(null) }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    DisposableEffect(Unit) {
        onDispose {
            draft = ""
            focus.clearFocus(force = true)
            keyboard?.hide()
        }
    }

    DetailHeading(stringResource(Res.string.memory_edit_title))
    if (detail.status == "pending_confirmation") {
        KiraStatusPill(LocalKiraStrings.current.memoryPendingTitle, tone = KiraPillTone.WARNING)
    }
    KiraTextField(
        value = draft,
        onValueChange = {
            draft = it
            error = null
        },
        placeholder = stringResource(Res.string.memory_detail_value),
        enabled = !saving,
        inputModifier = Modifier.testTag("memory.edit.value"),
    )
    error?.let { DetailNotice(it, Modifier.testTag("memory.edit.error"), error = true) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        KiraButton(
            text = stringResource(Res.string.memory_edit_save),
            onClick = {
                if (!saving) {
                    if (draft == originalSentence) {
                        onAccepted(MemoryEditResult.UNCHANGED)
                        return@KiraButton
                    }
                    val submitted = draft
                    saving = true
                    error = null
                    focus.clearFocus()
                    keyboard?.hide()
                    scope.launch {
                        val result = try {
                            onSave(submitted)
                        } catch (cancel: CancellationException) {
                            throw cancel
                        } catch (_: Exception) {
                            MemoryEditResult.FAILED
                        } finally {
                            saving = false
                        }
                        currentCoroutineContext().ensureActive()
                        when (result) {
                            MemoryEditResult.SAVED, MemoryEditResult.UNCHANGED -> onAccepted(result)
                            MemoryEditResult.BLANK -> error = Res.string.memory_edit_blank
                            MemoryEditResult.NOT_FOUND -> error = Res.string.memory_edit_not_found
                            MemoryEditResult.OUTSIDE_SPACE -> error = Res.string.memory_edit_outside_space
                            MemoryEditResult.FAILED -> error = Res.string.memory_edit_failed
                        }
                    }
                }
            },
            busy = saving,
            modifier = Modifier.testTag("memory.edit.save"),
        )
        KiraButton(
            text = LocalKiraStrings.current.cancel,
            onClick = onCancel,
            enabled = !saving,
            style = KiraButtonStyle.Secondary,
            modifier = Modifier.testTag("memory.edit.cancel"),
        )
    }
}

@Composable
private fun MemoryDetailContent(detail: MemoryDetailUi, onOpenSource: (String, String?) -> Unit) {
    if (detail.displayText.isNotBlank() && detail.displayText != detail.value) {
        DetailText(isolateBidiInlineTokens(detail.displayText))
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        KiraStatusPill(memoryTypeLabel(detail.type), tone = KiraPillTone.ACCENT)
        if (detail.status == "pending_confirmation") {
            KiraStatusPill(
                LocalKiraStrings.current.memoryPendingTitle,
                tone = KiraPillTone.WARNING,
                modifier = Modifier.testTag("memory.detail.status.pending"),
            )
        } else {
            KiraStatusPill(stringResource(Res.string.active), tone = KiraPillTone.SUCCESS)
        }
        detail.confidence?.takeIf { it in 0.0..1.0 }?.let { conf ->
            KiraStatusPill(stringResource(Res.string.memory_confidence_fmt, (conf * 100).roundToInt()))
        }
        if (detail.sensitive) KiraStatusPill(stringResource(Res.string.sensitive), tone = KiraPillTone.DANGER)
        if (detail.pinned) KiraStatusPill(stringResource(Res.string.memory_detail_pinned), tone = KiraPillTone.NEUTRAL)
    }
    DetailField(
        Res.string.memory_detail_value,
        isolateBidiInlineTokens(detail.value),
        valueModifier = Modifier.testTag("memory.detail.value"),
    )
    DetailField(Res.string.memory_detail_space, localizedSpaceName(detail.spaceName))
    DetailField(Res.string.memory_detail_recorded, memoryDateTime(detail.recordedAt))
    DetailField(Res.string.memory_detail_updated, memoryDateTime(detail.updatedAt))

    KiraDivider()
    DetailHeading(stringResource(Res.string.memory_detail_sources))
    if (detail.sources.isEmpty()) {
        DetailNotice(Res.string.memory_detail_no_sources, Modifier.testTag("memory.detail.sources.empty"))
    } else {
        detail.sources.forEachIndexed { index, source ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (source.quote.isNotBlank()) DetailText(source.quote)
                DetailText(memoryDateTime(source.at), secondary = true)
                val chatId = source.chatId
                val messageId = source.messageId?.takeIf { it.isNotBlank() }
                if (!chatId.isNullOrBlank()) {
                    KiraButton(
                        text = stringResource(if (messageId == null) Res.string.memory_detail_open_chat else Res.string.memory_detail_open_source),
                        onClick = { onOpenSource(chatId, messageId) },
                        style = KiraButtonStyle.Secondary,
                        modifier = Modifier.testTag("memory.detail.source.open.$index"),
                    )
                }
            }
        }
    }

    KiraDivider()
    DetailHeading(stringResource(Res.string.memory_detail_history))
    if (detail.history.isEmpty()) DetailNotice(Res.string.memory_detail_no_history)
    detail.history.forEach { entry ->
        val label = when (entry.change) {
            "created" -> Res.string.memory_history_created
            "updated" -> Res.string.memory_history_updated
            "superseded" -> Res.string.memory_history_superseded
            "confirmed" -> Res.string.memory_history_confirmed
            "retracted" -> Res.string.memory_history_retracted
            "edited" -> Res.string.memory_history_edited
            else -> Res.string.memory_history_changed
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            DetailText(stringResource(label), Modifier.testTag("memory.detail.history.${entry.change}"))
            val actor = if (entry.byUser) Res.string.memory_history_by_you else Res.string.memory_history_by_kira
            DetailText(stringResource(Res.string.memory_history_at, stringResource(actor), memoryDateTime(entry.at)), secondary = true)
            entry.reason?.takeIf { it.isNotBlank() }?.let { reason ->
                val translated = historyReason(reason)
                DetailText(if (translated == null) reason else stringResource(translated), secondary = true)
            }
        }
    }
}

private fun historyReason(reason: String?): StringResource? = when (reason) {
    "edited by the user" -> Res.string.memory_reason_user_edit
    "uncertain_statement" -> Res.string.memory_reason_uncertain
    "settled_by_newer_memory" -> Res.string.memory_reason_newer
    "user_preference_changed" -> Res.string.memory_reason_preference
    "conflict_with_high_confidence_memory" -> Res.string.memory_reason_conflict
    "replaced_memory_changed" -> Res.string.memory_reason_replaced
    "user_confirmed_replacement" -> Res.string.memory_reason_confirmed
    else -> null
}

@Composable
private fun DetailHeading(text: String) {
    Text(
        text = text,
        modifier = Modifier.semantics { heading() },
        style = Kira.typography.title,
        color = Kira.colors.onSurface,
    )
}

@Composable
private fun DetailField(label: StringResource, value: String, valueModifier: Modifier = Modifier) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        DetailText(stringResource(label), secondary = true)
        DetailText(value, valueModifier)
    }
}

@Composable
private fun DetailText(text: String, modifier: Modifier = Modifier, secondary: Boolean = false) {
    Text(
        text = text,
        modifier = modifier.fillMaxWidth(),
        style = (if (secondary) Kira.typography.caption else Kira.typography.body)
            .copy(textDirection = TextDirection.Content),
        color = if (secondary) Kira.colors.onSurfaceVariant else Kira.colors.onSurface,
    )
}

@Composable
private fun DetailNotice(resource: StringResource, modifier: Modifier = Modifier, error: Boolean = false) {
    Text(
        text = stringResource(resource),
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = Kira.typography.body,
        color = if (error) Kira.colors.danger else Kira.colors.onSurfaceVariant,
    )
}

@Composable
private fun memoryDateTime(epochMillis: Long): String {
    val dateTime = remember(epochMillis) { Instant.fromEpochMilliseconds(epochMillis).toLocalDateTime(TimeZone.currentSystemDefault()) }
    val months = stringArrayResource(Res.array.reminder_months)
    val date = stringResource(
        Res.string.reminder_date_label,
        months[dateTime.month.ordinal],
        dateTime.day.toString(),
        dateTime.year.toString(),
    )
    val time = "${dateTime.hour.toString().padStart(2, '0')}:${dateTime.minute.toString().padStart(2, '0')}"
    val formatted = stringResource(Res.string.memory_detail_date_time, date, time)
    return if (LocalKiraLanguage.current == KiraLanguage.AR) {
        formatted.map { if (it in '0'..'9') '٠' + (it - '0') else it }.joinToString("")
    } else {
        formatted
    }
}
