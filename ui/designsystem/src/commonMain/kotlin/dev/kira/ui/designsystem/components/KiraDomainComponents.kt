package dev.kira.ui.designsystem.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraRadius
import dev.kira.ui.designsystem.theme.KiraSpacing

/** Elevated Kira surface card with consistent corner radius and border (T-R1-UI-02). */
@Composable
fun KiraCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    containerColor: Color = Kira.colors.surfaceVariant,
    content: @Composable ColumnScope.() -> Unit,
) {
    val clickMod = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
    Surface(
        modifier = modifier.fillMaxWidth().then(clickMod),
        shape = RoundedCornerShape(KiraRadius.l),
        color = containerColor,
        border = BorderStroke(1.dp, Kira.colors.outline.copy(alpha = 0.25f)),
    ) {
        Column(
            modifier = Modifier.padding(KiraSpacing.l),
            verticalArrangement = Arrangement.spacedBy(KiraSpacing.s),
            content = content,
        )
    }
}

enum class KiraPillTone { NEUTRAL, ACCENT, SUCCESS, WARNING, DANGER }

/** Compact status pill with WCAG-AA contrast roles (T-R1-UI-02). */
@Composable
fun KiraStatusPill(
    text: String,
    tone: KiraPillTone = KiraPillTone.NEUTRAL,
    modifier: Modifier = Modifier,
) {
    val fg = when (tone) {
        KiraPillTone.NEUTRAL -> Kira.colors.onSurfaceVariant
        KiraPillTone.ACCENT -> Kira.colors.accent
        KiraPillTone.SUCCESS -> Kira.colors.success
        KiraPillTone.WARNING -> Kira.colors.warning
        KiraPillTone.DANGER -> Kira.colors.danger
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(KiraRadius.xl))
            .background(fg.copy(alpha = 0.14f))
            .padding(horizontal = KiraSpacing.m, vertical = KiraSpacing.xs),
    ) {
        Text(text, style = Kira.typography.caption, color = fg)
    }
}

/** Interactive chip for space switching, filters, quick templates, and "Remembered" indicators. */
@Composable
fun KiraChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bg = if (selected) Kira.colors.primary else Kira.colors.surfaceVariant
    val fg = if (selected) Kira.colors.onPrimary else Kira.colors.onSurface
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(KiraRadius.xl))
            .background(bg)
            .clickable(onClick = onClick)
            .semantics { role = Role.Button; contentDescription = label }
            .padding(horizontal = KiraSpacing.m, vertical = KiraSpacing.s),
    ) {
        Text(label, style = Kira.typography.label, color = fg)
    }
}

/** Standard Kira single- or multi-line text field. */
@Composable
fun KiraTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else 6,
    enabled: Boolean = true,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        placeholder = { Text(placeholder, style = Kira.typography.body, color = Kira.colors.onSurfaceVariant) },
        singleLine = singleLine,
        maxLines = maxLines,
        enabled = enabled,
        shape = RoundedCornerShape(KiraRadius.m),
    )
}

@Composable
fun KiraSectionHeader(title: String, modifier: Modifier = Modifier, subtitle: String? = null) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(KiraSpacing.xs)) {
        Text(title, style = Kira.typography.title, color = Kira.colors.onSurface)
        if (!subtitle.isNullOrBlank()) {
            Text(subtitle, style = Kira.typography.caption, color = Kira.colors.onSurfaceVariant)
        }
    }
}

@Composable
fun KiraEmptyState(
    title: String,
    subtitle: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    KiraCard(modifier = modifier) {
        Text(title, style = Kira.typography.title, color = Kira.colors.onSurface)
        Text(subtitle, style = Kira.typography.body, color = Kira.colors.onSurfaceVariant)
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(KiraSpacing.xs))
            KiraButton(actionLabel, onClick = onAction)
        }
    }
}

@Composable
fun KiraErrorBanner(
    message: String,
    retryLabel: String? = null,
    onRetry: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    KiraCard(
        modifier = modifier,
        containerColor = Kira.colors.danger.copy(alpha = 0.10f),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(message, style = Kira.typography.label, color = Kira.colors.danger, modifier = Modifier.weight(1f))
            if (retryLabel != null && onRetry != null) {
                Spacer(Modifier.width(KiraSpacing.s))
                KiraButton(retryLabel, onClick = onRetry, style = KiraButtonStyle.Secondary)
            }
        }
    }
}

