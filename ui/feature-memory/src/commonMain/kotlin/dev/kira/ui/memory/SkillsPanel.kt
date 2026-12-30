@file:OptIn(ExperimentalLayoutApi::class)

package dev.kira.ui.memory

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraDialog
import dev.kira.ui.designsystem.components.KiraEmptyState
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraSegmentedControl
import dev.kira.ui.designsystem.components.KiraSheet
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.close
import dev.kira.ui.designsystem.resources.skills_activation_always
import dev.kira.ui.designsystem.resources.skills_activation_on_demand
import dev.kira.ui.designsystem.resources.skills_add_action
import dev.kira.ui.designsystem.resources.skills_body_label
import dev.kira.ui.designsystem.resources.skills_body_placeholder
import dev.kira.ui.designsystem.resources.skills_delete_action
import dev.kira.ui.designsystem.resources.skills_delete_confirm_body
import dev.kira.ui.designsystem.resources.skills_delete_confirm_title
import dev.kira.ui.designsystem.resources.skills_demote_action
import dev.kira.ui.designsystem.resources.skills_description_label
import dev.kira.ui.designsystem.resources.skills_description_placeholder
import dev.kira.ui.designsystem.resources.skills_edit_action
import dev.kira.ui.designsystem.resources.skills_editor_title_edit
import dev.kira.ui.designsystem.resources.skills_editor_title_new
import dev.kira.ui.designsystem.resources.skills_empty_subtitle
import dev.kira.ui.designsystem.resources.skills_empty_title
import dev.kira.ui.designsystem.resources.skills_import_action
import dev.kira.ui.designsystem.resources.skills_import_hint
import dev.kira.ui.designsystem.resources.skills_import_placeholder
import dev.kira.ui.designsystem.resources.skills_import_title
import dev.kira.ui.designsystem.resources.skills_name_label
import dev.kira.ui.designsystem.resources.skills_name_placeholder
import dev.kira.ui.designsystem.resources.skills_review_sha
import dev.kira.ui.designsystem.resources.skills_review_title
import dev.kira.ui.designsystem.resources.skills_review_trust_action
import dev.kira.ui.designsystem.resources.skills_review_warning
import dev.kira.ui.designsystem.resources.skills_save_action
import dev.kira.ui.designsystem.resources.skills_slug_label
import dev.kira.ui.designsystem.resources.skills_slug_placeholder
import dev.kira.ui.designsystem.resources.skills_subtitle
import dev.kira.ui.designsystem.resources.skills_trust_confirm
import dev.kira.ui.designsystem.resources.skills_trust_imported
import dev.kira.ui.designsystem.resources.skills_trust_verified
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.graphics.Color
import dev.kira.ui.kit.theme.KiraSpacing
import dev.kira.ui.kit.theme.Kira
import org.jetbrains.compose.resources.stringResource

@Immutable
data class SkillItemUi(
    val id: String,
    val slug: String,
    val name: String,
    val description: String,
    /** `"always"` or `"on_demand"`. */
    val activation: String,
    /** `"user_authored"` or `"imported"`. */
    val trust: String,
    val sha256: String,
    val bodyMd: String,
    val isGlobal: Boolean = false,
) {
    val isAlways: Boolean get() = activation == "always"
    val isImported: Boolean get() = trust != "user_authored"
}

@Immutable
data class SkillDraftInput(
    val id: String? = null,
    val slug: String,
    val name: String,
    val description: String,
    val activation: String,
    val bodyMd: String,
)

