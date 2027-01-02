@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@file:Suppress("DEPRECATION")

package dev.kira.ui.designsystem.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.artifact_preview_title
import dev.kira.ui.designsystem.resources.chat_handoff_from_fmt
import dev.kira.ui.designsystem.resources.chat_schedule_badge
import dev.kira.ui.designsystem.resources.chat_schedule_failed_badge
import dev.kira.ui.designsystem.resources.chat_schedule_hide_raw
import dev.kira.ui.designsystem.resources.chat_schedule_show_raw
import dev.kira.ui.designsystem.resources.code_copied
import dev.kira.ui.designsystem.resources.code_copy
import dev.kira.ui.designsystem.resources.code_preview
import dev.kira.ui.designsystem.resources.dismiss
import dev.kira.ui.designsystem.resources.schedule_card_runs_fmt
import dev.kira.ui.designsystem.resources.schedule_card_view_history
import dev.kira.ui.designsystem.resources.schedule_priority_high_short
import dev.kira.ui.designsystem.resources.schedule_priority_low_short
import dev.kira.ui.designsystem.resources.schedule_priority_medium_short
import dev.kira.ui.kit.theme.Kira
import dev.kira.ui.kit.theme.KiraRadius
import dev.kira.ui.markdown.MarkdownBlock
import dev.kira.ui.markdown.PREVIEWABLE_CODE_LANGS
import dev.kira.ui.markdown.formatInlineMarkdown
import dev.kira.ui.markdown.highlightCode
import dev.kira.ui.markdown.isFirstStrongRtl
import dev.kira.ui.markdown.parseMarkdownBlocks
import dev.kira.ui.markdown.stripInlineCitationWireMarkers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlin.time.TimeSource
import org.jetbrains.compose.resources.stringResource

private val UserBubbleShape = RoundedCornerShape(21.dp, 21.dp, 7.dp, 21.dp)
private val ScheduleCardShape = RoundedCornerShape(18.dp)
private val QuoteBlockShape = RoundedCornerShape(8.dp)
private val QuoteBarShape = RoundedCornerShape(2.dp)
private val TableShape = RoundedCornerShape(KiraRadius.s)
private val CodeBlockShape = RoundedCornerShape(KiraRadius.m)
private val ActionPillShape = RoundedCornerShape(6.dp)
private val CitationShape = RoundedCornerShape(12.dp)

