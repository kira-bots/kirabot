package dev.kira.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import dev.kira.ui.designsystem.components.KiraErrorBanner
import dev.kira.ui.designsystem.resources.rich_running
import dev.kira.ui.designsystem.resources.rich_pause
import dev.kira.ui.designsystem.resources.rich_stop
import dev.kira.ui.designsystem.resources.rich_resume
import dev.kira.ui.designsystem.resources.rich_delete
import dev.kira.ui.designsystem.resources.rich_error
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraProgress
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraEmptyState
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraSectionHeader
import dev.kira.ui.designsystem.components.KiraSegmentedControl
import dev.kira.ui.designsystem.components.KiraSheet
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraSwitch
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.components.kiraClickable
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.automations_action_edit
import dev.kira.ui.designsystem.resources.automations_action_new_script
import dev.kira.ui.designsystem.resources.automations_action_pause
import dev.kira.ui.designsystem.resources.automations_action_resume
import dev.kira.ui.designsystem.resources.automations_action_run_now
import dev.kira.ui.designsystem.resources.automations_action_schedule
import dev.kira.ui.designsystem.resources.automations_action_stop
import dev.kira.ui.designsystem.resources.automations_empty_active_subtitle
import dev.kira.ui.designsystem.resources.automations_empty_active_title
import dev.kira.ui.designsystem.resources.automations_empty_history_subtitle
import dev.kira.ui.designsystem.resources.automations_empty_history_title
import dev.kira.ui.designsystem.resources.automations_empty_scripts_subtitle
import dev.kira.ui.designsystem.resources.automations_empty_scripts_title
import dev.kira.ui.designsystem.resources.automations_interval_15m
import dev.kira.ui.designsystem.resources.automations_interval_1h
import dev.kira.ui.designsystem.resources.automations_interval_2m
import dev.kira.ui.designsystem.resources.automations_interval_5m
import dev.kira.ui.designsystem.resources.automations_interval_daily
import dev.kira.ui.designsystem.resources.automations_last_run_fmt
import dev.kira.ui.designsystem.resources.automations_metrics_fmt
import dev.kira.ui.designsystem.resources.automations_never_run
import dev.kira.ui.designsystem.resources.automations_notify_action_only
import dev.kira.ui.designsystem.resources.automations_notify_errors_only
import dev.kira.ui.designsystem.resources.automations_notify_every_run
import dev.kira.ui.designsystem.resources.automations_schedule_activate
import dev.kira.ui.designsystem.resources.automations_schedule_args_label
import dev.kira.ui.designsystem.resources.automations_schedule_cron_label
import dev.kira.ui.designsystem.resources.automations_schedule_interval_label
import dev.kira.ui.designsystem.resources.automations_schedule_name_label
import dev.kira.ui.designsystem.resources.automations_schedule_notify_label
import dev.kira.ui.designsystem.resources.automations_schedule_title
import dev.kira.ui.designsystem.resources.automations_schedule_workspace_label
import dev.kira.ui.designsystem.resources.automations_script_desc_placeholder
import dev.kira.ui.designsystem.resources.automations_script_editor_title_edit
import dev.kira.ui.designsystem.resources.automations_script_editor_title_new
import dev.kira.ui.designsystem.resources.automations_script_id_placeholder
import dev.kira.ui.designsystem.resources.automations_script_name_placeholder
import dev.kira.ui.designsystem.resources.automations_script_save
import dev.kira.ui.designsystem.resources.automations_script_source_placeholder
import dev.kira.ui.designsystem.resources.automations_show_quiet_checks
import dev.kira.ui.designsystem.resources.automations_status_action
import dev.kira.ui.designsystem.resources.automations_status_active
import dev.kira.ui.designsystem.resources.automations_status_failed
import dev.kira.ui.designsystem.resources.automations_status_noop
import dev.kira.ui.designsystem.resources.automations_status_paused
import dev.kira.ui.designsystem.resources.automations_subtitle
import dev.kira.ui.designsystem.resources.automations_tab_active
import dev.kira.ui.designsystem.resources.automations_tab_history
import dev.kira.ui.designsystem.resources.automations_tab_scripts
import dev.kira.ui.designsystem.resources.automations_title
import dev.kira.ui.designsystem.resources.cancel
import dev.kira.ui.designsystem.resources.dismiss
import dev.kira.ui.designsystem.resources.refresh
import dev.kira.ui.designsystem.resources.remove
import dev.kira.ui.designsystem.resources.schedule_card_view_history
import dev.kira.ui.designsystem.resources.schedule_history_all_loaded
import dev.kira.ui.designsystem.resources.schedule_history_empty
import dev.kira.ui.designsystem.resources.schedule_history_load_more
import dev.kira.ui.designsystem.resources.schedule_history_showing_fmt
import dev.kira.ui.designsystem.resources.schedule_history_title
import dev.kira.ui.designsystem.resources.schedule_priority_high
import dev.kira.ui.designsystem.resources.schedule_priority_high_short
import dev.kira.ui.designsystem.resources.schedule_priority_label
import dev.kira.ui.designsystem.resources.schedule_priority_low
import dev.kira.ui.designsystem.resources.schedule_priority_low_short
import dev.kira.ui.designsystem.resources.schedule_priority_medium
import dev.kira.ui.designsystem.resources.schedule_priority_medium_short
import dev.kira.ui.designsystem.resources.schedule_retention_label
import dev.kira.ui.designsystem.resources.schedule_retention_runs_fmt
import dev.kira.ui.kit.theme.Kira
import dev.kira.ui.kit.theme.KiraRadius
import org.jetbrains.compose.resources.stringResource

@Immutable
data class DaemonAutomationUi(
    val daemonId: String,
    val daemonLabel: String,
    val routineId: String,
    val name: String,
    val cronExpr: String,
    val intervalLabel: String,
    val enabled: Boolean,
    val notifyPolicy: String = "action_or_error",
    val priority: String = "medium",
    val maxStoredRuns: Int = 50,
    val originChatId: String? = null,
    val runCount: Long = 0L,
    val noopCount: Long = 0L,
    val actionCount: Long = 0L,
    val lastRunLabel: String? = null,
    val lastStatus: String? = null,
    val lastSummary: String? = null,
    val lastError: String? = null,
    val busy: Boolean = false,
)