/** Renders the Space-Scoped Markdown Skills & Playbooks tab inside [MemoryScreen]. */
internal fun LazyListScope.skillsTabItems(
    skills: List<SkillItemUi>,
    skillError: String? = null,
    onNewSkill: () -> Unit,
    onImportSkill: () -> Unit,
    onEditSkill: (SkillItemUi) -> Unit,
    onToggleActivation: (SkillItemUi) -> Unit,
    onReviewSkill: (SkillItemUi) -> Unit,
    onDemoteSkill: (SkillItemUi) -> Unit,
    onRequestDelete: (SkillItemUi) -> Unit,
) {
    item(key = "skills.header", contentType = "skills-header") {
        Column(
            modifier = Modifier.padding(horizontal = KiraSpacing.l),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(Res.string.skills_subtitle),
                style = Kira.typography.caption,
                color = Kira.colors.onSurfaceVariant,
            )
            if (!skillError.isNullOrBlank()) {
                KiraStatusPill(
                    text = skillError,
                    tone = KiraPillTone.DANGER,
                    modifier = Modifier.testTag("skills.error"),
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                KiraButton(
                    text = stringResource(Res.string.skills_add_action),
                    icon = KiraIconKind.PLUS,
                    onClick = onNewSkill,
                    modifier = Modifier.testTag("skills.add"),
                )
                KiraButton(
                    text = stringResource(Res.string.skills_import_action),
                    icon = KiraIconKind.DOWNLOAD,
                    style = KiraButtonStyle.Secondary,
                    onClick = onImportSkill,
                    modifier = Modifier.testTag("skills.import"),
                )
            }
        }
    }

    if (skills.isEmpty()) {
        item(key = "skills.empty", contentType = "empty-state") {
            KiraEmptyState(
                icon = KiraIconKind.SPARKLES,
                title = stringResource(Res.string.skills_empty_title),
                subtitle = stringResource(Res.string.skills_empty_subtitle),
                modifier = Modifier.padding(horizontal = KiraSpacing.l).testTag("skills.empty"),
            )
        }
    } else {
        items(skills, key = { "skill.${it.id}" }, contentType = { "skill-card" }) { skill ->
            SkillCard(
                skill = skill,
                onEdit = { onEditSkill(skill) },
                onToggleActivation = { onToggleActivation(skill) },
                onReview = { onReviewSkill(skill) },
                onDemote = { onDemoteSkill(skill) },
                onDelete = { onRequestDelete(skill) },
            )
        }
    }
}

