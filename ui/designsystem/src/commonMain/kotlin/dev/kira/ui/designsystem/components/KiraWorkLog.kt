@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@file:Suppress("DEPRECATION")

package dev.kira.ui.designsystem.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.inbox_status_denied
import dev.kira.ui.designsystem.resources.paused
import dev.kira.ui.designsystem.resources.tools_running_fmt
import dev.kira.ui.designsystem.resources.tools_untrusted_hint
import dev.kira.ui.designsystem.resources.tools_used_one_fmt
import dev.kira.ui.designsystem.resources.tools_used_summary_fmt
import dev.kira.ui.designsystem.resources.worklog_collapse
import dev.kira.ui.designsystem.resources.worklog_partial
import dev.kira.ui.designsystem.resources.worklog_pending
import dev.kira.ui.designsystem.resources.worklog_thinking
import dev.kira.ui.designsystem.resources.worklog_thought
import dev.kira.ui.designsystem.resources.worklog_tool_failed
import dev.kira.ui.designsystem.resources.worklog_tool_running
import dev.kira.ui.designsystem.resources.worklog_tool_waiting
import dev.kira.ui.designsystem.resources.worklog_warning
import dev.kira.ui.kit.theme.Kira
import dev.kira.ui.kit.theme.LocalKiraReducedMotion
import org.jetbrains.compose.resources.stringResource

private val WorkLogCardShape = RoundedCornerShape(17.dp)
private val WorkLogRowShape = RoundedCornerShape(8.dp)