@Immutable
data class ReusableScriptItemUi(
    val id: String,
    val name: String,
    val description: String,
    /** `"daemon"`, `"local"`, `"browser"`, or `"mcp"`. */
    val target: String,
    val runtime: String = "python3",
    val source: String = "",
    val daemonId: String? = null,
    val daemonLabel: String? = null,
    val defaultCron: String = "*/2 * * * *",
    val defaultNotifyPolicy: String = "action_or_error",
    val defaultArgsJson: String = "{}",
    val runCount: Int = 0,
    val lastStatus: String? = null,
    val busy: Boolean = false,
)

@Immutable
data class AutomationRunHistoryItemUi(
    val id: String,
    val routineId: String,
    val routineName: String,
    val daemonLabel: String,
    /** `"action"` | `"completed"` | `"noop"` | `"failed"` | `"running"` */
    val status: String,
    val timeLabel: String,
    val summary: String,
    val isNoop: Boolean = false,
)

@Immutable
data class AutomationsWorkspaceOptionUi(
    val daemonId: String,
    val label: String,
    val online: Boolean,
)

@Immutable
data class AutomationsHubUiState(
    val activeSchedules: List<DaemonAutomationUi> = emptyList(),
    val savedScripts: List<ReusableScriptItemUi> = emptyList(),
    val recentRuns: List<AutomationRunHistoryItemUi> = emptyList(),
    val workspaces: List<AutomationsWorkspaceOptionUi> = emptyList(),
    val loading: Boolean = false,
    val statusBanner: String? = null,
    val prefillScriptDraft: ReusableScriptDraft? = null,
)

@Immutable
data class ScheduleHistorySheetUiState(
    val daemonId: String,
    val daemonLabel: String,
    val scheduleId: String,
    val title: String,
    val priority: String = "medium",
    val maxStoredRuns: Int = 50,
    val runs: List<AutomationRunHistoryItemUi> = emptyList(),
    val total: Int = 0,
    val nextOffset: Int = 0,
    val hasMore: Boolean = false,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
)

@Immutable
data class ReusableScriptDraft(
    val id: String = "",
    val name: String = "",
    val description: String = "",
    val runtime: String = "python3",
    val source: String = "",
    val daemonId: String? = null,
)

internal enum class AutomationOperation(val enabled: Boolean? = null) {
    STOP(false), PAUSE(false), RESUME(true), RUN, DELETE,
}

@Immutable
internal data class AutomationRow(val daemonId: String?, val id: String, val script: Boolean)

private typealias SubmitOperation = (AutomationRow, AutomationOperation, () -> Unit) -> Unit

@Composable
private fun PendingOperation(operation: AutomationOperation) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        KiraProgress(Modifier.size(13.dp))
        val label = when (operation) {
            AutomationOperation.STOP -> Res.string.rich_stop
            AutomationOperation.PAUSE -> Res.string.rich_pause
            AutomationOperation.RESUME -> Res.string.rich_resume
            AutomationOperation.RUN -> Res.string.rich_running
            AutomationOperation.DELETE -> Res.string.rich_delete
        }
        KiraStatusPill(stringResource(label), tone = KiraPillTone.ACCENT)
    }
}

private fun AutomationsHubUiState.routine(row: AutomationRow) =
    activeSchedules.firstOrNull { it.daemonId == row.daemonId && it.routineId == row.id }

private fun AutomationsHubUiState.script(row: AutomationRow) =
    savedScripts.firstOrNull { it.daemonId == row.daemonId && it.id == row.id }