@Composable
private fun SkillCard(
    skill: SkillItemUi,
    onEdit: () -> Unit,
    onToggleActivation: () -> Unit,
    onReview: () -> Unit,
    onDemote: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = Kira.colors
    KiraCard(
        borderColor = if (skill.isImported) colors.warning.copy(alpha = 0.35f) else Color.Transparent,
        modifier = Modifier.padding(horizontal = KiraSpacing.l).testTag("skills.item.${skill.slug}"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "/${skill.slug}",
                style = Kira.typography.label.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold),
                color = colors.primary,
            )
            Text(
                text = skill.name,
                style = Kira.typography.body.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        if (skill.description.isNotBlank()) {
            Text(
                text = skill.description,
                style = Kira.typography.caption,
                color = colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            KiraStatusPill(
                text = stringResource(
                    if (skill.isAlways) Res.string.skills_activation_always else Res.string.skills_activation_on_demand,
                ),
                tone = if (skill.isAlways) KiraPillTone.ACCENT else KiraPillTone.NEUTRAL,
            )
            KiraStatusPill(
                text = stringResource(
                    if (skill.isImported) Res.string.skills_trust_imported else Res.string.skills_trust_verified,
                ),
                tone = if (skill.isImported) KiraPillTone.WARNING else KiraPillTone.SUCCESS,
                showDot = true,
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (skill.isImported) {
                KiraButton(
                    text = stringResource(Res.string.skills_review_trust_action),
                    icon = KiraIconKind.SHIELD,
                    onClick = onReview,
                    modifier = Modifier.testTag("skills.review.${skill.slug}"),
                )
            } else {
                KiraChip(
                    label = stringResource(
                        if (skill.isAlways) Res.string.skills_activation_on_demand else Res.string.skills_activation_always,
                    ),
                    selected = false,
                    onClick = onToggleActivation,
                    modifier = Modifier.testTag("skills.toggle.${skill.slug}"),
                )
                KiraChip(
                    label = stringResource(Res.string.skills_demote_action),
                    selected = false,
                    onClick = onDemote,
                    modifier = Modifier.testTag("skills.demote.${skill.slug}"),
                )
            }
            KiraChip(
                label = stringResource(Res.string.skills_edit_action),
                selected = false,
                onClick = onEdit,
                modifier = Modifier.testTag("skills.edit.${skill.slug}"),
            )
            KiraChip(
                label = stringResource(Res.string.skills_delete_action),
                selected = false,
                onClick = onDelete,
                modifier = Modifier.testTag("skills.delete.${skill.slug}"),
            )
        }
    }
}

@Composable
internal fun SkillEditorSheet(
    editing: SkillItemUi?,
    onSave: (SkillDraftInput) -> Unit,
    onDismiss: () -> Unit,
) {
    var slug by remember(editing?.id) { mutableStateOf(editing?.slug.orEmpty()) }
    var name by remember(editing?.id) { mutableStateOf(editing?.name.orEmpty()) }
    var description by remember(editing?.id) { mutableStateOf(editing?.description.orEmpty()) }
    var activationIndex by remember(editing?.id) { mutableIntStateOf(if (editing?.isAlways == true) 1 else 0) }
    var bodyMd by remember(editing?.id) { mutableStateOf(editing?.bodyMd.orEmpty()) }

    val canSave = slug.trim().isNotEmpty() && name.trim().isNotEmpty() && bodyMd.trim().isNotEmpty()

    KiraSheet(
        onDismiss = onDismiss,
        preferHalfHeight = false,
        modifier = Modifier.testTag("skills.editor.sheet"),
    ) { close ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(if (editing == null) Res.string.skills_editor_title_new else Res.string.skills_editor_title_edit),
                    style = Kira.typography.title,
                    color = Kira.colors.onSurface,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                KiraCircleIconButton(
                    icon = KiraIconKind.CLOSE,
                    contentDescriptionText = stringResource(Res.string.close),
                    onClick = close,
                    sizeDp = 32,
                    modifier = Modifier.testTag("skills.editor.close"),
                )
            }
            if (editing == null) {
                Text(
                    text = stringResource(Res.string.skills_slug_label),
                    style = Kira.typography.caption,
                    color = Kira.colors.onSurfaceVariant,
                )
                KiraTextField(
                    value = slug,
                    onValueChange = { slug = it },
                    placeholder = stringResource(Res.string.skills_slug_placeholder),
                    modifier = Modifier.fillMaxWidth(),
                    inputModifier = Modifier.testTag("skills.editor.slug"),
                )
            }
            Text(
                text = stringResource(Res.string.skills_name_label),
                style = Kira.typography.caption,
                color = Kira.colors.onSurfaceVariant,
            )
            KiraTextField(
                value = name,
                onValueChange = { name = it },
                placeholder = stringResource(Res.string.skills_name_placeholder),
                modifier = Modifier.fillMaxWidth(),
                inputModifier = Modifier.testTag("skills.editor.name"),
            )
            Text(
                text = stringResource(Res.string.skills_description_label),
                style = Kira.typography.caption,
                color = Kira.colors.onSurfaceVariant,
            )
            KiraTextField(
                value = description,
                onValueChange = { description = it },
                placeholder = stringResource(Res.string.skills_description_placeholder),
                modifier = Modifier.fillMaxWidth(),
                inputModifier = Modifier.testTag("skills.editor.description"),
            )
            KiraSegmentedControl(
                options = listOf(
                    stringResource(Res.string.skills_activation_on_demand),
                    stringResource(Res.string.skills_activation_always),
                ),
                selectedIndex = activationIndex,
                onSelect = { activationIndex = it },
                modifier = Modifier.fillMaxWidth().testTag("skills.editor.activation"),
            )
            Text(
                text = stringResource(Res.string.skills_body_label),
                style = Kira.typography.caption,
                color = Kira.colors.onSurfaceVariant,
            )
            KiraTextField(
                value = bodyMd,
                onValueChange = { bodyMd = it },
                placeholder = stringResource(Res.string.skills_body_placeholder),
                singleLine = false,
                modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp),
                inputModifier = Modifier.testTag("skills.editor.body"),
            )
            KiraButton(
                text = stringResource(Res.string.skills_save_action),
                icon = KiraIconKind.CHECK,
                enabled = canSave,
                onClick = {
                    onSave(
                        SkillDraftInput(
                            id = editing?.id,
                            slug = slug.trim(),
                            name = name.trim(),
                            description = description.trim(),
                            activation = if (activationIndex == 1) "always" else "on_demand",
                            bodyMd = bodyMd,
                        ),
                    )
                    close()
                },
                modifier = Modifier.fillMaxWidth().testTag("skills.editor.save"),
            )
        }
    }
}

