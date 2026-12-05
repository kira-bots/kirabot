@file:OptIn(ExperimentalLayoutApi::class)

package dev.kira.ui.memory

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraApprovalCard
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.components.kiraActionSemantics
import dev.kira.ui.designsystem.components.KiraDialog
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraEmptyState
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraSectionHeader
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.memory_type_preference
import dev.kira.ui.designsystem.resources.memory_type_fact
import dev.kira.ui.designsystem.resources.memory_type_person
import dev.kira.ui.designsystem.resources.memory_type_project
import dev.kira.ui.designsystem.resources.memory_type_decision
import dev.kira.ui.designsystem.resources.memory_type_commitment
import dev.kira.ui.designsystem.resources.memory_type_date
import dev.kira.ui.designsystem.resources.memory_type_instruction
import dev.kira.ui.designsystem.resources.memory_type_context
import dev.kira.ui.designsystem.resources.memory_type_other
import dev.kira.ui.designsystem.resources.memory_scope_space
import dev.kira.ui.designsystem.resources.memory_scope_personal
import dev.kira.ui.designsystem.resources.commitments
import dev.kira.ui.designsystem.resources.confirm_details_kira_noticed_before_saving
import dev.kira.ui.designsystem.resources.external_actions_waiting_for_your_explicit
import dev.kira.ui.designsystem.resources.facts
import dev.kira.ui.designsystem.resources.memory_confirm_named
import dev.kira.ui.designsystem.resources.memory_details_named
import dev.kira.ui.designsystem.resources.memory_review_named
import dev.kira.ui.designsystem.resources.memory_review_action
import dev.kira.ui.designsystem.resources.memory_details_action
import dev.kira.ui.designsystem.resources.memory_filter_all
import dev.kira.ui.designsystem.resources.memory_forget_named
import dev.kira.ui.designsystem.resources.no_matches_in_this_category
import dev.kira.ui.designsystem.resources.nothing_saved_yet
import dev.kira.ui.designsystem.resources.pending_approvals
import dev.kira.ui.designsystem.resources.preferences
import dev.kira.ui.designsystem.resources.preferences_facts_and_commitments_from_your
import dev.kira.ui.designsystem.resources.sensitive
import dev.kira.ui.designsystem.resources.switch_back_to_all_to_see
import dev.kira.ui.designsystem.resources.what_kira_remembers_for_you_stored
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraSpacing
import org.jetbrains.compose.resources.stringResource

@Immutable
data class MemoryItemUi(
    val id: String,
    val type: String,
    val scope: String,
    val displayText: String,
    val status: String,
    val sensitive: Boolean,
)

@Immutable
data class PendingApprovalUi(
    val effectId: String,
    val kind: String,
    val target: String,
    val ceoJson: String,
    val tainted: Boolean,
    val expired: Boolean = false,
)

@Immutable
data class MemoryScreenState(
    val activeMemories: List<MemoryItemUi> = emptyList(),
    val pendingConfirmations: List<MemoryItemUi> = emptyList(),
    val pendingApprovals: List<PendingApprovalUi> = emptyList(),
) {
    fun containsMemory(id: String): Boolean =
        activeMemories.any { it.id == id } || pendingConfirmations.any { it.id == id }
}

private class MemoryInspection(val memoryId: String)

