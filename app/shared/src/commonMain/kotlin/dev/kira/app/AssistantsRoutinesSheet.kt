package dev.kira.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraSectionHeader
import dev.kira.ui.designsystem.components.KiraSheet
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.assistants_add
import dev.kira.ui.designsystem.resources.assistants_handle_placeholder
import dev.kira.ui.designsystem.resources.assistants_name_placeholder
import dev.kira.ui.designsystem.resources.assistants_prompt_placeholder
import dev.kira.ui.designsystem.resources.assistants_subtitle
import dev.kira.ui.designsystem.resources.assistants_title
import dev.kira.ui.designsystem.resources.dismiss
import dev.kira.ui.designsystem.resources.done
import dev.kira.ui.designsystem.resources.remove
import dev.kira.ui.designsystem.resources.routines_add
import dev.kira.ui.designsystem.resources.routines_name_placeholder
import dev.kira.ui.designsystem.resources.routines_run
import dev.kira.ui.designsystem.resources.routines_step_count_one
import dev.kira.ui.designsystem.resources.routines_step_count_other
import dev.kira.ui.designsystem.resources.routines_step_placeholder
import dev.kira.ui.designsystem.resources.routines_title
import dev.kira.ui.designsystem.theme.Kira
import org.jetbrains.compose.resources.stringResource

@Immutable
data class AssistantUi(
    val id: String,
    val handle: String,
    val name: String,
    val systemPrompt: String,
)

@Immutable
data class RoutineUi(
    val id: String,
    val name: String,
    val stepCount: Int,
    val lastStatus: String?,
    val lastOutput: String?,
)

@Immutable
data class AssistantsRoutinesUiState(
    val assistants: List<AssistantUi> = emptyList(),
    val routines: List<RoutineUi> = emptyList(),
    val runningRoutineId: String? = null,
)