@Composable
internal fun SkillImportSheet(
    onImport: (rawMarkdown: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var markdown by remember { mutableStateOf("") }
    KiraSheet(
        onDismiss = onDismiss,
        preferHalfHeight = false,
        modifier = Modifier.testTag("skills.import.sheet"),
    ) { close ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(Res.string.skills_import_title),
                    style = Kira.typography.title,
                    color = Kira.colors.onSurface,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                KiraCircleIconButton(
                    icon = KiraIconKind.CLOSE,
                    contentDescriptionText = stringResource(Res.string.close),
                    onClick = close,
                    sizeDp = 32,
                    modifier = Modifier.testTag("skills.import.close"),
                )
            }
            Text(
                text = stringResource(Res.string.skills_import_hint),
                style = Kira.typography.caption,
                color = Kira.colors.warning,
            )
            KiraTextField(
                value = markdown,
                onValueChange = { markdown = it },
                placeholder = stringResource(Res.string.skills_import_placeholder),
                singleLine = false,
                modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp),
                inputModifier = Modifier.testTag("skills.import.body"),
            )
            KiraButton(
                text = stringResource(Res.string.skills_import_action),
                icon = KiraIconKind.DOWNLOAD,
                enabled = markdown.isNotBlank(),
                onClick = {
                    onImport(markdown)
                    close()
                },
                modifier = Modifier.fillMaxWidth().testTag("skills.import.confirm"),
            )
        }
    }
}

@Composable
internal fun SkillReviewSheet(
    skill: SkillItemUi,
    onPromote: (id: String) -> Unit,
    onDismiss: () -> Unit,
) {
    KiraSheet(
        onDismiss = onDismiss,
        preferHalfHeight = false,
        modifier = Modifier.testTag("skills.review.sheet"),
    ) { close ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(Res.string.skills_review_title),
                    style = Kira.typography.title,
                    color = Kira.colors.onSurface,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                KiraCircleIconButton(
                    icon = KiraIconKind.CLOSE,
                    contentDescriptionText = stringResource(Res.string.close),
                    onClick = close,
                    sizeDp = 32,
                    modifier = Modifier.testTag("skills.review.close"),
                )
            }
            Text(
                text = "/${skill.slug} · ${skill.name}",
                style = Kira.typography.body.copy(fontWeight = FontWeight.SemiBold),
                color = Kira.colors.onSurface,
            )
            Text(
                text = stringResource(Res.string.skills_review_warning),
                style = Kira.typography.caption,
                color = Kira.colors.warning,
            )
            Text(
                text = stringResource(Res.string.skills_review_sha, skill.sha256.take(16)),
                style = Kira.typography.caption.copy(fontFamily = FontFamily.Monospace),
                color = Kira.colors.onSurfaceVariant,
            )
            KiraCard {
                Text(
                    text = skill.bodyMd,
                    style = Kira.typography.caption.copy(fontFamily = FontFamily.Monospace),
                    color = Kira.colors.onSurface,
                )
            }
            KiraButton(
                text = stringResource(Res.string.skills_trust_confirm),
                icon = KiraIconKind.SHIELD,
                onClick = {
                    onPromote(skill.id)
                    close()
                },
                modifier = Modifier.fillMaxWidth().testTag("skills.review.confirm"),
            )
        }
    }
}

@Composable
internal fun SkillDeleteConfirmDialog(
    skill: SkillItemUi,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val strings = LocalKiraStrings.current
    KiraDialog(
        title = stringResource(Res.string.skills_delete_confirm_title),
        text = stringResource(Res.string.skills_delete_confirm_body, skill.slug),
        confirmText = stringResource(Res.string.skills_delete_action),
        dismissText = strings.cancel,
        destructive = true,
        onConfirm = onConfirm,
        onDismiss = onDismiss,
        modifier = Modifier.testTag("skills.delete.dialog"),
    )
}
