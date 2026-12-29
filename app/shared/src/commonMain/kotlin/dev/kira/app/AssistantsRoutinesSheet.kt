package dev.kira.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraSectionHeader
import dev.kira.ui.designsystem.components.KiraSegmentedControl
import dev.kira.ui.designsystem.components.KiraSheet
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.automations_entry_open
import dev.kira.ui.designsystem.resources.automations_title
import dev.kira.ui.designsystem.resources.assistants_add
import dev.kira.ui.designsystem.resources.assistants_handle_placeholder
import dev.kira.ui.designsystem.resources.assistants_name_placeholder
import dev.kira.ui.designsystem.resources.assistants_new_action
import dev.kira.ui.designsystem.resources.assistants_prompt_placeholder
import dev.kira.ui.designsystem.resources.assistants_subtitle
import dev.kira.ui.designsystem.resources.assistants_tab_assistants
import dev.kira.ui.designsystem.resources.assistants_tab_routines
import dev.kira.ui.designsystem.resources.assistants_title
import dev.kira.ui.designsystem.resources.dismiss
import dev.kira.ui.designsystem.resources.remove
import dev.kira.ui.designsystem.resources.routines_add
import dev.kira.ui.designsystem.resources.routines_add_step
import dev.kira.ui.designsystem.resources.routines_name_placeholder
import dev.kira.ui.designsystem.resources.routines_new_action
import dev.kira.ui.designsystem.resources.routines_run
import dev.kira.ui.designsystem.resources.routines_step_count_one
import dev.kira.ui.designsystem.resources.routines_step_count_other
import dev.kira.ui.designsystem.resources.routines_step_label_fmt
import dev.kira.ui.designsystem.resources.routines_step_placeholder
import dev.kira.ui.kit.theme.Kira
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