/** Clean progressive-disclosure sheet for custom Assistants (@handle) and multi-step Routines (Phase 3A/3D). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AssistantsRoutinesSheet(
    state: AssistantsRoutinesUiState,
    onSaveAssistant: (handle: String, name: String, prompt: String) -> Unit,
    onDeleteAssistant: (String) -> Unit,
    onSaveRoutine: (name: String, step1Prompt: String, step2Prompt: String) -> Unit,
    onRunRoutine: (String) -> Unit,
    onDeleteRoutine: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val strings = LocalKiraStrings.current
    var handle by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var prompt by remember { mutableStateOf("") }
    var routineName by remember { mutableStateOf("") }
    var step1 by remember { mutableStateOf("") }
    var step2 by remember { mutableStateOf("") }

    KiraSheet(onDismiss = onDismiss, preferHalfHeight = false, modifier = Modifier.testTag("assistants.sheet")) { close ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 10.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                KiraSectionHeader(
                    title = stringResource(Res.string.assistants_title),
                    subtitle = stringResource(Res.string.assistants_subtitle),
                    modifier = Modifier.weight(1f),
                )
                KiraCircleIconButton(
                    icon = KiraIconKind.CLOSE,
                    contentDescriptionText = stringResource(Res.string.dismiss),
                    onClick = close,
                    modifier = Modifier.testTag("assistants.close"),
                )
            }
            KiraDivider()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
            state.assistants.forEach { a ->
                KiraCard(containerColor = Kira.colors.surfaceVariant) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        KiraStatusPill("@${a.handle}", tone = KiraPillTone.ACCENT)
                        Text(a.name, style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold), color = Kira.colors.onSurface)
                    }
                    if (a.systemPrompt.isNotBlank()) {
                        Text(a.systemPrompt.take(180), style = Kira.typography.caption, color = Kira.colors.onSurfaceVariant)
                    }
                    KiraButton(
                        text = stringResource(Res.string.remove),
                        onClick = { onDeleteAssistant(a.id) },
                        style = KiraButtonStyle.Secondary,
                        modifier = Modifier.testTag("assistant.delete.${a.id}"),
                    )
                }
            }
            KiraCard(containerColor = Kira.colors.surface) {
                Text(stringResource(Res.string.assistants_add), style = Kira.typography.label, color = Kira.colors.onSurface)
                KiraTextField(
                    value = handle,
                    onValueChange = { handle = it },
                    placeholder = stringResource(Res.string.assistants_handle_placeholder),
                    singleLine = true,
                    inputModifier = Modifier.testTag("assistant.handle.input"),
                )
                KiraTextField(
                    value = name,
                    onValueChange = { name = it },
                    placeholder = stringResource(Res.string.assistants_name_placeholder),
                    singleLine = true,
                    inputModifier = Modifier.testTag("assistant.name.input"),
                )
                KiraTextField(
                    value = prompt,
                    onValueChange = { prompt = it },
                    placeholder = stringResource(Res.string.assistants_prompt_placeholder),
                    inputModifier = Modifier.testTag("assistant.prompt.input"),
                )
                KiraButton(
                    text = stringResource(Res.string.assistants_add),
                    icon = KiraIconKind.PLUS,
                    enabled = handle.trim().isNotEmpty() && name.trim().isNotEmpty(),
                    onClick = {
                        onSaveAssistant(handle.trim(), name.trim(), prompt.trim())
                        handle = ""
                        name = ""
                        prompt = ""
                    },
                    modifier = Modifier.testTag("assistant.save"),
                )
            }

            KiraDivider()
            Text(stringResource(Res.string.routines_title), style = Kira.typography.title, color = Kira.colors.onSurface)
            state.routines.forEach { r ->
                KiraCard(containerColor = Kira.colors.surfaceVariant) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(r.name, style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold), color = Kira.colors.onSurface)
                        KiraStatusPill(
                            if (r.stepCount == 1) {
                                stringResource(Res.string.routines_step_count_one)
                            } else {
                                stringResource(Res.string.routines_step_count_other, r.stepCount)
                            },
                        )
                        r.lastStatus?.let { st ->
                            KiraStatusPill(st, tone = if (st == "completed") KiraPillTone.SUCCESS else KiraPillTone.WARNING)
                        }
                    }
                    r.lastOutput?.takeIf { it.isNotBlank() }?.let { out ->
                        Text(out.take(220), style = Kira.typography.caption, color = Kira.colors.onSurfaceVariant)
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        KiraButton(
                            text = stringResource(Res.string.routines_run),
                            busy = state.runningRoutineId == r.id,
                            onClick = { onRunRoutine(r.id) },
                            modifier = Modifier.testTag("routine.run.${r.id}"),
                        )
                        KiraButton(
                            text = stringResource(Res.string.remove),
                            onClick = { onDeleteRoutine(r.id) },
                            style = KiraButtonStyle.Secondary,
                        )
                    }
                }
            }
            KiraCard(containerColor = Kira.colors.surface) {
                Text(stringResource(Res.string.routines_add), style = Kira.typography.label, color = Kira.colors.onSurface)
                KiraTextField(
                    value = routineName,
                    onValueChange = { routineName = it },
                    placeholder = stringResource(Res.string.routines_name_placeholder),
                    singleLine = true,
                    inputModifier = Modifier.testTag("routine.name.input"),
                )
                KiraTextField(
                    value = step1,
                    onValueChange = { step1 = it },
                    placeholder = stringResource(Res.string.routines_step_placeholder),
                    inputModifier = Modifier.testTag("routine.step1.input"),
                )
                KiraTextField(
                    value = step2,
                    onValueChange = { step2 = it },
                    placeholder = stringResource(Res.string.routines_step_placeholder),
                    inputModifier = Modifier.testTag("routine.step2.input"),
                )
                KiraButton(
                    text = stringResource(Res.string.routines_add),
                    icon = KiraIconKind.PLUS,
                    enabled = routineName.trim().isNotEmpty() && step1.trim().isNotEmpty(),
                    onClick = {
                        onSaveRoutine(routineName.trim(), step1.trim(), step2.trim())
                        routineName = ""
                        step1 = ""
                        step2 = ""
                    },
                    modifier = Modifier.testTag("routine.save"),
                )
            }
            KiraButton(text = stringResource(Res.string.done), onClick = close, style = KiraButtonStyle.Secondary)
            }
        }
    }
}