private val LEGACY_SCHED_STATUS_REGEX = Regex(""""status"\s*:\s*"([^"]+)"""")
private val LEGACY_SCHED_REPLIED_REGEX = Regex(""""to_user"\s*:\s*"([^"]+)"""")
private val LEGACY_SCHED_ERRORS_REGEX = Regex(""""errors"\s*:\s*\[\s*\{""")

@Immutable
private data class ScheduledDeliveryMeta(
    val daemon: String,
    val daemonId: String = "",
    val scheduleId: String = "",
    val title: String,
    val failed: Boolean,
    val priority: String = "medium",
    val runCount: Long = 1L,
    val body: String,
    val rawDetails: String? = null,
)

@Immutable
private data class AgentHandoffMeta(
    val fromTitle: String,
    val body: String,
)

private fun parseStructuredMarker(raw: String, prefix: String): Pair<Map<String, String>, String>? {
    if (!raw.startsWith(prefix)) return null
    val closeIdx = raw.indexOf("]]")
    if (closeIdx < prefix.length) return null
    val header = raw.substring(prefix.length, closeIdx)
    val fields = header.split('|').mapNotNull { entry ->
        val eq = entry.indexOf('=')
        if (eq <= 0) null else entry.substring(0, eq) to entry.substring(eq + 1)
    }.toMap()
    val body = raw.substring(closeIdx + 2).trimStart('\n', '\r')
    return fields to body
}

private const val SCHEDULE_RAW_DELIMITER = "\n---kira-raw---\n"

private fun summarizeLegacyScheduleJson(rawBody: String): Pair<String, String?> {
    val trimmed = rawBody.trim()
    if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return rawBody to null
    val statusMatch = LEGACY_SCHED_STATUS_REGEX.find(trimmed)?.groupValues?.getOrNull(1)
    val repliedMatch = LEGACY_SCHED_REPLIED_REGEX.findAll(trimmed).map { "@${it.groupValues[1]}" }.distinct().toList()
    val hasErrors = LEGACY_SCHED_ERRORS_REGEX.containsMatchIn(trimmed)
    val summary = when {
        repliedMatch.isNotEmpty() -> "Replied to ${repliedMatch.take(3).joinToString(", ")}"
        hasErrors -> "Completed with errors — expand raw output for details."
        statusMatch == "no_new_replies" -> "Checked — no new replies."
        !statusMatch.isNullOrBlank() -> statusMatch.replace('_', ' ').replaceFirstChar { it.uppercase() }
        else -> return rawBody to null
    }
    return summary to trimmed
}

private fun parseScheduledDelivery(raw: String): ScheduledDeliveryMeta? {
    val (fields, body) = parseStructuredMarker(raw, "[[kira-schedule|") ?: return null
    val delimIdx = body.indexOf(SCHEDULE_RAW_DELIMITER)
    val (displayBody, rawDetails) = if (delimIdx >= 0) {
        body.substring(0, delimIdx).trim() to body.substring(delimIdx + SCHEDULE_RAW_DELIMITER.length).trim().takeIf { it.isNotEmpty() }
    } else {
        summarizeLegacyScheduleJson(body)
    }
    return ScheduledDeliveryMeta(
        daemon = fields["daemon"].orEmpty(),
        daemonId = fields["daemonId"].orEmpty(),
        scheduleId = fields["scheduleId"].orEmpty(),
        title = fields["title"].orEmpty().ifBlank { "Scheduled Task" },
        failed = fields["status"].equals("failed", ignoreCase = true),
        priority = fields["priority"]?.trim()?.lowercase()?.takeIf { it in setOf("high", "medium", "low") } ?: "medium",
        runCount = fields["runs"]?.toLongOrNull()?.coerceAtLeast(1L) ?: 1L,
        body = displayBody,
        rawDetails = rawDetails,
    )
}

/**
 * One cache per open conversation. Map-backed O(1) lookups with bounded LRU eviction across
 * parsed assistant blocks (including long >64KB transcripts), inline markdown, syntax-highlighted
 * code blocks, and structured handoff/schedule headers so LazyColumn recycling stays 60fps on iOS.
 */
@Stable
class AssistantMessageCache {
    private data class BlockEntry(
        val hash: Int,
        val length: Int,
        val text: String,
        val streaming: Boolean,
        val blocks: List<AssistantBlock>,
    )
    private data class CodeKey(val hash: Int, val length: Int, val isDark: Boolean)
    private data class CodeEntry(val code: String, val highlighted: AnnotatedString)
    private data class InlineKey(val hash: Int, val length: Int, val isRtl: Boolean, val themeBits: Long)
    private data class InlineEntry(val raw: String, val formatted: AnnotatedString)

    private val blockEntries = MutableStateFlow<Map<String, BlockEntry>>(emptyMap())
    private val codeEntries = MutableStateFlow<Map<CodeKey, CodeEntry>>(emptyMap())
    private val inlineEntries = MutableStateFlow<Map<InlineKey, InlineEntry>>(emptyMap())

    internal fun blocks(id: String, text: String, streaming: Boolean): List<AssistantBlock> {
        val hash = text.hashCode()
        val len = text.length
        blockEntries.value[id]?.let { existing ->
            if (existing.streaming == streaming && existing.hash == hash && existing.length == len && existing.text == text) {
                return existing.blocks
            }
        }
        val blocks = parseAssistantBlocks(text, streaming)
        if (len <= MAX_CACHED_TEXT_CHARS) {
            val entry = BlockEntry(hash, len, text, streaming, blocks)
            blockEntries.update { prev ->
                val next = LinkedHashMap<String, BlockEntry>((prev.size + 1).coerceAtMost(MAX_BLOCK_ENTRIES + 1))
                for ((k, v) in prev) {
                    if (k != id) next[k] = v
                }
                next[id] = entry
                while (next.size > MAX_BLOCK_ENTRIES) {
                    val oldest = next.keys.firstOrNull() ?: break
                    next.remove(oldest)
                }
                next
            }
        }
        return blocks
    }

    internal fun highlightedCode(
        code: String,
        isDark: Boolean,
        keywordColor: Color,
        stringColor: Color,
        commentColor: Color,
        numberColor: Color,
    ): AnnotatedString {
        val key = CodeKey(code.hashCode(), code.length, isDark)
        codeEntries.value[key]?.let { existing ->
            if (existing.code == code) return existing.highlighted
        }
        val rendered = highlightCode(
            code = code,
            keywordColor = keywordColor,
            stringColor = stringColor,
            commentColor = commentColor,
            numberColor = numberColor,
        )
        if (code.length <= MAX_CACHED_CODE_CHARS) {
            codeEntries.update { prev ->
                val next = LinkedHashMap<CodeKey, CodeEntry>((prev.size + 1).coerceAtMost(MAX_CODE_ENTRIES + 1))
                for ((k, v) in prev) {
                    if (k != key) next[k] = v
                }
                next[key] = CodeEntry(code, rendered)
                while (next.size > MAX_CODE_ENTRIES) {
                    val oldest = next.keys.firstOrNull() ?: break
                    next.remove(oldest)
                }
                next
            }
        }
        return rendered
    }

    internal fun inlineMarkdown(
        text: String,
        inlineCodeBg: Color,
        inlineCodeFg: Color,
        linkColor: Color,
        isRtl: Boolean,
    ): AnnotatedString {
        val themeBits = (inlineCodeBg.value.toLong() * 31L) xor (inlineCodeFg.value.toLong() * 17L) xor linkColor.value.toLong()
        val key = InlineKey(text.hashCode(), text.length, isRtl, themeBits)
        inlineEntries.value[key]?.let { existing ->
            if (existing.raw == text) return existing.formatted
        }
        val formatted = formatInlineMarkdown(text, inlineCodeBg, inlineCodeFg, linkColor, isRtl)
        if (text.length <= MAX_CACHED_INLINE_CHARS) {
            inlineEntries.update { prev ->
                val next = LinkedHashMap<InlineKey, InlineEntry>((prev.size + 1).coerceAtMost(MAX_INLINE_ENTRIES + 1))
                for ((k, v) in prev) {
                    if (k != key) next[k] = v
                }
                next[key] = InlineEntry(text, formatted)
                while (next.size > MAX_INLINE_ENTRIES) {
                    val oldest = next.keys.firstOrNull() ?: break
                    next.remove(oldest)
                }
                next
            }
        }
        return formatted
    }

    private companion object {
        const val MAX_BLOCK_ENTRIES = 128
        const val MAX_CACHED_TEXT_CHARS = 524_288
        const val MAX_CODE_ENTRIES = 128
        const val MAX_CACHED_CODE_CHARS = 131_072
        const val MAX_INLINE_ENTRIES = 256
        const val MAX_CACHED_INLINE_CHARS = 16_384
    }
}

private fun parseAssistantBlocks(text: String, streaming: Boolean) =
    parseRichChatUi(text, streaming).flatMap { part ->
        if (part is RichPart.Markdown) parseMarkdownBlocks(part.text).map { AssistantBlock.Prose(it) }
        else listOf(AssistantBlock.Structured(part))
    }

@Immutable
internal sealed interface AssistantBlock {
    @Immutable
    data class Prose(val block: MarkdownBlock) : AssistantBlock
    @Immutable
    data class Structured(val part: RichPart) : AssistantBlock
}

private fun parseAgentHandoff(raw: String): AgentHandoffMeta? {
    val (fields, body) = parseStructuredMarker(raw, "[[kira-handoff|") ?: return null
    return AgentHandoffMeta(
        fromTitle = fields["from"].orEmpty().ifBlank { "Kira" },
        body = body,
    )
}

/**
 * Editorial chat message bubble with full Markdown (bold, italic, strikethrough, clickable links,
 * ordered lists, quotes, tables, syntax-highlighted code blocks with Copy & Preview),
 * collapsible reasoning/tool work log, selectable text, visual/document attachments, clickable citations,
 * structured Scheduled Delivery & Agent Handoff cards, and NativeCmpKit [KiraProgress] streaming indicator.
 */
@Composable
fun KiraMessageBubble(
    roleLabel: String,
    text: String,
    isUser: Boolean,
    /** The reply's state, already localized, shown as a pill; null for a complete message. */
    stateLabel: String? = null,
    citations: List<String> = emptyList(),
    attachments: List<String> = emptyList(),
    modifier: Modifier = Modifier,
    /** True while the reply streams: shows the progress indicator and an accent pill. */
    streaming: Boolean = false,
    messageId: String = "",
    reasoningSummary: String? = null,
    toolCalls: List<WorkLogToolItem> = emptyList(),
    timestampLabel: String? = null,
    attachmentsContent: (@Composable () -> Unit)? = null,
    onCitationClick: ((String) -> Unit)? = null,
    onPreviewArtifact: ((language: String, content: String) -> Unit)? = null,
    onRichUiAction: ((actionType: String, payload: String, label: String) -> Unit)? = null,
    onExportBugReportSlice: ((String) -> Unit)? = null,
    debugReportsEnabled: Boolean = false,
    onReasoningExpand: () -> Unit = {},
    onReasoningCollapse: () -> Unit = {},
    onOpenScheduleHistory: ((daemonId: String, scheduleId: String, title: String, daemonLabel: String) -> Unit)? = null,
    messageCache: AssistantMessageCache? = null,
) {
    val colors = Kira.colors
    val handoff = remember(text) {
        if (text.startsWith("[[kira-handoff|")) parseAgentHandoff(text) else null
    }
    val displayText = handoff?.body ?: text

    if (isUser) {
        Column(
            modifier = modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (handoff != null) {
                KiraStatusPill(
                    text = stringResource(Res.string.chat_handoff_from_fmt, handoff.fromTitle),
                    tone = KiraPillTone.ACCENT,
                    showDot = true,
                )
            }
            if (attachmentsContent != null) {
                attachmentsContent()
            } else if (attachments.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    attachments.forEach { att ->
                        KiraStatusPill(att, tone = KiraPillTone.NEUTRAL)
                    }
                }
            }
            if (displayText.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .widthIn(max = 560.dp)
                        .background(colors.navPill, UserBubbleShape)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    Text(
                        text = displayText,
                        style = Kira.typography.body.copy(lineHeight = 24.sp, textDirection = TextDirection.Content),
                        color = colors.onNavPill,
                    )
                }
            }
            if (!timestampLabel.isNullOrBlank()) {
                Text(
                    text = timestampLabel,
                    style = Kira.typography.caption.copy(fontSize = 11.sp),
                    color = colors.onSurfaceVariant.copy(alpha = 0.72f),
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
    } else {
        val isStreaming = streaming
        val scheduled = remember(displayText) {
            if (displayText.startsWith("[[kira-schedule|")) parseScheduledDelivery(displayText) else null
        }
        val markdownText = scheduled?.body ?: displayText
        // Event-driven 80ms cadence throttle during active token streaming: parks with ZERO CPU wakeups
        // while tools run or between deltas, and updates synchronously once streaming finishes.
        val latestMarkdown by rememberUpdatedState(markdownText)
        var throttledMarkdownText by remember(messageId) { mutableStateOf(markdownText) }
        if (!isStreaming && throttledMarkdownText != markdownText) {
            throttledMarkdownText = markdownText
        }
        LaunchedEffect(messageId, isStreaming) {
            if (!isStreaming) return@LaunchedEffect
            var lastUpdateMark: TimeSource.Monotonic.ValueTimeMark? = null
            snapshotFlow { latestMarkdown }
                .distinctUntilChanged()
                .collect { current ->
                    val elapsed = lastUpdateMark?.elapsedNow()?.inWholeMilliseconds ?: Long.MAX_VALUE
                    if (elapsed < 80L) {
                        delay((80L - elapsed).coerceAtLeast(1L))
                    }
                    val newest = latestMarkdown
                    if (throttledMarkdownText != newest) {
                        throttledMarkdownText = newest
                    }
                    lastUpdateMark = TimeSource.Monotonic.markNow()
                }
        }
        val effectiveMarkdown = if (isStreaming) throttledMarkdownText else markdownText
        val parts = remember(messageCache, messageId, effectiveMarkdown, isStreaming) {
            messageCache?.blocks(messageId, effectiveMarkdown, isStreaming)
                ?: parseAssistantBlocks(effectiveMarkdown, isStreaming)
        }
        val inlineCodeBg = colors.onSurface.copy(alpha = if (colors.isDark) 0.11f else 0.07f)
        val inlineCodeFg = colors.onSurface.copy(alpha = 0.92f)
        val linkColor = colors.primary
        val assistantBodyStyle = Kira.typography.body.copy(lineHeight = 24.sp, textDirection = TextDirection.Content)

        Column(
            modifier = modifier.fillMaxWidth().padding(vertical = 2.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .background(colors.primary.copy(alpha = if (colors.isDark) 0.18f else 0.12f), CircleShape)
                        .border(1.dp, colors.primary.copy(alpha = 0.28f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    KiraLogoMark(size = 15.dp)
                }
                Text(
                    text = roleLabel,
                    style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onSurface,
                )
                if (isStreaming) {
                    KiraProgress(modifier = Modifier.size(13.dp))
                }
                if (!stateLabel.isNullOrBlank()) {
                    KiraStatusPill(
                        text = stateLabel,
                        tone = if (isStreaming) KiraPillTone.ACCENT else KiraPillTone.NEUTRAL,
                        showDot = isStreaming,
                    )
                }
                if (!timestampLabel.isNullOrBlank() && !isStreaming) {
                    Text(
                        text = timestampLabel,
                        style = Kira.typography.caption.copy(fontSize = 11.sp),
                        color = colors.onSurfaceVariant.copy(alpha = 0.72f),
                    )
                }
            }

            if (handoff != null) {
                KiraStatusPill(
                    text = stringResource(Res.string.chat_handoff_from_fmt, handoff.fromTitle),
                    tone = KiraPillTone.ACCENT,
                )
            }

            if (scheduled != null) {
                ScheduledDeliveryCard(
                    messageId = messageId,
                    scheduled = scheduled,
                    inlineCodeBg = inlineCodeBg,
                    inlineCodeFg = inlineCodeFg,
                    linkColor = linkColor,
                    assistantBodyStyle = assistantBodyStyle,
                    onOpenScheduleHistory = onOpenScheduleHistory,
                )
                return
            }

            if (!reasoningSummary.isNullOrBlank() || toolCalls.isNotEmpty()) {
                KiraWorkLogAccordion(
                    messageId = messageId.ifBlank { roleLabel },
                    reasoningSummary = reasoningSummary,
                    toolCalls = toolCalls,
                    streaming = isStreaming,
                    onReasoningExpand = onReasoningExpand,
                    onReasoningCollapse = onReasoningCollapse,
                )
            }

            if (attachmentsContent != null) {
                attachmentsContent()
            } else if (attachments.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    attachments.forEach { att ->
                        KiraStatusPill(att, tone = KiraPillTone.NEUTRAL)
                    }
                }
            }

            // Avoid wrapping the entire multi-block LazyColumn item in SelectionContainer:
            // on Compose Multiplatform/iOS, SelectionRegistrar tracks every text layout across every
            // scroll offset tick and causes severe scroll jank. Message Copy, Code Copy, and Artifact
            // preview sheets provide direct copy/selection without per-frame scroll overhead.
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                parts.forEachIndexed { idx, part ->
                    if (part !is AssistantBlock.Prose) {
                        val card = (part as AssistantBlock.Structured).part
                        key(messageId, idx, card) {
                            RichChatCard(card, debugReportsEnabled, onRichUiAction, onExportBugReportSlice)
                        }
                        return@forEachIndexed
                    }
                    MarkdownBlockItem(
                        block = part.block,
                        index = idx,
                        inlineCodeBg = inlineCodeBg,
                        inlineCodeFg = inlineCodeFg,
                        linkColor = linkColor,
                        assistantBodyStyle = assistantBodyStyle,
                        onPreviewArtifact = onPreviewArtifact,
                        messageCache = messageCache,
                    )
                }

                if (citations.isNotEmpty()) {
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        citations.forEachIndexed { cIdx, cite ->
                            if (onCitationClick != null) {
                                Box(
                                    modifier = Modifier
                                        .testTag("chat.citation.$cIdx")
                                        .kiraActionSemantics(cite, Role.Button, onClick = { onCitationClick(cite) })
                                        .kiraClickable(shape = CitationShape, role = Role.Button, onClick = { onCitationClick(cite) })
                                        .heightIn(min = 28.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    KiraStatusPill(cite, tone = KiraPillTone.ACCENT)
                                }
                            } else {
                                KiraStatusPill(cite, tone = KiraPillTone.ACCENT)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ScheduledDeliveryCard(
    messageId: String,
    scheduled: ScheduledDeliveryMeta,
    inlineCodeBg: Color,
    inlineCodeFg: Color,
    linkColor: Color,
    assistantBodyStyle: TextStyle,
    onOpenScheduleHistory: ((daemonId: String, scheduleId: String, title: String, daemonLabel: String) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = Kira.colors
    val accent = when {
        scheduled.failed -> colors.danger
        scheduled.priority == "high" -> colors.warning
        scheduled.priority == "low" -> colors.onSurfaceVariant
        else -> colors.primary
    }
    val (priorityLabelRes, priorityTone) = when (scheduled.priority) {
        "high" -> Res.string.schedule_priority_high_short to KiraPillTone.WARNING
        "low" -> Res.string.schedule_priority_low_short to KiraPillTone.NEUTRAL
        else -> Res.string.schedule_priority_medium_short to KiraPillTone.ACCENT
    }
    val canOpenHistory = onOpenScheduleHistory != null && scheduled.scheduleId.isNotBlank()
    val openHistoryMod = if (canOpenHistory) {
        Modifier.kiraClickable(shape = ScheduleCardShape, role = Role.Button) {
            onOpenScheduleHistory?.invoke(
                scheduled.daemonId,
                scheduled.scheduleId,
                scheduled.title,
                scheduled.daemon,
            )
        }
    } else {
        Modifier
    }
    val cleanedScheduledBody = remember(scheduled.body) { stripInlineCitationWireMarkers(scheduled.body) }
    val bodyIsRtl = remember(cleanedScheduledBody) { isFirstStrongRtl(cleanedScheduledBody) }
    val formattedBody = remember(cleanedScheduledBody, inlineCodeBg, inlineCodeFg, linkColor, bodyIsRtl) {
        if (cleanedScheduledBody.isNotBlank()) {
            formatInlineMarkdown(cleanedScheduledBody, inlineCodeBg, inlineCodeFg, linkColor, bodyIsRtl)
        } else {
            null
        }
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(ScheduleCardShape)
            .background(KiraLayers.raised)
            .border(0.5.dp, colors.borderSubtle, ScheduleCardShape)
            .then(openHistoryMod)
            .testTag("chat.msg.$messageId.schedule-card"),
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .fillMaxHeight()
                .background(accent.copy(alpha = 0.85f)),
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                KiraStatusPill(
                    text = stringResource(if (scheduled.failed) Res.string.chat_schedule_failed_badge else Res.string.chat_schedule_badge),
                    tone = if (scheduled.failed) KiraPillTone.DANGER else KiraPillTone.ACCENT,
                    showDot = true,
                )
                KiraStatusPill(
                    text = stringResource(priorityLabelRes),
                    tone = priorityTone,
                )
                if (scheduled.daemon.isNotBlank()) {
                    KiraStatusPill(text = scheduled.daemon, tone = KiraPillTone.NEUTRAL)
                }
                if (scheduled.runCount > 1L) {
                    KiraStatusPill(
                        text = stringResource(Res.string.schedule_card_runs_fmt, scheduled.runCount.toInt()),
                        tone = KiraPillTone.NEUTRAL,
                    )
                }
            }
            Text(
                text = scheduled.title,
                style = Kira.typography.label.copy(
                    fontWeight = FontWeight.SemiBold,
                    textDirection = TextDirection.Content,
                ),
                color = colors.onSurface,
            )
            if (formattedBody != null) {
                CompositionLocalProvider(LocalLayoutDirection provides if (bodyIsRtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                    SelectionContainer {
                        Text(
                            text = formattedBody,
                            style = assistantBodyStyle.copy(
                                textDirection = if (bodyIsRtl) TextDirection.Rtl else TextDirection.Ltr,
                            ),
                            color = colors.onSurface,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (canOpenHistory) {
                    Text(
                        text = stringResource(Res.string.schedule_card_view_history),
                        style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.primary,
                        modifier = Modifier
                            .kiraClickable(shape = ActionPillShape) {
                                onOpenScheduleHistory?.invoke(
                                    scheduled.daemonId,
                                    scheduled.scheduleId,
                                    scheduled.title,
                                    scheduled.daemon,
                                )
                            }
                            .padding(vertical = 2.dp)
                            .testTag("chat.msg.$messageId.schedule-history-btn"),
                    )
                }
                if (!scheduled.rawDetails.isNullOrBlank()) {
                    var showRaw by remember(messageId, scheduled.rawDetails) { mutableStateOf(false) }
                    Text(
                        text = stringResource(if (showRaw) Res.string.chat_schedule_hide_raw else Res.string.chat_schedule_show_raw),
                        style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                        color = colors.onSurfaceVariant,
                        modifier = Modifier
                            .kiraClickable(shape = ActionPillShape) { showRaw = !showRaw }
                            .padding(vertical = 2.dp)
                            .testTag("chat.msg.$messageId.schedule-raw-toggle"),
                    )
                    if (showRaw) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(CodeBlockShape)
                                .background(colors.surface)
                                .border(0.5.dp, colors.borderSubtle, CodeBlockShape)
                                .padding(8.dp),
                        ) {
                            SelectionContainer {
                                Text(
                                    text = scheduled.rawDetails,
                                    style = Kira.typography.caption.copy(fontFamily = FontFamily.Monospace),
                                    color = colors.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MarkdownBlockItem(
    block: MarkdownBlock,
    index: Int,
    inlineCodeBg: Color,
    inlineCodeFg: Color,
    linkColor: Color,
    assistantBodyStyle: TextStyle,
    onPreviewArtifact: ((language: String, content: String) -> Unit)?,
    messageCache: AssistantMessageCache? = null,
) {
    val colors = Kira.colors
    fun cachedInline(raw: String, isRtl: Boolean): AnnotatedString =
        messageCache?.inlineMarkdown(raw, inlineCodeBg, inlineCodeFg, linkColor, isRtl)
            ?: formatInlineMarkdown(raw, inlineCodeBg, inlineCodeFg, linkColor, isRtl)

    when (block) {
        is MarkdownBlock.Heading -> {
            val isRtl = remember(block.text) { isFirstStrongRtl(block.text) }
            val formatted = remember(messageCache, block.text, inlineCodeBg, inlineCodeFg, linkColor, isRtl) {
                cachedInline(block.text, isRtl)
            }
            CompositionLocalProvider(LocalLayoutDirection provides if (isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                Text(
                    text = formatted,
                    style = Kira.typography.title.copy(
                        fontSize = when (block.level) {
                            1 -> 17.5.sp
                            2 -> 16.sp
                            else -> 15.sp
                        },
                        lineHeight = 24.sp,
                        textDirection = if (isRtl) TextDirection.Rtl else TextDirection.Ltr,
                    ),
                    color = colors.onSurface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = if (index > 0) 6.dp else 0.dp, bottom = 2.dp)
                        .semantics { heading() },
                )
            }
        }
        is MarkdownBlock.Bullet -> {
            val isRtl = remember(block.text) { isFirstStrongRtl(block.text) }
            val formatted = remember(messageCache, block.text, inlineCodeBg, inlineCodeFg, linkColor, isRtl) {
                cachedInline(block.text, isRtl)
            }
            CompositionLocalProvider(LocalLayoutDirection provides if (isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = (block.indentLevel * 16).dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Text(
                        text = if (block.indentLevel > 0) "◦" else "•",
                        style = assistantBodyStyle.copy(
                            textDirection = if (isRtl) TextDirection.Rtl else TextDirection.Ltr,
                        ),
                        color = colors.primary,
                    )
                    Text(
                        text = formatted,
                        style = assistantBodyStyle.copy(
                            textDirection = if (isRtl) TextDirection.Rtl else TextDirection.Ltr,
                        ),
                        color = colors.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        is MarkdownBlock.OrderedItem -> {
            val isRtl = remember(block.text) { isFirstStrongRtl(block.text) }
            val formatted = remember(messageCache, block.text, inlineCodeBg, inlineCodeFg, linkColor, isRtl) {
                cachedInline(block.text, isRtl)
            }
            CompositionLocalProvider(LocalLayoutDirection provides if (isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = (block.indentLevel * 16).dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Text(
                        text = "${block.number}.",
                        style = assistantBodyStyle.copy(
                            fontWeight = FontWeight.Medium,
                            textDirection = if (isRtl) TextDirection.Rtl else TextDirection.Ltr,
                        ),
                        color = colors.primary,
                    )
                    Text(
                        text = formatted,
                        style = assistantBodyStyle.copy(
                            textDirection = if (isRtl) TextDirection.Rtl else TextDirection.Ltr,
                        ),
                        color = colors.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        is MarkdownBlock.Quote -> {
            val isRtl = remember(block.text) { isFirstStrongRtl(block.text) }
            val formatted = remember(messageCache, block.text, inlineCodeBg, inlineCodeFg, linkColor, isRtl) {
                cachedInline(block.text, isRtl)
            }
            CompositionLocalProvider(LocalLayoutDirection provides if (isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.surfaceVariant.copy(alpha = 0.55f), QuoteBlockShape)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .width(3.dp)
                            .heightIn(min = 18.dp)
                            .background(colors.primary.copy(alpha = 0.7f), QuoteBarShape),
                    )
                    Text(
                        text = formatted,
                        style = assistantBodyStyle.copy(
                            fontStyle = FontStyle.Italic,
                            textDirection = if (isRtl) TextDirection.Rtl else TextDirection.Ltr,
                        ),
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        MarkdownBlock.HorizontalRule -> KiraDivider(modifier = Modifier.padding(vertical = 2.dp))
        is MarkdownBlock.Table -> MarkdownTableBlock(
            block = block,
            inlineCodeBg = inlineCodeBg,
            inlineCodeFg = inlineCodeFg,
            linkColor = linkColor,
            messageCache = messageCache,
        )
        is MarkdownBlock.Paragraph -> {
            val isRtl = remember(block.text) { isFirstStrongRtl(block.text) }
            val formatted = remember(messageCache, block.text, inlineCodeBg, inlineCodeFg, linkColor, isRtl) {
                cachedInline(block.text, isRtl)
            }
            CompositionLocalProvider(LocalLayoutDirection provides if (isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                Text(
                    text = formatted,
                    style = assistantBodyStyle.copy(
                        textDirection = if (isRtl) TextDirection.Rtl else TextDirection.Ltr,
                    ),
                    color = colors.onSurface,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        is MarkdownBlock.Code -> MarkdownCodeBlock(
            block = block,
            index = index,
            onPreviewArtifact = onPreviewArtifact,
            messageCache = messageCache,
        )
    }
}

@Composable
private fun MarkdownTableBlock(
    block: MarkdownBlock.Table,
    inlineCodeBg: Color,
    inlineCodeFg: Color,
    linkColor: Color,
    messageCache: AssistantMessageCache? = null,
    modifier: Modifier = Modifier,
) {
    val colors = Kira.colors
    val colCount = block.headers.size.coerceAtLeast(1)
    val headerStyle = Kira.typography.caption.copy(
        fontWeight = FontWeight.SemiBold,
        textDirection = TextDirection.Content,
    )
    val cellStyle = Kira.typography.caption.copy(
        textDirection = TextDirection.Content,
    )
    val horizontalPad = 12.dp
    val colGap = 12.dp
    val formattedHeaders = remember(messageCache, block.headers, inlineCodeBg, inlineCodeFg, linkColor) {
        block.headers.map {
            messageCache?.inlineMarkdown(it, inlineCodeBg, inlineCodeFg, linkColor, false)
                ?: formatInlineMarkdown(it, inlineCodeBg, inlineCodeFg, linkColor)
        }
    }
    val formattedRows = remember(messageCache, block.rows, block.headers.size, inlineCodeBg, inlineCodeFg, linkColor) {
        block.rows.map { row ->
            List(block.headers.size) { cIdx ->
                val raw = row.getOrElse(cIdx) { "" }
                messageCache?.inlineMarkdown(raw, inlineCodeBg, inlineCodeFg, linkColor, false)
                    ?: formatInlineMarkdown(raw, inlineCodeBg, inlineCodeFg, linkColor)
            }
        }
    }
    // Zero-subcomposition, zero-TextMeasurer column sizing: fast character-width estimation avoids
    // Skia text shaping every cell line inside BoxWithConstraints during LazyColumn scroll on iOS.
    val colWidths = remember(formattedHeaders, formattedRows) {
        List(colCount) { cIdx ->
            val headerChars = formattedHeaders.getOrNull(cIdx)?.text.orEmpty()
                .lineSequence().maxOfOrNull { it.length } ?: 0
            var maxChars = headerChars
            formattedRows.forEach { row ->
                val cellChars = row.getOrNull(cIdx)?.text.orEmpty()
                    .lineSequence().maxOfOrNull { it.length } ?: 0
                if (cellChars > maxChars) maxChars = cellChars
            }
            ((maxChars * 7.2f) + 18f).dp.coerceIn(76.dp, 168.dp)
        }
    }
    val totalChrome = horizontalPad * 2 + colGap * (colCount - 1)
    val tableMinWidth = colWidths.fold(totalChrome) { acc, w -> acc + w }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(TableShape)
            .border(1.dp, colors.borderSubtle, TableShape)
            .horizontalScroll(rememberScrollState()),
    ) {
        Column(modifier = Modifier.widthIn(min = tableMinWidth)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(KiraLayers.raised)
                    .padding(horizontal = horizontalPad, vertical = 7.dp),
                horizontalArrangement = Arrangement.spacedBy(colGap),
            ) {
                formattedHeaders.forEachIndexed { cIdx, header ->
                    Text(
                        text = header,
                        style = headerStyle,
                        color = colors.onSurface,
                        modifier = Modifier.width(colWidths[cIdx]),
                    )
                }
            }
            formattedRows.forEachIndexed { rIdx, row ->
                KiraDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(if (rIdx % 2 == 1) colors.surfaceVariant.copy(alpha = 0.4f) else Color.Transparent)
                        .padding(horizontal = horizontalPad, vertical = 7.dp),
                    horizontalArrangement = Arrangement.spacedBy(colGap),
                ) {
                    row.forEachIndexed { cIdx, cell ->
                        Text(
                            text = cell,
                            style = cellStyle,
                            color = colors.onSurface,
                            modifier = Modifier.width(colWidths[cIdx]),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MarkdownCodeBlock(
    block: MarkdownBlock.Code,
    index: Int,
    onPreviewArtifact: ((language: String, content: String) -> Unit)?,
    messageCache: AssistantMessageCache? = null,
    modifier: Modifier = Modifier,
) {
    val colors = Kira.colors
    val clipboard = LocalClipboardManager.current
    var copied by remember(block.content) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_500)
            copied = false
        }
    }
    val highlighted = remember(messageCache, block.content, colors.isDark) {
        messageCache?.highlightedCode(
            code = block.content,
            isDark = colors.isDark,
            keywordColor = colors.primary,
            stringColor = colors.success,
            commentColor = colors.onSurfaceVariant,
            numberColor = colors.warning,
        ) ?: highlightCode(
            code = block.content,
            keywordColor = colors.primary,
            stringColor = colors.success,
            commentColor = colors.onSurfaceVariant,
            numberColor = colors.warning,
        )
    }
    val copyLabel = stringResource(if (copied) Res.string.code_copied else Res.string.code_copy)
    val previewLabel = stringResource(Res.string.code_preview)
    val canPreview = onPreviewArtifact != null && block.language.lowercase() in PREVIEWABLE_CODE_LANGS
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(CodeBlockShape)
            .background(KiraLayers.card)
            .border(0.5.dp, KiraLayers.line, CodeBlockShape),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(KiraLayers.raised)
                .padding(horizontal = 10.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = block.language,
                style = Kira.typography.caption.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Medium,
                ),
                color = colors.onSurfaceVariant,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (canPreview) {
                    Row(
                        modifier = Modifier
                            .testTag("code.preview.$index")
                            .kiraActionSemantics(previewLabel, Role.Button, onClick = {
                                onPreviewArtifact.invoke(block.language, block.content)
                            })
                            .kiraClickable(shape = ActionPillShape, role = Role.Button, onClick = {
                                onPreviewArtifact.invoke(block.language, block.content)
                            })
                            .heightIn(min = 36.dp)
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        KiraVectorIcon(kind = KiraIconKind.EYE, tint = colors.primary, size = 13.dp)
                        Text(
                            text = previewLabel,
                            style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                            color = colors.primary,
                            modifier = Modifier.clearAndSetSemantics {},
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .testTag("code.copy.$index")
                        .kiraActionSemantics(copyLabel, Role.Button, onClick = {
                            clipboard.setText(AnnotatedString(block.content))
                            copied = true
                        })
                        .kiraClickable(shape = ActionPillShape, role = Role.Button, onClick = {
                            clipboard.setText(AnnotatedString(block.content))
                            copied = true
                        })
                        .heightIn(min = 36.dp)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    KiraVectorIcon(
                        kind = if (copied) KiraIconKind.CHECK else KiraIconKind.COPY,
                        tint = if (copied) colors.success else colors.onSurfaceVariant,
                        size = 13.dp,
                    )
                    Text(
                        text = copyLabel,
                        style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                        color = if (copied) colors.success else colors.onSurfaceVariant,
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                }
            }
        }
        Text(
            text = highlighted,
            style = Kira.typography.caption.copy(
                fontFamily = FontFamily.Monospace,
                textDirection = TextDirection.Ltr,
                lineHeight = 18.sp,
            ),
            color = colors.onSurface,
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(12.dp),
        )
    }
}

/** Interactive preview sheet for HTML, SVG, Mermaid, Markdown, JSON, and CSV code artifacts. */
@Composable
fun KiraArtifactSheet(
    language: String,
    content: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val clipboard = LocalClipboardManager.current
    var copied by remember(content) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_500)
            copied = false
        }
    }
    val colors = Kira.colors
    val isMarkdown = language.lowercase() in setOf("md", "markdown")
    KiraSheet(onDismiss = onDismiss, modifier = modifier.testTag("artifact.sheet")) { close ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(Res.string.artifact_preview_title, language),
                    style = Kira.typography.title,
                    color = colors.onSurface,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                KiraButton(
                    text = stringResource(if (copied) Res.string.code_copied else Res.string.code_copy),
                    icon = if (copied) KiraIconKind.CHECK else KiraIconKind.COPY,
                    onClick = {
                        clipboard.setText(AnnotatedString(content))
                        copied = true
                    },
                    style = KiraButtonStyle.Secondary,
                    modifier = Modifier.testTag("artifact.copy"),
                )
                KiraCircleIconButton(
                    icon = KiraIconKind.CLOSE,
                    contentDescriptionText = stringResource(Res.string.dismiss),
                    onClick = close,
                    modifier = Modifier.testTag("artifact.close"),
                )
            }
            if (isMarkdown) {
                KiraMessageBubble(
                    roleLabel = language,
                    text = content,
                    isUser = false,
                )
            } else {
                SelectionContainer {
                    Text(
                        text = remember(content, colors.isDark) {
                            highlightCode(
                                code = content,
                                keywordColor = colors.primary,
                                stringColor = colors.success,
                                commentColor = colors.onSurfaceVariant,
                                numberColor = colors.warning,
                            )
                        },
                        style = Kira.typography.caption.copy(
                            fontFamily = FontFamily.Monospace,
                            textDirection = TextDirection.Ltr,
                            lineHeight = 18.sp,
                        ),
                        color = colors.onSurface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(CodeBlockShape)
                            .background(colors.surfaceVariant)
                            .horizontalScroll(rememberScrollState())
                            .padding(12.dp),
                    )
                }
            }
        }
    }
}
