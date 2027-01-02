@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@file:Suppress("DEPRECATION")

package dev.kira.ui.designsystem.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kira.ui.designsystem.resources.*
import dev.kira.ui.kit.theme.Kira
import kotlinx.serialization.json.*
import org.jetbrains.compose.resources.stringResource

private val RichSurfaceShape = RoundedCornerShape(14.dp)
private val RichBarShape = RoundedCornerShape(8.dp)
private val ALLOWED_RICH_ACTIONS = setOf("copy", "prompt", "open_route", "routine_action")

@Immutable
private data class ImmutableJsonObjectList(val items: List<JsonObject>)

@Composable
fun KiraRunningPill(context: String? = null, modifier: Modifier = Modifier) {
    val label = context?.takeIf { it.isNotBlank() }?.let {
        stringResource(Res.string.rich_running_context, "\u2068$it\u2069")
    } ?: stringResource(Res.string.rich_running)
    KiraStatusPill(label, KiraPillTone.ACCENT, showDot = true, maxLines = 1, modifier = modifier)
}

private fun tone(value: String) = when (value.lowercase()) {
    "positive", "completed", "success" -> KiraPillTone.SUCCESS
    "negative", "failed", "danger", "high", "critical", "مرتفعة" -> KiraPillTone.DANGER
    "warning", "medium" -> KiraPillTone.WARNING
    "active", "info" -> KiraPillTone.ACCENT
    else -> KiraPillTone.NEUTRAL
}

@Composable
private fun RichText(value: String, heading: Boolean = false) {
    if (value.isNotBlank()) Text(
        value,
        color = Kira.colors.onSurface,
        style = (if (heading) Kira.typography.title else Kira.typography.body).copy(textDirection = TextDirection.Content, lineHeight = 23.sp),
        modifier = if (heading) Modifier.semantics { heading() } else Modifier,
    )
}