private val JSON_PREVIEW_REGEXES: Map<String, Regex> = listOf(
    "query", "url", "action", "ref", "element_label", "secret_key",
).associateWith { key -> Regex(""""$key"\s*:\s*"([^"]{1,80})"""") }

@Immutable
data class WorkLogToolItem(
    val id: String,
    val tool: String,
    val status: String,
    val durationMs: Long? = null,
    val tainted: Boolean = false,
    val argsPreview: String = "",
)

private fun formatCompactDurationMs(ms: Long): String = when {
    ms < 1_000L -> "${ms}ms"
    ms < 60_000L -> "${((ms + 50L) / 100L) / 10.0}s"
    else -> "${ms / 60_000L}m ${(ms % 60_000L) / 1_000L}s"
}

private fun friendlyToolIcon(tool: String): KiraIconKind = when {
    tool.startsWith("browser_") -> KiraIconKind.GLOBE
    tool == "web_search" || tool == "web_fetch" || tool == "url_read" -> KiraIconKind.SEARCH
    tool.startsWith("memory_") || tool.startsWith("note_") -> KiraIconKind.MEMORY
    tool.startsWith("t3_") || tool.startsWith("daemon_") -> KiraIconKind.TERMINAL
    tool.startsWith("calendar_") || tool.startsWith("reminder_") -> KiraIconKind.CLOCK
    else -> KiraIconKind.SPARKLES
}

private fun extractJsonPreviewField(raw: String, key: String): String? {
    val pattern = JSON_PREVIEW_REGEXES[key] ?: Regex(""""$key"\s*:\s*"([^"]{1,80})"""")
    return pattern.find(raw)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
}

private fun friendlyToolSummary(tool: String, argsPreview: String): String {
    val trimmedArgs = argsPreview.trim()
    return when (tool) {
        "web_search" -> extractJsonPreviewField(trimmedArgs, "query")?.let { "Searched · $it" } ?: "Searched web"
        "web_fetch", "url_read" -> extractJsonPreviewField(trimmedArgs, "url")
            ?.removePrefix("https://")?.removePrefix("http://")?.substringBefore('/')
            ?.let { "Read · $it" } ?: "Read webpage"
        "browser_open" -> extractJsonPreviewField(trimmedArgs, "url")
            ?.removePrefix("https://")?.removePrefix("http://")?.take(42)
            ?.let { "Opened $it" } ?: "Opened page"
        "browser_snapshot" -> extractJsonPreviewField(trimmedArgs, "query")
            ?.let { "Scanned page · $it" } ?: "Scanned page"
        "browser_interact", "browser_commit" -> {
            val action = extractJsonPreviewField(trimmedArgs, "action") ?: "action"
            val ref = extractJsonPreviewField(trimmedArgs, "ref")
            val label = extractJsonPreviewField(trimmedArgs, "element_label")
            val target = label ?: ref
            val verb = action.replace('_', ' ').replaceFirstChar { it.uppercase() }
            if (target != null) "$verb · $target" else "Browser · $verb"
        }
        "browser_fill_secret" -> extractJsonPreviewField(trimmedArgs, "secret_key")
            ?.let { "Filled encrypted secret · $it" } ?: "Filled encrypted secret"
        "browser_request_secret" -> extractJsonPreviewField(trimmedArgs, "secret_key")
            ?.let { "Requested secret · $it" } ?: "Requested secret"
        "browser_close" -> "Closed browser"
        "memory_search" -> extractJsonPreviewField(trimmedArgs, "query")?.let { "Memory · $it" } ?: "Searched memory"
        "history_search" -> extractJsonPreviewField(trimmedArgs, "query")?.let { "History · $it" } ?: "Searched history"
        else -> tool.replace('_', ' ').replaceFirstChar { it.uppercase() }
    }
}

internal fun workLogTone(status: String): KiraPillTone = when (status.trim().lowercase()) {
    "succeeded", "ok" -> KiraPillTone.SUCCESS
    "partial_failure", "warning", "paused", "awaiting_approval" -> KiraPillTone.WARNING
    "failed", "error", "denied" -> KiraPillTone.DANGER
    "running", "pending" -> KiraPillTone.ACCENT
    else -> KiraPillTone.NEUTRAL
}

@Composable
private fun WorkLogDot(animating: Boolean, color: Color, modifier: Modifier = Modifier) {
    // Defer opacity read to the draw phase via graphicsLayer {} so pulsing dots trigger zero recompositions.
    // Never run infinite animations when idle/non-streaming (prevents battery drain & iOS AXe stalls).
    val opacityState: State<Float>? = if (animating && !LocalKiraReducedMotion.current) {
        rememberInfiniteTransition(label = "tool").animateFloat(
            initialValue = 0.38f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(720), RepeatMode.Reverse),
            label = "tool activity",
        )
    } else {
        null
    }
    Box(
        modifier
            .size(7.dp)
            .graphicsLayer { alpha = opacityState?.value ?: 1f }
            .background(color, CircleShape),
    )
}

/**
 * Sleek collapsible reasoning + tool-execution work log card.
 * Collapsed by default into one compact summary pill (`Used N tools · X.Xs` or live running status);
 * expands to crisp 1-line human-readable rows that reveal raw JSON args only when individually tapped.
 */
@Composable
fun KiraWorkLogAccordion(
    messageId: String,
    reasoningSummary: String?,
    toolCalls: List<WorkLogToolItem>,
    streaming: Boolean,
    modifier: Modifier = Modifier,
    onReasoningExpand: () -> Unit = {},
    onReasoningCollapse: () -> Unit = {},
) {
    if (reasoningSummary.isNullOrBlank() && toolCalls.isEmpty()) return
    val clipboard = LocalClipboardManager.current
    var expanded by remember(messageId) { mutableStateOf(false) }
    var expandedToolId by remember(messageId) { mutableStateOf<String?>(null) }
    val colors = Kira.colors
    val toggle = {
        if (expanded) onReasoningCollapse() else onReasoningExpand()
        expanded = !expanded
    }
    val totalMs = remember(toolCalls) { toolCalls.mapNotNull { it.durationMs }.sum().takeIf { it > 0L } }
    val runningTool = remember(toolCalls, streaming) {
        if (streaming) toolCalls.lastOrNull { workLogTone(it.status) == KiraPillTone.ACCENT } else null
    }
    val headerText = when {
        streaming && runningTool != null -> stringResource(
            Res.string.tools_running_fmt,
            friendlyToolSummary(runningTool.tool, runningTool.argsPreview),
        )
        toolCalls.isNotEmpty() -> {
            val durLabel = totalMs?.let(::formatCompactDurationMs)
            val rawToolsLabel = if (toolCalls.size == 1) {
                stringResource(Res.string.tools_used_one_fmt, durLabel ?: "")
            } else {
                stringResource(Res.string.tools_used_summary_fmt, toolCalls.size, durLabel ?: "")
            }
            val toolsLabel = if (durLabel == null) {
                rawToolsLabel.removeSuffix(" · ").trimEnd(' ', '·')
            } else {
                rawToolsLabel
            }
            if (!reasoningSummary.isNullOrBlank()) {
                "${stringResource(Res.string.worklog_thought)} · $toolsLabel"
            } else {
                toolsLabel
            }
        }
        else -> if (streaming) stringResource(Res.string.worklog_thinking) else stringResource(Res.string.worklog_thought)
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(KiraLayers.card, WorkLogCardShape)
            .border(0.5.dp, colors.borderSubtle, WorkLogCardShape),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("chat.msg.$messageId.worklog")
                .kiraActionSemantics(headerText, Role.Button, selectedState = expanded, onClick = toggle)
                .kiraClickable(shape = WorkLogCardShape, role = Role.Button, onClick = toggle)
                .heightIn(min = 44.dp)
                .padding(horizontal = 13.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (streaming) {
                KiraInlineSpinner(modifier = Modifier.size(13.dp))
            } else {
                KiraVectorIcon(kind = KiraIconKind.SPARKLES, tint = colors.primary, size = 13.dp)
            }
            Text(
                text = headerText,
                style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).clearAndSetSemantics {},
            )
            KiraVectorIcon(
                kind = if (expanded) KiraIconKind.CHEVRON_UP else KiraIconKind.CHEVRON_DOWN,
                tint = colors.onSurfaceVariant,
                size = 13.dp,
            )
        }
        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 5.dp),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                KiraDivider()
                if (!reasoningSummary.isNullOrBlank()) {
                    var tall by remember(messageId) { mutableStateOf(false) }
                    Column(
                        Modifier.fillMaxWidth().testTag("chat.msg.$messageId.reasoning")
                            .combinedClickable(
                                onClick = toggle,
                                onLongClick = { clipboard.setText(AnnotatedString(reasoningSummary)) },
                            ).padding(vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = reasoningSummary.trim(),
                            style = Kira.typography.body.copy(fontSize = 14.sp, lineHeight = 22.sp, textDirection = TextDirection.Content),
                            color = colors.onSurfaceVariant,
                            onTextLayout = { tall = it.lineCount >= 4 },
                        )
                        if (tall) Text(
                            stringResource(Res.string.worklog_collapse),
                            style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                            color = colors.primary,
                        )
                    }
                }
                val untrustedHint = stringResource(Res.string.tools_untrusted_hint)
                toolCalls.forEachIndexed { idx, tc ->
                    key(tc.id) {
                        if (idx > 0 || !reasoningSummary.isNullOrBlank()) KiraDivider()
                        WorkLogToolRow(
                            messageId = messageId,
                            tc = tc,
                            streaming = streaming,
                            untrustedHint = untrustedHint,
                            rowExpanded = expandedToolId == tc.id,
                            onToggle = { expandedToolId = if (expandedToolId == tc.id) null else tc.id },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WorkLogToolRow(
    messageId: String,
    tc: WorkLogToolItem,
    streaming: Boolean,
    untrustedHint: String,
    rowExpanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = Kira.colors
    val tone = workLogTone(tc.status)
    val statusColor = when (tone) {
        KiraPillTone.SUCCESS -> colors.success
        KiraPillTone.DANGER -> colors.danger
        KiraPillTone.ACCENT -> colors.primary
        KiraPillTone.WARNING -> colors.warning
        KiraPillTone.NEUTRAL -> colors.onSurfaceVariant
    }
    val statusBadge = when (tc.status.trim().lowercase()) {
        "running" -> stringResource(Res.string.worklog_tool_running)
        "pending" -> stringResource(Res.string.worklog_pending)
        "failed", "error" -> stringResource(Res.string.worklog_tool_failed)
        "denied" -> stringResource(Res.string.inbox_status_denied)
        "paused" -> stringResource(Res.string.paused)
        "partial_failure" -> stringResource(Res.string.worklog_partial)
        "warning" -> stringResource(Res.string.worklog_warning)
        "awaiting_approval" -> stringResource(Res.string.worklog_tool_waiting)
        else -> tc.durationMs?.takeIf { it > 0 }?.let(::formatCompactDurationMs)
    }
    val hasDetails = tc.argsPreview.isNotBlank()
    val summary = remember(tc.tool, tc.argsPreview) { friendlyToolSummary(tc.tool, tc.argsPreview) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(if (rowExpanded) Modifier.background(colors.primary.copy(alpha = 0.06f), WorkLogRowShape) else Modifier)
            .then(
                if (hasDetails) {
                    Modifier.kiraClickable(shape = WorkLogRowShape, role = Role.Button, onClick = onToggle)
                } else {
                    Modifier
                },
            )
            .padding(horizontal = 3.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            WorkLogDot(
                animating = streaming && tone == KiraPillTone.ACCENT,
                color = statusColor,
                modifier = Modifier.testTag("chat.msg.$messageId.tool.${tc.id}.dot"),
            )
            KiraVectorIcon(
                kind = friendlyToolIcon(tc.tool),
                tint = colors.onSurfaceVariant,
                size = 13.dp,
            )
            Text(
                text = summary,
                style = Kira.typography.caption.copy(
                    fontWeight = FontWeight.Medium,
                    textDirection = TextDirection.Content,
                ),
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (tc.tainted) {
                Box(modifier = Modifier.semantics { contentDescription = untrustedHint }) {
                    KiraVectorIcon(
                        kind = KiraIconKind.SHIELD,
                        tint = colors.warning.copy(alpha = 0.85f),
                        size = 12.dp,
                    )
                }
            }
            if (statusBadge != null) {
                Text(
                    text = statusBadge,
                    style = Kira.typography.caption.copy(
                        fontFamily = if (tone == KiraPillTone.SUCCESS || tone == KiraPillTone.NEUTRAL) FontFamily.Monospace else FontFamily.Default,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = if (tone == KiraPillTone.SUCCESS) colors.onSurfaceVariant else statusColor,
                    maxLines = 1,
                    softWrap = false,
                )
            }
            if (hasDetails) KiraVectorIcon(
                kind = if (rowExpanded) KiraIconKind.CHEVRON_UP else KiraIconKind.CHEVRON_DOWN,
                tint = colors.onSurfaceVariant,
                size = 12.dp,
            ) else Spacer(Modifier.size(12.dp))
        }
        if (rowExpanded && hasDetails) {
            Text(
                text = "${tc.tool} ${tc.argsPreview}",
                style = Kira.typography.caption.copy(fontFamily = FontFamily.Monospace),
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(start = 13.dp, top = 2.dp),
            )
        }
    }
}