/**
 * Dedicated **Scripts & Automations Control Center** reachable in 1 tap from Workspaces,
 * Assistants & Routines, and active chat monitor pills.
 *
 * Cleanly separates:
 * - **Active & Scheduled** monitors (1-tap Pause/Resume switch, Stop, Run now, Notify policy toggle, quiet vs action counts)
 * - **Saved Scripts Library** (Run now, Schedule/Activate in any workspace/chat, Edit, Delete, New Script)
 * - **Recent Run History** (filters out noisy quiet checks by default with an opt-in toggle)
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ScriptsAutomationsSheet(
    state: AutomationsHubUiState,
    initialTab: Int = 0,
    onRefresh: () -> Unit,
    onToggleRoutineEnabled: (daemonId: String, routineId: String, enabled: Boolean) -> Unit,
    onUpdateNotifyPolicy: (daemonId: String, routineId: String, policy: String) -> Unit,
    onRunRoutineNow: (daemonId: String, routineId: String) -> Unit,
    onDeleteRoutine: (daemonId: String, routineId: String) -> Unit,
    onRunScriptNow: (script: ReusableScriptItemUi) -> Unit,
    onScheduleScript: (
        script: ReusableScriptItemUi,
        daemonId: String,
        name: String,
        cronExpr: String,
        notifyPolicy: String,
        argsJson: String,
    ) -> Unit,
    onSaveScript: (
        id: String,
        name: String,
        description: String,
        runtime: String,
        source: String,
        daemonId: String?,
    ) -> Unit,
    onDeleteScript: (script: ReusableScriptItemUi) -> Unit,
    onClearPrefillDraft: () -> Unit = {},
    onUpdateRoutineSettings: (daemonId: String, routineId: String, priority: String?, maxStoredRuns: Int?) -> Unit = { _, _, _, _ -> },
    onOpenRoutineHistory: (daemonId: String, routineId: String, title: String, daemonLabel: String) -> Unit = { _, _, _, _ -> },
    onScheduleScriptWithOptions: ((
        script: ReusableScriptItemUi,
        daemonId: String,
        name: String,
        cronExpr: String,
        notifyPolicy: String,
        priority: String,
        maxStoredRuns: Int,
        argsJson: String,
    ) -> Unit)? = null,
    // When supplied this replaces the fire-and-forget callbacks for these five operations.
    onRowOperation: (suspend (AutomationRow, AutomationOperation) -> Result<Unit>)? = null,
    onDismiss: () -> Unit,
) {
    val pending = remember { mutableStateMapOf<AutomationRow, AutomationOperation>() }
    val scope = rememberCoroutineScope()
    val latest by rememberUpdatedState(state)
    var failed by remember { mutableStateOf(false) }
    val submit: SubmitOperation = { row, operation, legacy ->
        if (row !in pending) {
            pending[row] = operation
            val before = latest
            scope.launch {
                try {
                    if (onRowOperation != null) {
                        onRowOperation(row, operation).getOrThrow()
                    } else {
                        legacy()
                        // Legacy callbacks enqueue work. Follow busy transitions and refreshed snapshots.
                        var sawBusy = false
                        val result = withTimeoutOrNull(30_000L) {
                            snapshotFlow { latest }.first { snapshot ->
                                val routine = snapshot.routine(row)
                                val script = snapshot.script(row)
                                val busy = if (row.script) script?.busy == true else routine?.busy == true
                                if (busy) sawBusy = true
                                !busy && when {
                                    operation == AutomationOperation.DELETE -> if (row.script) script == null else routine == null
                                    operation.enabled != null -> routine?.enabled == operation.enabled || sawBusy
                                    row.script -> snapshot.statusBanner != before.statusBanner || script != before.script(row)
                                    else -> sawBusy || routine != before.routine(row)
                                }
                            }
                        }
                        if (result == null || (operation.enabled != null && result.routine(row)?.enabled != operation.enabled)) {
                            failed = true
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failed = true
                } finally {
                    pending.remove(row)
                }
            }
        }
    }
    var selectedTab by remember(initialTab, state.prefillScriptDraft) {
        mutableIntStateOf(if (state.prefillScriptDraft != null) 1 else initialTab.coerceIn(0, 2))
    }
    var showQuietChecks by remember { mutableStateOf(false) }
    var schedulingScript by remember { mutableStateOf<ReusableScriptItemUi?>(null) }
    var editingDraft by remember(state.prefillScriptDraft) { mutableStateOf(state.prefillScriptDraft) }

    val activeCount = state.activeSchedules.count {
        pending[AutomationRow(it.daemonId, it.routineId, false)]?.enabled ?: it.enabled
    }
    val colors = Kira.colors

    KiraSheet(onDismiss = onDismiss, preferHalfHeight = false, modifier = Modifier.testTag("automations.sheet")) { close ->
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
                    icon = KiraIconKind.TERMINAL,
                    title = stringResource(Res.string.automations_title),
                    subtitle = stringResource(Res.string.automations_subtitle),
                    modifier = Modifier.weight(1f),
                )
                KiraCircleIconButton(
                    icon = KiraIconKind.REFRESH,
                    contentDescriptionText = stringResource(Res.string.refresh),
                    onClick = onRefresh,
                    sizeDp = 32,
                    modifier = Modifier.testTag("automations.refresh"),
                )
                KiraCircleIconButton(
                    icon = KiraIconKind.CLOSE,
                    contentDescriptionText = stringResource(Res.string.dismiss),
                    onClick = {
                        onClearPrefillDraft()
                        close()
                    },
                    sizeDp = 32,
                    modifier = Modifier.testTag("automations.close"),
                )
            }

            KiraSegmentedControl(
                options = listOf(
                    "${stringResource(Res.string.automations_tab_active)} ($activeCount)",
                    "${stringResource(Res.string.automations_tab_scripts)} (${state.savedScripts.size})",
                    stringResource(Res.string.automations_tab_history),
                ),
                selectedIndex = selectedTab,
                onSelect = {
                    selectedTab = it
                    schedulingScript = null
                },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                optionTagPrefix = "automations.tab",
            )

            if (failed) {
                KiraErrorBanner(stringResource(Res.string.rich_error), stringResource(Res.string.dismiss),
                    onRetry = { failed = false }, modifier = Modifier.padding(horizontal = 16.dp))
            }
            state.statusBanner?.takeIf { it.isNotBlank() }?.let { banner ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(KiraRadius.m))
                        .background(colors.primary.copy(alpha = 0.12f))
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .testTag("automations.banner"),
                ) {
                    Text(
                        text = banner,
                        style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                        color = colors.primary,
                    )
                }
            }

            KiraDivider(modifier = Modifier.padding(top = 6.dp))

            val activeTabListState = rememberLazyListState()
            val scriptsTabListState = rememberLazyListState()
            val historyTabListState = rememberLazyListState()

            when (selectedTab) {
                0 -> ActiveSchedulesTab(
                    listState = activeTabListState,
                    modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                    pending = pending,
                    submit = submit,
                    schedules = state.activeSchedules,
                    onToggleEnabled = onToggleRoutineEnabled,
                    onUpdateNotifyPolicy = onUpdateNotifyPolicy,
                    onUpdateSettings = onUpdateRoutineSettings,
                    onOpenHistory = onOpenRoutineHistory,
                    onRunNow = onRunRoutineNow,
                    onDelete = onDeleteRoutine,
                    onJumpToScripts = { selectedTab = 1 },
                )
                1 -> SavedScriptsTab(
                    listState = scriptsTabListState,
                    modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                    pending = pending,
                    submit = submit,
                    scripts = state.savedScripts,
                    workspaces = state.workspaces,
                    schedulingScript = schedulingScript,
                    editingDraft = editingDraft,
                    onStartSchedule = { schedulingScript = it; editingDraft = null },
                    onCancelSchedule = { schedulingScript = null },
                    onConfirmSchedule = { script, daemonId, name, cronExpr, notifyPolicy, priority, maxStoredRuns, argsJson ->
                        if (onScheduleScriptWithOptions != null) {
                            onScheduleScriptWithOptions(script, daemonId, name, cronExpr, notifyPolicy, priority, maxStoredRuns, argsJson)
                        } else {
                            onScheduleScript(script, daemonId, name, cronExpr, notifyPolicy, argsJson)
                        }
                        schedulingScript = null
                        selectedTab = 0
                    },
                    onStartNewScript = {
                        schedulingScript = null
                        editingDraft = ReusableScriptDraft(
                            daemonId = state.workspaces.firstOrNull { it.online }?.daemonId
                                ?: state.workspaces.firstOrNull()?.daemonId,
                        )
                    },
                    onStartEditScript = { s ->
                        schedulingScript = null
                        editingDraft = ReusableScriptDraft(
                            id = s.id,
                            name = s.name,
                            description = s.description,
                            runtime = s.runtime,
                            source = s.source,
                            daemonId = s.daemonId,
                        )
                    },
                    onCancelEdit = {
                        editingDraft = null
                        onClearPrefillDraft()
                    },
                    onConfirmSaveScript = { id, name, desc, runtime, source, daemonId ->
                        onSaveScript(id, name, desc, runtime, source, daemonId)
                        editingDraft = null
                        onClearPrefillDraft()
                    },
                    onRunScriptNow = onRunScriptNow,
                    onDeleteScript = onDeleteScript,
                )
                else -> RecentHistoryTab(
                    listState = historyTabListState,
                    modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                    runs = state.recentRuns,
                    showQuietChecks = showQuietChecks,
                    onToggleShowQuiet = { showQuietChecks = it },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActiveSchedulesTab(
    listState: androidx.compose.foundation.lazy.LazyListState,
    modifier: Modifier = Modifier,
    pending: Map<AutomationRow, AutomationOperation>,
    submit: SubmitOperation,
    schedules: List<DaemonAutomationUi>,
    onToggleEnabled: (daemonId: String, routineId: String, enabled: Boolean) -> Unit,
    onUpdateNotifyPolicy: (daemonId: String, routineId: String, policy: String) -> Unit,
    onUpdateSettings: (daemonId: String, routineId: String, priority: String?, maxStoredRuns: Int?) -> Unit,
    onOpenHistory: (daemonId: String, routineId: String, title: String, daemonLabel: String) -> Unit,
    onRunNow: (daemonId: String, routineId: String) -> Unit,
    onDelete: (daemonId: String, routineId: String) -> Unit,
    onJumpToScripts: () -> Unit,
) {
    if (schedules.isEmpty()) {
        Box(modifier = modifier.padding(16.dp)) {
            KiraEmptyState(
                title = stringResource(Res.string.automations_empty_active_title),
                subtitle = stringResource(Res.string.automations_empty_active_subtitle),
                icon = KiraIconKind.CLOCK,
                actionLabel = stringResource(Res.string.automations_tab_scripts),
                onAction = onJumpToScripts,
            )
        }
        return
    }
    LazyColumn(
        state = listState,
        modifier = modifier,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(schedules, key = { "${it.daemonId}:${it.routineId}" }, contentType = { "active-schedule" }) { original ->
            val row = AutomationRow(original.daemonId, original.routineId, false)
            val operation = pending[row]
            val item = original.copy(enabled = operation?.enabled ?: original.enabled)
            val available = operation == null && !item.busy
            KiraCard(
                modifier = Modifier.fillMaxWidth().testTag("automations.routine.${item.routineId}"),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = item.name,
                            style = Kira.typography.body.copy(
                                fontWeight = FontWeight.SemiBold,
                                textDirection = TextDirection.Content,
                            ),
                            color = Kira.colors.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            KiraStatusPill(
                                text = stringResource(
                                    if (item.enabled) Res.string.automations_status_active else Res.string.automations_status_paused,
                                ),
                                tone = if (item.enabled) KiraPillTone.SUCCESS else KiraPillTone.WARNING,
                                showDot = item.enabled,
                            )
                            KiraStatusPill(text = item.intervalLabel, tone = KiraPillTone.ACCENT)
                            KiraStatusPill(text = item.daemonLabel, tone = KiraPillTone.NEUTRAL)
                        }
                    }
                    KiraSwitch(
                        enabled = available,
                        checked = item.enabled,
                        onCheckedChange = { next ->
                            submit(row, if (next) AutomationOperation.RESUME else AutomationOperation.PAUSE) {
                                onToggleEnabled(item.daemonId, item.routineId, next)
                            }
                        },
                        modifier = Modifier.testTag("automations.routine.${item.routineId}.switch"),
                    )
                }

                operation?.let { PendingOperation(it) }
                // Silent checks vs actions taken & last run line
                val metricsPart = stringResource(Res.string.automations_metrics_fmt, item.noopCount.toInt(), item.actionCount.toInt())
                val lastRunPart = item.lastRunLabel?.let { stringResource(Res.string.automations_last_run_fmt, it) }
                    ?: stringResource(Res.string.automations_never_run)
                Text(
                    text = "$metricsPart · $lastRunPart",
                    style = Kira.typography.caption,
                    color = Kira.colors.onSurfaceVariant,
                )

                val summaryText = item.lastError?.takeIf { it.isNotBlank() } ?: item.lastSummary?.takeIf { it.isNotBlank() }
                if (summaryText != null) {
                    Text(
                        text = summaryText.take(180),
                        style = Kira.typography.caption.copy(textDirection = TextDirection.Content),
                        color = if (!item.lastError.isNullOrBlank()) Kira.colors.danger else Kira.colors.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                // 1-tap notification policy selector
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val policies = listOf(
                        "action_or_error" to stringResource(Res.string.automations_notify_action_only),
                        "every_run" to stringResource(Res.string.automations_notify_every_run),
                        "errors_only" to stringResource(Res.string.automations_notify_errors_only),
                    )
                    policies.forEach { (wire, label) ->
                        KiraChip(
                            label = label,
                            selected = item.notifyPolicy == wire,
                            onClick = { if (!item.busy) onUpdateNotifyPolicy(item.daemonId, item.routineId, wire) },
                            modifier = Modifier.testTag("automations.routine.${item.routineId}.policy.$wire"),
                        )
                    }
                }

                // 1-tap notification priority selector (High Ringtone / Medium Ping / Low Silent)
                Text(
                    text = stringResource(Res.string.schedule_priority_label),
                    style = Kira.typography.caption,
                    color = Kira.colors.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val priorities = listOf(
                        "high" to stringResource(Res.string.schedule_priority_high_short),
                        "medium" to stringResource(Res.string.schedule_priority_medium_short),
                        "low" to stringResource(Res.string.schedule_priority_low_short),
                    )
                    priorities.forEach { (wire, label) ->
                        KiraChip(
                            label = label,
                            selected = item.priority == wire,
                            onClick = { if (!item.busy) onUpdateSettings(item.daemonId, item.routineId, wire, null) },
                            modifier = Modifier.testTag("automations.routine.${item.routineId}.priority.$wire"),
                        )
                    }
                }

                // Per-schedule DB retention cap chips (10 / 25 / 50 / 100 / 250)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(Res.string.schedule_retention_runs_fmt, item.maxStoredRuns),
                        style = Kira.typography.caption,
                        color = Kira.colors.onSurfaceVariant,
                    )
                    listOf(10, 25, 50, 100, 250).forEach { cap ->
                        KiraChip(
                            label = "$cap",
                            selected = item.maxStoredRuns == cap,
                            onClick = { if (!item.busy) onUpdateSettings(item.daemonId, item.routineId, null, cap) },
                            modifier = Modifier.testTag("automations.routine.${item.routineId}.cap.$cap"),
                        )
                    }
                }

                // 1-tap prominent Stop / Resume + Run now + History + Delete controls
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    if (item.enabled) {
                        KiraButton(
                            text = stringResource(Res.string.automations_action_stop),
                            icon = KiraIconKind.STOP,
                            style = KiraButtonStyle.Destructive,
                            enabled = available,
                            onClick = { submit(row, AutomationOperation.STOP) { onToggleEnabled(item.daemonId, item.routineId, false) } },
                            modifier = Modifier.testTag("automations.routine.${item.routineId}.stop"),
                        )
                    } else {
                        KiraButton(
                            text = stringResource(Res.string.automations_action_resume),
                            icon = KiraIconKind.PLAY,
                            style = KiraButtonStyle.Primary,
                            enabled = available,
                            onClick = { submit(row, AutomationOperation.RESUME) { onToggleEnabled(item.daemonId, item.routineId, true) } },
                            modifier = Modifier.testTag("automations.routine.${item.routineId}.resume"),
                        )
                    }
                    KiraButton(
                        text = stringResource(Res.string.automations_action_run_now),
                        icon = KiraIconKind.SPARKLES,
                        style = KiraButtonStyle.Secondary,
                        enabled = available,
                        onClick = { submit(row, AutomationOperation.RUN) { onRunNow(item.daemonId, item.routineId) } },
                        modifier = Modifier.testTag("automations.routine.${item.routineId}.run"),
                    )
                    KiraButton(
                        text = stringResource(Res.string.schedule_history_title),
                        icon = KiraIconKind.HISTORY,
                        style = KiraButtonStyle.Secondary,
                        onClick = { onOpenHistory(item.daemonId, item.routineId, item.name, item.daemonLabel) },
                        modifier = Modifier.testTag("automations.routine.${item.routineId}.history"),
                    )
                    KiraCircleIconButton(
                        icon = KiraIconKind.DELETE,
                        contentDescriptionText = stringResource(Res.string.remove),
                        enabled = available,
                        onClick = { submit(row, AutomationOperation.DELETE) { onDelete(item.daemonId, item.routineId) } },
                        sizeDp = 32,
                        compact = true,
                        modifier = Modifier.testTag("automations.routine.${item.routineId}.delete"),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SavedScriptsTab(
    listState: androidx.compose.foundation.lazy.LazyListState,
    modifier: Modifier = Modifier,
    pending: Map<AutomationRow, AutomationOperation>,
    submit: SubmitOperation,
    scripts: List<ReusableScriptItemUi>,
    workspaces: List<AutomationsWorkspaceOptionUi>,
    schedulingScript: ReusableScriptItemUi?,
    editingDraft: ReusableScriptDraft?,
    onStartSchedule: (ReusableScriptItemUi) -> Unit,
    onCancelSchedule: () -> Unit,
    onConfirmSchedule: (ReusableScriptItemUi, String, String, String, String, String, Int, String) -> Unit,
    onStartNewScript: () -> Unit,
    onStartEditScript: (ReusableScriptItemUi) -> Unit,
    onCancelEdit: () -> Unit,
    onConfirmSaveScript: (String, String, String, String, String, String?) -> Unit,
    onRunScriptNow: (ReusableScriptItemUi) -> Unit,
    onDeleteScript: (ReusableScriptItemUi) -> Unit,
) {
    if (editingDraft != null) {
        Column(
            modifier = modifier.verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ScriptEditorCard(
                draft = editingDraft,
                workspaces = workspaces,
                onCancel = onCancelEdit,
                onSave = onConfirmSaveScript,
            )
        }
        return
    }

    if (schedulingScript != null) {
        Column(
            modifier = modifier.verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ScheduleScriptCard(
                script = schedulingScript,
                workspaces = workspaces,
                onCancel = onCancelSchedule,
                onActivate = { daemonId, name, cronExpr, notifyPolicy, priority, maxStoredRuns, argsJson ->
                    onConfirmSchedule(schedulingScript, daemonId, name, cronExpr, notifyPolicy, priority, maxStoredRuns, argsJson)
                },
            )
        }
        return
    }

    LazyColumn(
        state = listState,
        modifier = modifier,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "scripts-new-button", contentType = "scripts-header") {
            KiraButton(
                text = stringResource(Res.string.automations_action_new_script),
                icon = KiraIconKind.PLUS,
                style = KiraButtonStyle.Secondary,
                onClick = onStartNewScript,
                modifier = Modifier.fillMaxWidth().testTag("automations.script.new"),
            )
        }

        if (scripts.isEmpty()) {
            item(key = "scripts-empty", contentType = "empty") {
                KiraEmptyState(
                    title = stringResource(Res.string.automations_empty_scripts_title),
                    subtitle = stringResource(Res.string.automations_empty_scripts_subtitle),
                    icon = KiraIconKind.TERMINAL,
                )
            }
            return@LazyColumn
        }

        items(scripts, key = { "${it.daemonId.orEmpty()}:${it.target}:${it.id}" }, contentType = { "saved-script" }) { script ->
            val row = AutomationRow(script.daemonId, script.id, true)
            val operation = pending[row]
            val available = operation == null && !script.busy
            KiraCard(
                modifier = Modifier.fillMaxWidth().testTag("automations.script.${script.id}"),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            text = script.name,
                            style = Kira.typography.body.copy(
                                fontWeight = FontWeight.SemiBold,
                                textDirection = TextDirection.Content,
                            ),
                            color = Kira.colors.onSurface,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            KiraStatusPill(text = script.runtime, tone = KiraPillTone.ACCENT)
                            script.daemonLabel?.takeIf { it.isNotBlank() }?.let { lbl ->
                                KiraStatusPill(text = lbl, tone = KiraPillTone.NEUTRAL)
                            }
                            if (script.runCount > 0) {
                                KiraStatusPill(text = "${script.runCount}×", tone = KiraPillTone.NEUTRAL)
                            }
                        }
                    }
                }
                operation?.let { PendingOperation(it) }
                if (script.description.isNotBlank()) {
                    Text(
                        text = script.description,
                        style = Kira.typography.caption.copy(textDirection = TextDirection.Content),
                        color = Kira.colors.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    KiraButton(
                        text = stringResource(Res.string.automations_action_run_now),
                        icon = KiraIconKind.PLAY,
                        enabled = available,
                        onClick = { submit(row, AutomationOperation.RUN) { onRunScriptNow(script) } },
                        modifier = Modifier.testTag("automations.script.${script.id}.run"),
                    )
                    if (script.target == "daemon" && workspaces.isNotEmpty()) {
                        KiraButton(
                            text = stringResource(Res.string.automations_action_schedule),
                            icon = KiraIconKind.CLOCK,
                            style = KiraButtonStyle.Secondary,
                            enabled = available,
                            onClick = { onStartSchedule(script) },
                            modifier = Modifier.testTag("automations.script.${script.id}.schedule"),
                        )
                    }
                    if (script.target == "daemon") {
                        KiraCircleIconButton(
                            icon = KiraIconKind.EDIT,
                            contentDescriptionText = stringResource(Res.string.automations_action_edit),
                            enabled = available,
                            onClick = { onStartEditScript(script) },
                            sizeDp = 32,
                            compact = true,
                            modifier = Modifier.testTag("automations.script.${script.id}.edit"),
                        )
                    }
                    KiraCircleIconButton(
                        icon = KiraIconKind.DELETE,
                        contentDescriptionText = stringResource(Res.string.remove),
                        enabled = available,
                        onClick = { submit(row, AutomationOperation.DELETE) { onDeleteScript(script) } },
                        sizeDp = 32,
                        compact = true,
                        modifier = Modifier.testTag("automations.script.${script.id}.delete"),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScheduleScriptCard(
    script: ReusableScriptItemUi,
    workspaces: List<AutomationsWorkspaceOptionUi>,
    onCancel: () -> Unit,
    onActivate: (
        daemonId: String,
        name: String,
        cronExpr: String,
        notifyPolicy: String,
        priority: String,
        maxStoredRuns: Int,
        argsJson: String,
    ) -> Unit,
) {
    var name by remember(script.id) { mutableStateOf(script.name) }
    var selectedDaemonId by remember(script.id, workspaces) {
        mutableStateOf(
            script.daemonId
                ?: workspaces.firstOrNull { it.online }?.daemonId
                ?: workspaces.firstOrNull()?.daemonId.orEmpty(),
        )
    }
    var cronExpr by remember(script.id) { mutableStateOf(script.defaultCron.ifBlank { "*/2 * * * *" }) }
    var notifyPolicy by remember(script.id) { mutableStateOf(script.defaultNotifyPolicy.ifBlank { "action_or_error" }) }
    var priority by remember(script.id) { mutableStateOf("medium") }
    var maxStoredRuns by remember(script.id) { mutableIntStateOf(50) }
    var argsJson by remember(script.id) { mutableStateOf(script.defaultArgsJson.ifBlank { "{}" }) }

    KiraCard(
        modifier = Modifier.fillMaxWidth().testTag("automations.schedule.form"),
    ) {
        Text(
            text = "${stringResource(Res.string.automations_schedule_title)}: ${script.name}",
            style = Kira.typography.title,
            color = Kira.colors.onSurface,
        )
        Text(
            text = stringResource(Res.string.automations_schedule_name_label),
            style = Kira.typography.caption,
            color = Kira.colors.onSurfaceVariant,
        )
        KiraTextField(
            value = name,
            onValueChange = { name = it },
            placeholder = script.name,
            singleLine = true,
            inputModifier = Modifier.testTag("automations.schedule.name"),
        )
        if (workspaces.size > 1) {
            Text(
                text = stringResource(Res.string.automations_schedule_workspace_label),
                style = Kira.typography.caption,
                color = Kira.colors.onSurfaceVariant,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                workspaces.forEach { ws ->
                    KiraChip(
                        label = ws.label,
                        selected = selectedDaemonId == ws.daemonId,
                        onClick = { selectedDaemonId = ws.daemonId },
                    )
                }
            }
        }
        Text(
            text = stringResource(Res.string.automations_schedule_interval_label),
            style = Kira.typography.caption,
            color = Kira.colors.onSurfaceVariant,
        )
        val presets = listOf(
            "*/2 * * * *" to stringResource(Res.string.automations_interval_2m),
            "*/5 * * * *" to stringResource(Res.string.automations_interval_5m),
            "*/15 * * * *" to stringResource(Res.string.automations_interval_15m),
            "0 * * * *" to stringResource(Res.string.automations_interval_1h),
            "0 9 * * *" to stringResource(Res.string.automations_interval_daily),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            presets.forEach { (expr, lbl) ->
                KiraChip(
                    label = lbl,
                    selected = cronExpr == expr,
                    onClick = { cronExpr = expr },
                )
            }
        }
        KiraTextField(
            value = cronExpr,
            onValueChange = { cronExpr = it },
            placeholder = stringResource(Res.string.automations_schedule_cron_label),
            singleLine = true,
            inputModifier = Modifier.testTag("automations.schedule.cron"),
        )
        Text(
            text = stringResource(Res.string.automations_schedule_notify_label),
            style = Kira.typography.caption,
            color = Kira.colors.onSurfaceVariant,
        )
        val notifyOpts = listOf(
            "action_or_error" to stringResource(Res.string.automations_notify_action_only),
            "every_run" to stringResource(Res.string.automations_notify_every_run),
            "errors_only" to stringResource(Res.string.automations_notify_errors_only),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            notifyOpts.forEach { (wire, lbl) ->
                KiraChip(
                    label = lbl,
                    selected = notifyPolicy == wire,
                    onClick = { notifyPolicy = wire },
                )
            }
        }
        Text(
            text = stringResource(Res.string.schedule_priority_label),
            style = Kira.typography.caption,
            color = Kira.colors.onSurfaceVariant,
        )
        val priorityOpts = listOf(
            "high" to stringResource(Res.string.schedule_priority_high),
            "medium" to stringResource(Res.string.schedule_priority_medium),
            "low" to stringResource(Res.string.schedule_priority_low),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            priorityOpts.forEach { (wire, lbl) ->
                KiraChip(
                    label = lbl,
                    selected = priority == wire,
                    onClick = { priority = wire },
                    modifier = Modifier.testTag("automations.schedule.priority.$wire"),
                )
            }
        }
        Text(
            text = "${stringResource(Res.string.schedule_retention_label)} (${stringResource(Res.string.schedule_retention_runs_fmt, maxStoredRuns)})",
            style = Kira.typography.caption,
            color = Kira.colors.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(10, 25, 50, 100, 250).forEach { cap ->
                KiraChip(
                    label = "$cap",
                    selected = maxStoredRuns == cap,
                    onClick = { maxStoredRuns = cap },
                    modifier = Modifier.testTag("automations.schedule.cap.$cap"),
                )
            }
        }
        Text(
            text = stringResource(Res.string.automations_schedule_args_label),
            style = Kira.typography.caption,
            color = Kira.colors.onSurfaceVariant,
        )
        KiraTextField(
            value = argsJson,
            onValueChange = { argsJson = it },
            placeholder = """{"target":"@user","reply":"..."}""",
            minLines = 2,
            inputModifier = Modifier.testTag("automations.schedule.args"),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            KiraButton(
                text = stringResource(Res.string.cancel),
                style = KiraButtonStyle.Secondary,
                onClick = onCancel,
                modifier = Modifier.weight(1f),
            )
            KiraButton(
                text = stringResource(Res.string.automations_schedule_activate),
                icon = KiraIconKind.CHECK,
                enabled = selectedDaemonId.isNotBlank() && name.trim().isNotEmpty() && cronExpr.trim().isNotEmpty(),
                onClick = {
                    onActivate(
                        selectedDaemonId,
                        name.trim(),
                        cronExpr.trim(),
                        notifyPolicy,
                        priority,
                        maxStoredRuns,
                        argsJson.trim().ifEmpty { "{}" },
                    )
                },
                modifier = Modifier.weight(1.4f).testTag("automations.schedule.activate"),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScriptEditorCard(
    draft: ReusableScriptDraft,
    workspaces: List<AutomationsWorkspaceOptionUi>,
    onCancel: () -> Unit,
    onSave: (id: String, name: String, description: String, runtime: String, source: String, daemonId: String?) -> Unit,
) {
    val isEdit = draft.id.isNotBlank() && draft.source.isNotBlank()
    var scriptId by remember(draft) { mutableStateOf(draft.id) }
    var name by remember(draft) { mutableStateOf(draft.name) }
    var description by remember(draft) { mutableStateOf(draft.description) }
    var runtime by remember(draft) { mutableStateOf(draft.runtime.ifBlank { "python3" }) }
    var source by remember(draft) { mutableStateOf(draft.source) }
    var selectedDaemonId by remember(draft, workspaces) {
        mutableStateOf(
            draft.daemonId
                ?: workspaces.firstOrNull { it.online }?.daemonId
                ?: workspaces.firstOrNull()?.daemonId,
        )
    }

    KiraCard(
        modifier = Modifier.fillMaxWidth().testTag("automations.script.editor"),
    ) {
        Text(
            text = stringResource(
                if (isEdit) Res.string.automations_script_editor_title_edit else Res.string.automations_script_editor_title_new,
            ),
            style = Kira.typography.title,
            color = Kira.colors.onSurface,
        )
        KiraTextField(
            value = scriptId,
            onValueChange = { scriptId = it },
            placeholder = stringResource(Res.string.automations_script_id_placeholder),
            singleLine = true,
            inputModifier = Modifier.testTag("automations.script.editor.id"),
        )
        KiraTextField(
            value = name,
            onValueChange = { name = it },
            placeholder = stringResource(Res.string.automations_script_name_placeholder),
            singleLine = true,
            inputModifier = Modifier.testTag("automations.script.editor.name"),
        )
        KiraTextField(
            value = description,
            onValueChange = { description = it },
            placeholder = stringResource(Res.string.automations_script_desc_placeholder),
            singleLine = true,
            inputModifier = Modifier.testTag("automations.script.editor.desc"),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("python3", "sh", "bash", "node").forEach { rt ->
                KiraChip(label = rt, selected = runtime == rt, onClick = { runtime = rt })
            }
        }
        KiraTextField(
            value = source,
            onValueChange = { source = it },
            placeholder = stringResource(Res.string.automations_script_source_placeholder),
            minLines = 6,
            inputModifier = Modifier.testTag("automations.script.editor.source"),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            KiraButton(
                text = stringResource(Res.string.cancel),
                style = KiraButtonStyle.Secondary,
                onClick = onCancel,
                modifier = Modifier.weight(1f),
            )
            KiraButton(
                text = stringResource(Res.string.automations_script_save),
                icon = KiraIconKind.CHECK,
                enabled = scriptId.trim().isNotEmpty() && name.trim().isNotEmpty() && source.trim().isNotEmpty(),
                onClick = {
                    onSave(scriptId.trim(), name.trim(), description.trim(), runtime, source, selectedDaemonId)
                },
                modifier = Modifier.weight(1.4f).testTag("automations.script.editor.save"),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecentHistoryTab(
    listState: androidx.compose.foundation.lazy.LazyListState,
    modifier: Modifier = Modifier,
    runs: List<AutomationRunHistoryItemUi>,
    showQuietChecks: Boolean,
    onToggleShowQuiet: (Boolean) -> Unit,
) {
    val visibleRuns = remember(runs, showQuietChecks) {
        if (showQuietChecks) runs else runs.filter { !it.isNoop }
    }
    LazyColumn(
        state = listState,
        modifier = modifier,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "history-toggle", contentType = "history-header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(Res.string.automations_show_quiet_checks),
                    style = Kira.typography.label,
                    color = Kira.colors.onSurface,
                )
                KiraSwitch(
                    checked = showQuietChecks,
                    onCheckedChange = onToggleShowQuiet,
                    modifier = Modifier.testTag("automations.history.show-quiet"),
                )
            }
        }

        if (visibleRuns.isEmpty()) {
            item(key = "history-empty", contentType = "empty") {
                KiraEmptyState(
                    title = stringResource(Res.string.automations_empty_history_title),
                    subtitle = stringResource(Res.string.automations_empty_history_subtitle),
                    icon = KiraIconKind.HISTORY,
                )
            }
            return@LazyColumn
        }

        items(visibleRuns, key = { it.id }, contentType = { "history-run" }) { run ->
            val (statusRes, tone) = when (run.status) {
                "failed" -> Res.string.automations_status_failed to KiraPillTone.DANGER
                "noop" -> Res.string.automations_status_noop to KiraPillTone.NEUTRAL
                else -> Res.string.automations_status_action to KiraPillTone.SUCCESS
            }
            KiraCard(
                modifier = Modifier.fillMaxWidth().testTag("automations.history.${run.id}"),
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = run.routineName,
                        style = Kira.typography.label.copy(
                            fontWeight = FontWeight.SemiBold,
                            textDirection = TextDirection.Content,
                        ),
                        color = Kira.colors.onSurface,
                    )
                    KiraStatusPill(text = stringResource(statusRes), tone = tone, showDot = run.status != "noop")
                    KiraStatusPill(text = run.daemonLabel, tone = KiraPillTone.NEUTRAL)
                    Text(
                        text = run.timeLabel,
                        style = Kira.typography.caption,
                        color = Kira.colors.onSurfaceVariant,
                    )
                }
                if (run.summary.isNotBlank()) {
                    Text(
                        text = run.summary,
                        style = Kira.typography.caption.copy(textDirection = TextDirection.Content),
                        color = if (run.status == "failed") Kira.colors.danger else Kira.colors.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

private val CRON_WHITESPACE_REGEX = Regex("\\s+")

internal fun humanizeCronInterval(cronExpr: String): String {
    val clean = cronExpr.trim()
    if (clean.startsWith("once:")) return "One-time"
    val parts = clean.split(CRON_WHITESPACE_REGEX)
    if (parts.size != 5) return clean
    val (min, hour, dom, mon, dow) = parts
    return when {
        min == "*" && hour == "*" && dom == "*" && mon == "*" && dow == "*" -> "Every 1 min"
        min.startsWith("*/") && hour == "*" && dom == "*" && mon == "*" && dow == "*" ->
            "Every ${min.removePrefix("*/")} min"
        min == "0" && hour == "*" && dom == "*" && mon == "*" && dow == "*" -> "Hourly"
        min == "0" && hour.startsWith("*/") && dom == "*" && mon == "*" && dow == "*" ->
            "Every ${hour.removePrefix("*/")} hr"
        min.all(Char::isDigit) && hour.all(Char::isDigit) && dom == "*" && mon == "*" && dow == "*" ->
            "Daily ${hour.padStart(2, '0')}:${min.padStart(2, '0')}"
        else -> clean
    }
}

/**
 * Paginated **Schedule Execution History** bottom sheet opened by tapping any live in-chat
 * schedule card or the History button in Automations. Loads 20 runs/page on scroll and lets the
 * user adjust per-schedule notification priority (`High` / `Medium` / `Low`) and SQLite retention cap.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ScheduleHistorySheet(
    state: ScheduleHistorySheetUiState,
    onLoadMore: () -> Unit,
    onUpdateSettings: (priority: String?, maxStoredRuns: Int?) -> Unit,
    onDismiss: () -> Unit,
) {
    val listState = rememberLazyListState()
    var lastAutoRequestedCount by remember(state.daemonId, state.scheduleId) { mutableIntStateOf(-1) }
    val shouldAutoLoadMore by remember(state.hasMore, state.loadingMore, state.runs.size, lastAutoRequestedCount) {
        derivedStateOf {
            if (!state.hasMore || state.loadingMore || state.runs.isEmpty()) return@derivedStateOf false
            if (state.runs.size <= lastAutoRequestedCount) return@derivedStateOf false
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            lastVisible >= (state.runs.size - 3).coerceAtLeast(0)
        }
    }
    LaunchedEffect(shouldAutoLoadMore) {
        if (shouldAutoLoadMore) {
            lastAutoRequestedCount = state.runs.size
            onLoadMore()
        }
    }

    KiraSheet(onDismiss = onDismiss, preferHalfHeight = false, modifier = Modifier.testTag("schedule.history.sheet")) { close ->
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 5.dp, bottom = 8.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                KiraSectionHeader(
                    icon = KiraIconKind.TERMINAL,
                    title = state.title.ifBlank { stringResource(Res.string.schedule_history_title) },
                    subtitle = if (state.total > 0) {
                        stringResource(Res.string.schedule_history_showing_fmt, state.runs.size, state.total)
                    } else {
                        state.daemonLabel.ifBlank { stringResource(Res.string.schedule_history_title) }
                    },
                    modifier = Modifier.weight(1f),
                )
                KiraCircleIconButton(
                    icon = KiraIconKind.CLOSE,
                    contentDescriptionText = stringResource(Res.string.dismiss),
                    onClick = close,
                    sizeDp = 32,
                    modifier = Modifier.testTag("schedule.history.close"),
                )
            }

            // Inline Priority & Retention Cap controls
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(Res.string.schedule_priority_label),
                        style = Kira.typography.caption,
                        color = Kira.colors.onSurfaceVariant,
                    )
                    listOf(
                        "high" to stringResource(Res.string.schedule_priority_high_short),
                        "medium" to stringResource(Res.string.schedule_priority_medium_short),
                        "low" to stringResource(Res.string.schedule_priority_low_short),
                    ).forEach { (wire, lbl) ->
                        KiraChip(
                            label = lbl,
                            selected = state.priority == wire,
                            onClick = { onUpdateSettings(wire, null) },
                            modifier = Modifier.testTag("schedule.history.priority.$wire"),
                        )
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(Res.string.schedule_retention_runs_fmt, state.maxStoredRuns),
                        style = Kira.typography.caption,
                        color = Kira.colors.onSurfaceVariant,
                    )
                    listOf(10, 25, 50, 100, 250).forEach { cap ->
                        KiraChip(
                            label = "$cap",
                            selected = state.maxStoredRuns == cap,
                            onClick = { onUpdateSettings(null, cap) },
                            modifier = Modifier.testTag("schedule.history.cap.$cap"),
                        )
                    }
                }
            }

            KiraDivider(modifier = Modifier.padding(top = 8.dp))

            if (state.runs.isEmpty() && !state.loading) {
                Box(modifier = Modifier.fillMaxWidth().padding(24.dp)) {
                    KiraEmptyState(
                        title = stringResource(Res.string.schedule_history_title),
                        subtitle = stringResource(Res.string.schedule_history_empty),
                        icon = KiraIconKind.HISTORY,
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                        .testTag("schedule.history.list"),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(state.runs, key = { it.id }, contentType = { "schedule-run" }) { run ->
                        val (statusRes, tone) = when (run.status) {
                            "failed" -> Res.string.automations_status_failed to KiraPillTone.DANGER
                            "noop" -> Res.string.automations_status_noop to KiraPillTone.NEUTRAL
                            else -> Res.string.automations_status_action to KiraPillTone.SUCCESS
                        }
                        KiraCard(
                            modifier = Modifier.fillMaxWidth().testTag("schedule.history.row.${run.id}"),
                        ) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                itemVerticalAlignment = Alignment.CenterVertically,
                            ) {
                                KiraStatusPill(
                                    text = stringResource(statusRes),
                                    tone = tone,
                                    showDot = run.status != "noop",
                                )
                                Text(
                                    text = run.timeLabel,
                                    style = Kira.typography.caption,
                                    color = Kira.colors.onSurfaceVariant,
                                )
                            }
                            if (run.summary.isNotBlank()) {
                                Text(
                                    text = run.summary,
                                    style = Kira.typography.caption.copy(textDirection = TextDirection.Content),
                                    color = if (run.status == "failed") Kira.colors.danger else Kira.colors.onSurface,
                                )
                            }
                        }
                    }
                    item(key = "pagination-footer", contentType = "pagination-footer") {
                        if (state.hasMore) {
                            KiraButton(
                                text = stringResource(Res.string.schedule_history_load_more),
                                style = KiraButtonStyle.Secondary,
                                busy = state.loadingMore,
                                onClick = {
                                    lastAutoRequestedCount = state.runs.size
                                    onLoadMore()
                                },
                                modifier = Modifier.fillMaxWidth().testTag("schedule.history.load-more"),
                            )
                        } else if (state.runs.isNotEmpty()) {
                            Text(
                                text = stringResource(Res.string.schedule_history_all_loaded),
                                style = Kira.typography.caption,
                                color = Kira.colors.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 6.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