/**
 * Clean tabbed sheet for custom Assistants (@handle) and multi-step Routines:
 * - Segmented `Assistants | Routines` control (no crowded double form).
 * - Multi-line editors for system instructions & numbered dynamic routine steps (`+ Add step`).
 * - Full-width primary CTAs and consistent 32dp top-right `×` close button.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AssistantsRoutinesSheet(
    state: AssistantsRoutinesUiState,
    onSaveAssistant: (handle: String, name: String, prompt: String) -> Unit,
    onDeleteAssistant: (String) -> Unit,
    onSaveRoutine: (name: String, steps: List<String>) -> Unit,
    onRunRoutine: (String) -> Unit,
    onDeleteRoutine: (String) -> Unit,
    onOpenAutomations: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var showCreateAssistant by remember(state.assistants.isEmpty()) { mutableStateOf(state.assistants.isEmpty()) }
    var showCreateRoutine by remember(state.routines.isEmpty()) { mutableStateOf(state.routines.isEmpty()) }

    var handle by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var prompt by remember { mutableStateOf("") }

    var routineName by remember { mutableStateOf("") }
    val steps = remember { mutableStateListOf("", "") }

    KiraSheet(onDismiss = onDismiss, preferHalfHeight = false, modifier = Modifier.testTag("assistants.sheet")) { close ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 5.dp, bottom = 8.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                KiraSectionHeader(
                    icon = KiraIconKind.SPARKLES,
                    title = stringResource(Res.string.assistants_title),
                    subtitle = stringResource(Res.string.assistants_subtitle),
                    modifier = Modifier.weight(1f),
                )
                KiraCircleIconButton(
                    icon = KiraIconKind.CLOSE,
                    contentDescriptionText = stringResource(Res.string.dismiss),
                    onClick = close,
                    sizeDp = 32,
                    modifier = Modifier.testTag("assistants.close"),
                )
            }
            KiraSegmentedControl(
                options = listOf(
                    stringResource(Res.string.assistants_tab_assistants),
                    stringResource(Res.string.assistants_tab_routines),
                ),
                selectedIndex = selectedTab,
                onSelect = { selectedTab = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                optionTagPrefix = "assistants.tab",
            )
            if (onOpenAutomations != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    KiraButton(
                        text = stringResource(Res.string.automations_title),
                        icon = KiraIconKind.TERMINAL,
                        style = KiraButtonStyle.Secondary,
                        onClick = {
                            close()
                            onOpenAutomations()
                        },
                        modifier = Modifier.fillMaxWidth().testTag("assistants.open-automations"),
                    )
                }
            }
            KiraDivider(modifier = Modifier.padding(top = 8.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (selectedTab == 0) {
                    if (state.assistants.isNotEmpty() && !showCreateAssistant) {
                        KiraButton(
                            text = stringResource(Res.string.assistants_new_action),
                            icon = KiraIconKind.PLUS,
                            onClick = { showCreateAssistant = true },
                            style = KiraButtonStyle.Secondary,
                            modifier = Modifier.fillMaxWidth().testTag("assistant.new"),
                        )
                    }
                    val layoutStartAlign = if (LocalLayoutDirection.current == LayoutDirection.Rtl) TextAlign.Right else TextAlign.Left
                    state.assistants.forEach { a ->
                        KiraCard {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                KiraStatusPill(
                                    text = "\u2066@${a.handle}\u2069",
                                    tone = KiraPillTone.ACCENT,
                                    textDirection = TextDirection.Ltr,
                                )
                                Text(
                                    a.name,
                                    style = Kira.typography.label.copy(
                                        fontWeight = FontWeight.SemiBold,
                                        textDirection = TextDirection.Content,
                                    ),
                                    color = Kira.colors.onSurface,
                                    textAlign = layoutStartAlign,
                                    modifier = Modifier.weight(1f),
                                )
                                KiraCircleIconButton(
                                    icon = KiraIconKind.DELETE,
                                    contentDescriptionText = stringResource(Res.string.remove),
                                    onClick = { onDeleteAssistant(a.id) },
                                    sizeDp = 30,
                                    compact = true,
                                    modifier = Modifier.testTag("assistant.delete.${a.id}"),
                                )
                            }
                            if (a.systemPrompt.isNotBlank()) {
                                Text(
                                    text = a.systemPrompt,
                                    style = Kira.typography.caption.copy(textDirection = TextDirection.Content),
                                    color = Kira.colors.onSurfaceVariant,
                                    textAlign = layoutStartAlign,
                                    maxLines = 4,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                    if (showCreateAssistant) {
                        KiraCard {
                            Text(
                                stringResource(Res.string.assistants_add),
                                style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                                color = Kira.colors.onSurface,
                            )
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
                                minLines = 4,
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
                                    showCreateAssistant = false
                                },
                                modifier = Modifier.fillMaxWidth().testTag("assistant.save"),
                            )
                        }
                    }
                } else {
                    if (state.routines.isNotEmpty() && !showCreateRoutine) {
                        KiraButton(
                            text = stringResource(Res.string.routines_new_action),
                            icon = KiraIconKind.PLUS,
                            onClick = { showCreateRoutine = true },
                            style = KiraButtonStyle.Secondary,
                            modifier = Modifier.fillMaxWidth().testTag("routine.new"),
                        )
                    }
                    state.routines.forEach { r ->
                        KiraCard {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                itemVerticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = r.name,
                                    style = Kira.typography.label.copy(
                                        fontWeight = FontWeight.SemiBold,
                                        textDirection = TextDirection.Content,
                                    ),
                                    color = Kira.colors.onSurface,
                                )
                                KiraStatusPill(
                                    if (r.stepCount == 1) {
                                        stringResource(Res.string.routines_step_count_one)
                                    } else {
                                        stringResource(Res.string.routines_step_count_other, r.stepCount)
                                    },
                                )
                                if (state.runningRoutineId == r.id) {
                                    dev.kira.ui.designsystem.components.KiraRunningPill()
                                } else r.lastStatus?.let { st ->
                                    KiraStatusPill(st, tone = if (st == "completed") KiraPillTone.SUCCESS else KiraPillTone.WARNING)
                                }
                            }
                            r.lastOutput?.takeIf { it.isNotBlank() }?.let { out ->
                                Text(
                                    text = out,
                                    style = Kira.typography.caption.copy(textDirection = TextDirection.Content),
                                    color = Kira.colors.onSurfaceVariant,
                                    textAlign = TextAlign.Start,
                                    maxLines = 4,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                KiraButton(
                                    text = stringResource(Res.string.routines_run),
                                    busy = state.runningRoutineId == r.id,
                                    enabled = state.runningRoutineId == null,
                                    onClick = { onRunRoutine(r.id) },
                                    modifier = Modifier.testTag("routine.run.${r.id}"),
                                )
                                Spacer(Modifier.weight(1f))
                                KiraCircleIconButton(
                                    icon = KiraIconKind.DELETE,
                                    contentDescriptionText = stringResource(Res.string.remove),
                                    onClick = { onDeleteRoutine(r.id) },
                                    sizeDp = 30,
                                    compact = true,
                                )
                            }
                        }
                    }
                    if (showCreateRoutine) {
                        KiraCard {
                            Text(
                                stringResource(Res.string.routines_add),
                                style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                                color = Kira.colors.onSurface,
                            )
                            KiraTextField(
                                value = routineName,
                                onValueChange = { routineName = it },
                                placeholder = stringResource(Res.string.routines_name_placeholder),
                                singleLine = true,
                                inputModifier = Modifier.testTag("routine.name.input"),
                            )
                            steps.forEachIndexed { idx, stepText ->
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = stringResource(Res.string.routines_step_label_fmt, idx + 1),
                                            style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                                            color = Kira.colors.primary,
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (steps.size > 1) {
                                            KiraCircleIconButton(
                                                icon = KiraIconKind.CLOSE,
                                                contentDescriptionText = stringResource(Res.string.remove),
                                                onClick = { steps.removeAt(idx) },
                                                sizeDp = 24,
                                                compact = true,
                                            )
                                        }
                                    }
                                    KiraTextField(
                                        value = stepText,
                                        onValueChange = { steps[idx] = it },
                                        placeholder = stringResource(Res.string.routines_step_placeholder),
                                        minLines = 3,
                                        inputModifier = Modifier.testTag("routine.step${idx + 1}.input"),
                                    )
                                }
                            }
                            if (steps.size < 8) {
                                KiraButton(
                                    text = stringResource(Res.string.routines_add_step),
                                    icon = KiraIconKind.PLUS,
                                    style = KiraButtonStyle.Secondary,
                                    onClick = { steps.add("") },
                                    modifier = Modifier.fillMaxWidth().testTag("routine.add-step"),
                                )
                            }
                            val nonEmptySteps = steps.map { it.trim() }.filter { it.isNotEmpty() }
                            KiraButton(
                                text = stringResource(Res.string.routines_add),
                                icon = KiraIconKind.PLUS,
                                enabled = routineName.trim().isNotEmpty() && nonEmptySteps.isNotEmpty(),
                                onClick = {
                                    onSaveRoutine(routineName.trim(), nonEmptySteps)
                                    routineName = ""
                                    steps.clear()
                                    steps.add("")
                                    steps.add("")
                                    showCreateRoutine = false
                                },
                                modifier = Modifier.fillMaxWidth().testTag("routine.save"),
                            )
                        }
                    }
                }
            }
        }
    }
}