/** Clean personal Memory & Approvals hub with full English/Arabic localization (T-R1-UI-06). */
@Composable
fun MemoryScreen(
    state: MemoryScreenState,
    onConfirmMemory: (String) -> Unit,
    onForgetMemory: (String) -> Unit,
    onApproveEffect: (String) -> Unit,
    onApproveEffectAlways: (String) -> Unit,
    onDenyEffect: (String) -> Unit,
    readDetail: suspend (String) -> MemoryDetailUi?,
    onEditMemory: suspend (String, String) -> MemoryEditResult,
    onOpenSource: (memoryId: String, chatId: String, messageId: String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalKiraStrings.current
    var categoryFilter by rememberSaveable { mutableStateOf("all") }
    var memoryToForget by remember { mutableStateOf<String?>(null) }
    var memoryToInspect by remember { mutableStateOf<MemoryInspection?>(null) }

    val filteredMemories = state.activeMemories.filter { mem ->
        when (categoryFilter) {
            "preference" -> mem.type.contains("pref", ignoreCase = true)
            "fact" -> mem.type.contains("fact", ignoreCase = true) || mem.type.contains("profile", ignoreCase = true)
            "commitment" -> mem.type.contains("commit", ignoreCase = true) || mem.type.contains("task", ignoreCase = true)
            else -> true
        }
    }

    Box(
        modifier = modifier.fillMaxSize().testTag("memory.root"),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            modifier = Modifier
                .widthIn(max = 760.dp)
                .fillMaxSize()
                .padding(horizontal = KiraSpacing.l, vertical = KiraSpacing.m)
                .testTag("memory.list"),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    KiraSectionHeader(
                        title = strings.memoryTitle,
                        subtitle = stringResource(Res.string.what_kira_remembers_for_you_stored),
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        KiraChip(
                            label = stringResource(Res.string.memory_filter_all, state.activeMemories.size),
                            selected = categoryFilter == "all",
                            onClick = { categoryFilter = "all" },
                        )
                        KiraChip(
                            label = stringResource(Res.string.preferences),
                            selected = categoryFilter == "preference",
                            onClick = { categoryFilter = "preference" },
                            modifier = Modifier.testTag("memory.filter.preferences"),
                        )
                        KiraChip(
                            label = stringResource(Res.string.facts),
                            selected = categoryFilter == "fact",
                            onClick = { categoryFilter = "fact" },
                            modifier = Modifier.testTag("memory.filter.facts"),
                        )
                        KiraChip(
                            label = stringResource(Res.string.commitments),
                            selected = categoryFilter == "commitment",
                            onClick = { categoryFilter = "commitment" },
                        )
                    }
                }
            }

            if (state.pendingApprovals.isNotEmpty()) {
                item {
                    KiraSectionHeader(
                        title = stringResource(Res.string.pending_approvals),
                        subtitle = stringResource(Res.string.external_actions_waiting_for_your_explicit),
                    )
                }
                items(state.pendingApprovals, key = { "appr:${it.effectId}" }) { appr ->
                    KiraApprovalCard(
                        effectId = appr.effectId,
                        kind = appr.kind,
                        target = appr.target,
                        ceoJson = appr.ceoJson,
                        tainted = appr.tainted,
                        expired = appr.expired,
                        onApprove = { onApproveEffect(appr.effectId) },
                        onDeny = { onDenyEffect(appr.effectId) },
                        onApproveAlways = if (appr.tainted) null else ({ onApproveEffectAlways(appr.effectId) }),
                    )
                }
            }

            if (state.pendingConfirmations.isNotEmpty()) {
                item {
                    KiraSectionHeader(
                        title = strings.memoryPendingTitle,
                        subtitle = stringResource(Res.string.confirm_details_kira_noticed_before_saving),
                    )
                }
                items(state.pendingConfirmations, key = { "pend:${it.id}" }) { mem ->
                    KiraCard(
                        modifier = Modifier.testTag("memory.pending.${mem.id}"),
                        borderColor = Kira.colors.warning.copy(alpha = 0.35f),
                    ) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            KiraStatusPill(memoryTypeLabel(mem.type), tone = KiraPillTone.WARNING, showDot = true)
                            if (mem.sensitive) KiraStatusPill(stringResource(Res.string.sensitive), tone = KiraPillTone.DANGER)
                        }
                        Text(mem.displayText, style = Kira.typography.body.copy(textDirection = TextDirection.Content), color = Kira.colors.onSurface)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            // Each button names its memory, so a screen reader doesn't hear several identical buttons.
                            val confirmLabel = stringResource(Res.string.memory_confirm_named, mem.displayText)
                            val forgetLabel = stringResource(Res.string.memory_forget_named, mem.displayText)
                            KiraButton(
                                text = strings.confirm,
                                icon = KiraIconKind.CHECK,
                                onClick = { onConfirmMemory(mem.id) },
                                modifier = Modifier
                                    .testTag("memory.confirm.${mem.id}")
                                    .semantics { contentDescription = confirmLabel },
                            )
                            MemoryDetailsButton(mem) { memoryToInspect = MemoryInspection(mem.id) }
                            KiraCircleIconButton(
                                icon = KiraIconKind.DELETE,
                                contentDescriptionText = forgetLabel,
                                onClick = { memoryToForget = mem.id },
                                modifier = Modifier.testTag("memory.forget.pending.${mem.id}"),
                            )
                        }
                    }
                }
            }

            if (filteredMemories.isEmpty()) {
                item {
                    KiraEmptyState(
                        title = if (state.activeMemories.isEmpty()) {
                            stringResource(Res.string.nothing_saved_yet)
                        } else {
                            stringResource(Res.string.no_matches_in_this_category)
                        },
                        subtitle = if (state.activeMemories.isEmpty()) {
                            stringResource(Res.string.preferences_facts_and_commitments_from_your)
                        } else {
                            stringResource(Res.string.switch_back_to_all_to_see)
                        },
                        icon = KiraIconKind.MEMORY,
                    )
                }
            } else {
                itemsIndexed(filteredMemories, key = { _, mem -> mem.id }) { idx, mem ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("memory.item.${mem.id}")
                            .padding(vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = mem.displayText,
                            style = Kira.typography.body.copy(textDirection = TextDirection.Content),
                            color = Kira.colors.onSurface,
                        )
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            KiraStatusPill(memoryTypeLabel(mem.type), tone = KiraPillTone.ACCENT)
                            KiraStatusPill(
                                stringResource(if (mem.scope == "space") Res.string.memory_scope_space else Res.string.memory_scope_personal),
                                tone = KiraPillTone.NEUTRAL,
                            )
                            MemoryDetailsButton(mem) { memoryToInspect = MemoryInspection(mem.id) }
                            val forgetLabel = stringResource(Res.string.memory_forget_named, mem.displayText)
                            KiraCircleIconButton(
                                icon = KiraIconKind.DELETE,
                                contentDescriptionText = forgetLabel,
                                onClick = { memoryToForget = mem.id },
                                modifier = Modifier.testTag("memory.forget.${mem.id}"),
                            )
                        }
                        if (idx < filteredMemories.lastIndex) {
                            Spacer(Modifier.height(4.dp))
                            KiraDivider()
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(8.dp)) }
        }
    }
    memoryToForget?.let { memoryId ->
        KiraDialog(
            title = strings.forgetMemoryTitle,
            modifier = Modifier.testTag("memory.forget.dialog"),
            text = strings.forgetMemoryMessage,
            confirmText = strings.forget,
            dismissText = strings.cancel,
            destructive = true,
            onDismiss = { memoryToForget = null },
            onConfirm = {
                memoryToForget = null
                onForgetMemory(memoryId)
            },
        )
    }
    memoryToInspect?.let { inspection ->
        val memoryId = inspection.memoryId
        val dismiss = { if (memoryToInspect === inspection) memoryToInspect = null }
        if (state.containsMemory(memoryId)) {
            key(inspection) {
                MemoryDetailSheet(
                    memoryId = memoryId,
                    readDetail = readDetail,
                    onEditMemory = onEditMemory,
                    onOpenSource = { chatId, messageId -> onOpenSource(memoryId, chatId, messageId) },
                    onDismiss = dismiss,
                )
            }
        } else {
            LaunchedEffect(inspection) { dismiss() }
        }
    }
}

@Composable
private fun MemoryDetailsButton(memory: MemoryItemUi, onClick: () -> Unit) {
    val pending = memory.status == "pending_confirmation"
    val label = stringResource(if (pending) Res.string.memory_review_named else Res.string.memory_details_named, memory.displayText)
    KiraButton(
        text = stringResource(if (pending) Res.string.memory_review_action else Res.string.memory_details_action),
        onClick = onClick,
        style = KiraButtonStyle.Secondary,
        modifier = Modifier.testTag("memory.details.${memory.id}").kiraActionSemantics(label, Role.Button, onClick = onClick),
    )
}

@Composable
internal fun memoryTypeLabel(type: String): String = stringResource(
    when (type) {
        "preference" -> Res.string.memory_type_preference
        "fact" -> Res.string.memory_type_fact
        "person" -> Res.string.memory_type_person
        "project" -> Res.string.memory_type_project
        "decision" -> Res.string.memory_type_decision
        "commitment" -> Res.string.memory_type_commitment
        "date" -> Res.string.memory_type_date
        "instruction" -> Res.string.memory_type_instruction
        "context" -> Res.string.memory_type_context
        else -> Res.string.memory_type_other
    },
)