@Composable
private fun CodePreview(code: String) {
    val colors = Kira.colors
    val successTint = colors.success.copy(alpha = 0.14f)
    val dangerTint = colors.danger.copy(alpha = 0.14f)
    val formatted = remember(code, successTint, dangerTint) {
        val lines = code.lines().take(200)
        buildAnnotatedString {
            lines.forEachIndexed { idx, line ->
                val bg = when (line.firstOrNull()) {
                    '+' -> successTint
                    '-' -> dangerTint
                    else -> null
                }
                if (bg != null) {
                    withStyle(SpanStyle(background = bg)) { append(line) }
                } else {
                    append(line)
                }
                if (idx < lines.lastIndex) append('\n')
            }
        }
    }
    Box(
        Modifier
            .fillMaxWidth()
            .background(KiraLayers.canvas, RichSurfaceShape)
            .padding(12.dp),
    ) {
        Text(
            text = formatted,
            color = colors.onSurface,
            style = Kira.typography.caption.copy(
                fontFamily = FontFamily.Monospace,
                textDirection = TextDirection.Ltr,
                lineHeight = 18.sp,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun Fields(itemsHolder: ImmutableJsonObjectList, metrics: Boolean) {
    val items = itemsHolder.items
    val clipboard = LocalClipboardManager.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val count = if (items.size <= 1) 1 else if (metrics) {
            (maxWidth.value / 144).toInt().coerceIn(2, minOf(4, items.size))
        } else 2
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items.chunked(count).forEach { group ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    group.forEach { item ->
                        val value = item.field("value")
                        Column(Modifier.weight(1f).fillMaxHeight().background(KiraLayers.canvas, RichSurfaceShape).padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Text(item.field("label"), style = Kira.typography.caption, color = Kira.colors.onSurfaceVariant)
                            RichText(value, heading = metrics)
                            val status = item.field("status")
                            val delta = item.field("delta")
                            if (delta.isNotBlank()) KiraStatusPill(delta, tone(item.field("trend")), textDirection = TextDirection.Ltr)
                            if (status.isNotBlank()) KiraStatusPill(status, tone(status))
                            if (!metrics) KiraCircleIconButton(KiraIconKind.COPY, stringResource(Res.string.rich_copy),
                                onClick = { clipboard.setText(AnnotatedString(value)) })
                        }
                    }
                    repeat(count - group.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun Steps(itemsHolder: ImmutableJsonObjectList, checklist: Boolean) {
    itemsHolder.items.forEachIndexed { index, item ->
        key(index, item) {
            val status = item.field("status")
            var checked by remember(item) { mutableStateOf(item.field("checked") == "true" || status == "completed") }
            var expanded by remember(item) { mutableStateOf(false) }
            val detail = item.field("detail")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (checklist) KiraSwitch(checked, { checked = it }, label = item.field("label"))
                else KiraStatusPill("${index + 1}", tone(status), showDot = true)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    RichText(item.field("label"))
                    if (!checklist) KiraStatusPill(stringResource(when (status) {
                        "completed" -> Res.string.rich_completed
                        "active" -> Res.string.rich_active
                        "failed" -> Res.string.rich_failed
                        else -> Res.string.rich_pending
                    }), tone(status))
                    if (detail.isNotBlank()) {
                        KiraChip(stringResource(Res.string.rich_details), expanded, { expanded = !expanded })
                        if (expanded) RichText(detail)
                    }
                }
            }
        }
    }
}

@Composable
private fun Sparkline(data: JsonObject) {
    val points = remember(data) {
        (data["values"] as? JsonArray)?.take(256)?.mapNotNull {
            (it as? JsonPrimitive)?.floatOrNull?.takeIf { v -> v.isFinite() }
        }.orEmpty()
    }
    if (points.size < 2) return
    val low = remember(points) { points.min().toDouble() }
    val range = remember(points, low) { points.max().toDouble() - low }
    val ink = Kira.colors.primary
    RichText(points.last().toString(), true)
    Canvas(Modifier.fillMaxWidth().height(86.dp).padding(6.dp)) {
        if (size.minDimension <= 0f) return@Canvas
        fun point(i: Int): Offset {
            val fraction = i.toFloat() / points.lastIndex
            val y = if (range == 0.0) 0.5f else ((points[i] - low) / range).toFloat()
            return Offset(size.width * (if (layoutDirection == LayoutDirection.Rtl) 1f - fraction else fraction), size.height * (1f - y))
        }
        for (i in 1..points.lastIndex) drawLine(ink, point(i - 1), point(i), 2.dp.toPx(), cap = StrokeCap.Round)
    }
}

@Composable
internal fun RichChatCard(
    part: RichPart,
    debug: Boolean,
    action: ((String, String, String) -> Unit)?,
    export: ((String) -> Unit)?,
) {
    if (part is RichPart.Card && part.type == "bug_report" && !debug) return
    KiraCard {
        if (part !is RichPart.Card) {
            RichText(stringResource(if (part == RichPart.Preparing) Res.string.rich_preparing else Res.string.rich_unavailable))
            return@KiraCard
        }
        val data = part.data
        val itemsHolder = remember(part) {
            ImmutableJsonObjectList(
                data.rows().ifEmpty {
                    data.rows(when (part.type) {
                        "timeline" -> "steps"
                        "comparison" -> "columns"
                        "summary", "key_value" -> "fields"
                        else -> part.type
                    })
                },
            )
        }
        val items = itemsHolder.items
        RichText(data.field("title"), true)
        when (part.type) {
            "metrics" -> Fields(itemsHolder, true)
            "summary", "key_value", "comparison" -> {
                RichText(data.field("body"))
                Fields(itemsHolder, false)
            }
            "timeline", "checklist" -> Steps(itemsHolder, part.type == "checklist")
            "tabs" -> {
                var tab by remember(data) { mutableIntStateOf(0) }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items.forEachIndexed { i, item -> KiraChip(item.field("label"), i == tab, { tab = i }) }
                }
                items.getOrNull(tab)?.let { RichText(it.field("body")) }
            }
            "callout" -> {
                var open by remember(data) { mutableStateOf(true) }
                val kind = data.field("tone")
                KiraStatusPill(stringResource(when (kind) {
                    "warning" -> Res.string.rich_warning
                    "danger" -> Res.string.rich_danger
                    "success" -> Res.string.rich_success
                    else -> Res.string.rich_info
                }), tone(kind), showDot = true)
                KiraChip(stringResource(Res.string.rich_details), open, { open = !open })
                if (open) RichText(data.field("body"))
            }
            "diff" -> CodePreview(data.field("code").ifBlank { data.field("diff") })
            "sparkline" -> Sparkline(data)
            "bars" -> {
                val trackColor = Kira.colors.onSurface.copy(alpha = if (Kira.colors.isDark) 0.14f else 0.10f)
                items.forEach { item ->
                    val p = item.field("value").toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(0f, 100f) ?: return@forEach
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(item.field("label"), Modifier.weight(1f), color = Kira.colors.onSurface)
                        RichText(item.field("value") + "%")
                    }
                    Box(Modifier.fillMaxWidth().height(7.dp).background(trackColor, RichBarShape)) {
                        Box(Modifier.fillMaxWidth(p / 100).fillMaxHeight().background(Kira.colors.primary, RichBarShape))
                    }
                }
            }
            "bug_report" -> KiraBugReportCard(data, export)
        }
        val clipboard = LocalClipboardManager.current
        val actions = remember(part, items) { if (part.type == "actions") items else data.rows("actions") }
        if (actions.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            actions.forEach { item ->
                val type = item.field("actionType")
                val payload = item.field("payload")
                val label = item.field("label")
                if (type in ALLOWED_RICH_ACTIONS && label.isNotBlank()) {
                    KiraButton(label, {
                        if (action != null) action(type, payload, label)
                        else if (type == "copy") clipboard.setText(AnnotatedString(payload))
                    }, modifier = Modifier.testTag("rich.action.$type"), enabled = action != null || type == "copy", style = KiraButtonStyle.Secondary)
                }
            }
        }
    }
}

@Composable
internal fun KiraBugReportCard(data: JsonObject, onExportBugReportSlice: ((String) -> Unit)? = null) {
    val clipboard = LocalClipboardManager.current
    val severity = data.field("severity")
    val summary = data.field("rootCause").ifBlank { data.field("summary") }
    val evidence = listOf("tool", "rpc", "evidence").map { data.field(it) }.filter { it.isNotBlank() }.joinToString("\n")
    val slice = data.field("logSlice")
    val versions = listOf(
        "buildSha" to "SHA",
        "daemonVersion" to stringResource(Res.string.rich_daemon),
        "buildId" to stringResource(Res.string.rich_build),
    ).mapNotNull { (name, label) ->
        data.field(name).takeIf { it.isNotBlank() }?.let { "$label · \u2066$it\u2069" }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        KiraStatusPill(severity, tone(severity), showDot = true)
        versions.forEach { KiraStatusPill(it, textDirection = TextDirection.Content) }
    }
    RichText(summary)
    var open by remember(data) { mutableStateOf(false) }
    val logs = listOf(evidence, slice).filter { it.isNotBlank() }.joinToString("\n")
    KiraChip(stringResource(Res.string.rich_evidence), open, { open = !open })
    if (open) CodePreview(logs)
    val heading = stringResource(Res.string.rich_report)
    KiraButton(stringResource(Res.string.rich_copy_report), {
        clipboard.setText(AnnotatedString("# $heading · $severity\n\n${versions.joinToString("\n\n")}\n\n$summary\n\n```\n$logs\n```"))
    })
    KiraButton(stringResource(Res.string.rich_export), { onExportBugReportSlice?.invoke(slice) },
        modifier = Modifier.testTag("rich.report.export"), enabled = onExportBugReportSlice != null && slice.isNotBlank(), style = KiraButtonStyle.Secondary)
}