@Composable
fun KiraSkeletonLine(modifier: Modifier = Modifier, heightDp: Int = 14) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(heightDp.dp)
            .clip(RoundedCornerShape(KiraRadius.s))
            .background(Kira.colors.outline.copy(alpha = 0.2f)),
    )
}

/**
 * Chat message bubble supporting user, assistant, streaming, stopped/interrupted/failed badges,
 * provenance citations, and action callbacks (T-R1-UI-02, T-R1-UI-04).
 */
@Composable
fun KiraMessageBubble(
    roleLabel: String,
    text: String,
    isUser: Boolean,
    stateLabel: String? = null,
    citations: List<String> = emptyList(),
    modifier: Modifier = Modifier,
) {
    val bg = if (isUser) Kira.colors.primary.copy(alpha = 0.12f) else Kira.colors.surfaceVariant
    KiraCard(modifier = modifier, containerColor = bg) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(roleLabel, style = Kira.typography.label, color = Kira.colors.onSurfaceVariant)
            if (!stateLabel.isNullOrBlank()) {
                val tone = when (stateLabel.lowercase()) {
                    "streaming" -> KiraPillTone.ACCENT
                    "failed", "interrupted" -> KiraPillTone.DANGER
                    "stopped", "queued" -> KiraPillTone.WARNING
                    else -> KiraPillTone.NEUTRAL
                }
                KiraStatusPill(stateLabel, tone = tone)
            }
        }
        Text(text, style = Kira.typography.body, color = Kira.colors.onSurface)
        if (citations.isNotEmpty()) {
            Text(
                citations.joinToString("  "),
                style = Kira.typography.caption,
                color = Kira.colors.accent,
            )
        }
    }
}

/**
 * Approval card for consequential external writes (T-R1-UI-06, ADR-013, AT-ORCH-03):
 * shows human summary, taint warning when applicable, toggleable raw canonical CEO JSON,
 * disables standing-rule creation when tainted, and guards against double-taps.
 */
@Composable
fun KiraApprovalCard(
    effectId: String,
    kind: String,
    target: String,
    ceoJson: String,
    tainted: Boolean,
    expired: Boolean,
    onApprove: () -> Unit,
    onDeny: () -> Unit,
    onApproveAlways: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    var decided by remember(effectId) { mutableStateOf(false) }
    var showRaw by remember(effectId) { mutableStateOf(false) }
    val canAct = !decided && !expired

    KiraCard(
        modifier = modifier.testTag("approval.card.$effectId"),
        containerColor = Kira.colors.surfaceVariant,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Approve action: $kind", style = Kira.typography.title, color = Kira.colors.onSurface)
            if (tainted) {
                KiraStatusPill("Untrusted context", tone = KiraPillTone.WARNING)
            } else if (expired) {
                KiraStatusPill("Expired", tone = KiraPillTone.DANGER)
            }
        }
        Text("Target: $target", style = Kira.typography.body, color = Kira.colors.onSurfaceVariant)
        if (tainted) {
            Text(
                "This run read external content. Standing rules are disabled; review the exact payload carefully.",
                style = Kira.typography.caption,
                color = Kira.colors.warning,
            )
        }
        KiraButton(
            text = if (showRaw) "Hide canonical JSON" else "Inspect canonical JSON",
            onClick = { showRaw = !showRaw },
            style = KiraButtonStyle.Secondary,
            modifier = Modifier.testTag("approval.raw.$effectId"),
        )
        if (showRaw) {
            Text(
                ceoJson,
                style = Kira.typography.caption.copy(fontFamily = FontFamily.Monospace),
                color = Kira.colors.onSurface,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(KiraSpacing.s)) {
            KiraButton(
                text = "Approve",
                onClick = { decided = true; onApprove() },
                enabled = canAct,
                modifier = Modifier.testTag("approval.approve.$effectId"),
            )
            if (!tainted && onApproveAlways != null) {
                KiraButton(
                    text = "Always allow",
                    onClick = { decided = true; onApproveAlways() },
                    enabled = canAct,
                    style = KiraButtonStyle.Secondary,
                    modifier = Modifier.testTag("approval.always.$effectId"),
                )
            }
            KiraButton(
                text = "Deny",
                onClick = { decided = true; onDeny() },
                enabled = canAct,
                style = KiraButtonStyle.Destructive,
                modifier = Modifier.testTag("approval.deny.$effectId"),
            )
        }
    }
}
