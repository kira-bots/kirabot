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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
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
import dev.kira.ui.markdown.formatInlineMarkdown
import dev.kira.ui.markdown.highlightCode
import dev.kira.ui.markdown.isFirstStrongRtl
import dev.kira.ui.markdown.parseMarkdownBlocks
import dev.kira.ui.markdown.stripInlineCitationWireMarkers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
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
 * One cache per open conversation. Thread-safe O(1) zero-copy dual-tier LRU isolating transient
 * streaming sessions (Tier 2) from finalized conversation caches (Tier 1) so active streaming
 * never evicts finalized messages, inline spans, or syntax-highlighted code blocks.
 */
@Stable
class AssistantMessageCache {
    private data class LegacyBlockEntry(
        val hash: Int,
        val length: Int,
        val text: String,
        val streaming: Boolean,
        val blocks: List<AssistantBlock>,
    )

    private data class FinalizedDocEntry(
        val hash: Int,
        val length: Int,
        val themeFingerprint: Long,
        val text: String,
        val doc: RenderedAssistantDocument,
    )

    private data class CodeKey(val hash: Int, val length: Int, val themeFingerprint: Long)
    private data class CodeEntry(val code: String, val highlighted: AnnotatedString)
    private data class InlineKey(val hash: Int, val length: Int, val isRtl: Boolean, val themeBits: Long)
    private data class InlineEntry(val raw: String, val formatted: AnnotatedString)

    private val lock = UiCacheLock()

    // Tier 1: Finalized messages ONLY (never polluted or evicted by streaming prefixes).
    private val finalizedLegacyBlocks = KiraLruCache<String, LegacyBlockEntry>(MAX_BLOCK_ENTRIES)
    private val finalizedDocs = KiraLruCache<String, FinalizedDocEntry>(MAX_BLOCK_ENTRIES)
    private val finalizedCode = KiraLruCache<CodeKey, CodeEntry>(MAX_CODE_ENTRIES)
    private val finalizedInline = KiraLruCache<InlineKey, InlineEntry>(MAX_INLINE_ENTRIES)

    // Tier 2: Transient streaming entries (strictly isolated from Tier 1).
    private val streamingLegacyBlocks = KiraLruCache<String, LegacyBlockEntry>(MAX_STREAMING_SESSIONS)
    private val liveSessions = KiraLruCache<String, IncrementalStreamingSession>(MAX_STREAMING_SESSIONS)

    internal fun blocks(id: String, text: String, streaming: Boolean): List<AssistantBlock> {
        val hash = text.hashCode()
        val len = text.length
        val cached = lock.withLock {
            val tier = if (streaming) streamingLegacyBlocks else finalizedLegacyBlocks
            tier.get(id)?.takeIf {
                it.streaming == streaming && it.hash == hash && it.length == len && it.text == text
            }?.blocks
        }
        if (cached != null) return cached

        val parsed = parseAssistantBlocks(text, streaming)
        if (len <= MAX_CACHED_TEXT_CHARS) {
            val entry = LegacyBlockEntry(hash, len, text, streaming, parsed)
            lock.withLock {
                if (streaming) streamingLegacyBlocks.put(id, entry)
                else finalizedLegacyBlocks.put(id, entry)
            }
        }
        return parsed
    }

    /** Instant O(1) synchronous lookup for LazyColumn scroll recycling of finalized messages. */
    internal fun getFinalizedSync(
        messageId: String,
        text: String,
        theme: RenderThemeSpec,
    ): RenderedAssistantDocument? {
        val hash = text.hashCode()
        val len = text.length
        return lock.withLock {
            val entry = finalizedDocs.get(messageId) ?: return@withLock null
            if (entry.themeFingerprint == theme.fingerprint &&
                entry.length == len &&
                entry.hash == hash &&
                entry.text == text
            ) {
                entry.doc
            } else {
                null
            }
        }
    }

    /**
     * Off-main incremental streaming update (`Dispatchers.Default`).
     * Never writes to Tier-1 finalized caches.
     */
    internal fun updateStreamingOffMain(
        messageId: String,
        text: String,
        theme: RenderThemeSpec,
    ): RenderedAssistantDocument {
        val session = lock.withLock {
            liveSessions.get(messageId) ?: IncrementalStreamingSession(messageId, theme).also {
                liveSessions.put(messageId, it)
            }
        }
        return session.update(text, theme)
    }

    /**
     * Finalizes and caches a completed assistant message in Tier 1.
     * Reuses 100% of already-frozen blocks when transitioning from an active [IncrementalStreamingSession].
     */
    internal fun finalizeAndCache(
        messageId: String,
        text: String,
        theme: RenderThemeSpec,
    ): RenderedAssistantDocument {
        getFinalizedSync(messageId, text, theme)?.let { return it }
        val existingSession = lock.withLock { liveSessions.remove(messageId) }
        val doc = if (existingSession != null) {
            existingSession.finish(text, theme)
        } else {
            renderFullFinalized(messageId, text, theme, this)
        }
        if (text.length <= MAX_CACHED_TEXT_CHARS) {
            val entry = FinalizedDocEntry(text.hashCode(), text.length, theme.fingerprint, text, doc)
            lock.withLock { finalizedDocs.put(messageId, entry) }
        }
        return doc
    }

    internal fun highlightedCode(code: String, theme: RenderThemeSpec): AnnotatedString {
        val key = CodeKey(code.hashCode(), code.length, theme.fingerprint)
        val cached = lock.withLock {
            finalizedCode.get(key)?.takeIf { it.code == code }?.highlighted
        }
        if (cached != null) return cached
        val rendered = highlightCode(
            code = code,
            keywordColor = theme.keywordColor,
            stringColor = theme.stringColor,
            commentColor = theme.commentColor,
            numberColor = theme.numberColor,
        )
        if (code.length <= MAX_CACHED_CODE_CHARS) {
            lock.withLock { finalizedCode.put(key, CodeEntry(code, rendered)) }
        }
        return rendered
    }

    internal fun highlightedCode(
        code: String,
        isDark: Boolean,
        keywordColor: Color,
        stringColor: Color,
        commentColor: Color,
        numberColor: Color,
    ): AnnotatedString {
        val fingerprint =
            (if (isDark) 1L else 0L) xor
                (keywordColor.value.toLong() * 2053L) xor
                (stringColor.value.toLong() * 8209L) xor
                (commentColor.value.toLong() * 32771L) xor
                (numberColor.value.toLong() * 65537L)
        val key = CodeKey(code.hashCode(), code.length, fingerprint)
        val cached = lock.withLock {
            finalizedCode.get(key)?.takeIf { it.code == code }?.highlighted
        }
        if (cached != null) return cached
        val rendered = highlightCode(
            code = code,
            keywordColor = keywordColor,
            stringColor = stringColor,
            commentColor = commentColor,
            numberColor = numberColor,
        )
        if (code.length <= MAX_CACHED_CODE_CHARS) {
            lock.withLock { finalizedCode.put(key, CodeEntry(code, rendered)) }
        }
        return rendered
    }

    internal fun inlineMarkdown(
        text: String,
        theme: RenderThemeSpec,
        isRtl: Boolean,
    ): AnnotatedString = inlineMarkdown(
        text = text,
        inlineCodeBg = theme.inlineCodeBg,
        inlineCodeFg = theme.inlineCodeFg,
        linkColor = theme.linkColor,
        isRtl = isRtl,
    )

    internal fun inlineMarkdown(
        text: String,
        inlineCodeBg: Color,
        inlineCodeFg: Color,
        linkColor: Color,
        isRtl: Boolean,
    ): AnnotatedString {
        val themeBits =
            (inlineCodeBg.value.toLong() * 31L) xor
                (inlineCodeFg.value.toLong() * 131L) xor
                (linkColor.value.toLong() * 521L)
        val key = InlineKey(text.hashCode(), text.length, isRtl, themeBits)
        val cached = lock.withLock {
            finalizedInline.get(key)?.takeIf { it.raw == text }?.formatted
        }
        if (cached != null) return cached
        val formatted = formatInlineMarkdown(text, inlineCodeBg, inlineCodeFg, linkColor, isRtl)
        if (text.length <= MAX_CACHED_INLINE_CHARS) {
            lock.withLock { finalizedInline.put(key, InlineEntry(text, formatted)) }
        }
        return formatted
    }

    internal fun finalizedDocCountForTest(): Int = lock.withLock { finalizedDocs.size }

    internal fun hasFinalizedDocForTest(messageId: String): Boolean =
        lock.withLock { finalizedDocs.peek(messageId) != null }

    internal fun activeSessionCountForTest(): Int = lock.withLock { liveSessions.size }

    private companion object {
        const val MAX_BLOCK_ENTRIES = 128
        const val MAX_CACHED_TEXT_CHARS = 524_288
        const val MAX_CODE_ENTRIES = 128
        const val MAX_CACHED_CODE_CHARS = 131_072
        const val MAX_INLINE_ENTRIES = 512
        const val MAX_CACHED_INLINE_CHARS = 16_384
        const val MAX_STREAMING_SESSIONS = 16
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
 * collapsible reasoning/tool work log, visual/document attachments, clickable citations,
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
    isScrollInProgress: () -> Boolean = { false },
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
        val inlineCodeBg = colors.onSurface.copy(alpha = if (colors.isDark) 0.11f else 0.07f)
        val inlineCodeFg = colors.onSurface.copy(alpha = 0.92f)
        val linkColor = colors.primary
        val renderTheme = remember(
            colors.isDark,
            inlineCodeBg,
            inlineCodeFg,
            linkColor,
            colors.primary,
            colors.success,
            colors.onSurfaceVariant,
            colors.warning,
        ) {
            RenderThemeSpec(
                isDark = colors.isDark,
                inlineCodeBg = inlineCodeBg,
                inlineCodeFg = inlineCodeFg,
                linkColor = linkColor,
                keywordColor = colors.primary,
                stringColor = colors.success,
                commentColor = colors.onSurfaceVariant,
                numberColor = colors.warning,
            )
        }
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
                    KiraInlineSpinner(modifier = Modifier.size(13.dp))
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
                    messageCache = messageCache,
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

            AssistantRenderedContent(
                messageId = messageId,
                markdownText = markdownText,
                isStreaming = isStreaming,
                theme = renderTheme,
                messageCache = messageCache,
                isScrollInProgress = isScrollInProgress,
                assistantBodyStyle = assistantBodyStyle,
                citations = citations,
                onCitationClick = onCitationClick,
                onPreviewArtifact = onPreviewArtifact,
                onRichUiAction = onRichUiAction,
                onExportBugReportSlice = onExportBugReportSlice,
                debugReportsEnabled = debugReportsEnabled,
            )
        }
    }
}

@Composable
private fun AssistantRenderedContent(
    messageId: String,
    markdownText: String,
    isStreaming: Boolean,
    theme: RenderThemeSpec,
    messageCache: AssistantMessageCache?,
    isScrollInProgress: () -> Boolean,
    assistantBodyStyle: TextStyle,
    citations: List<String>,
    onCitationClick: ((String) -> Unit)?,
    onPreviewArtifact: ((language: String, content: String) -> Unit)?,
    onRichUiAction: ((actionType: String, payload: String, label: String) -> Unit)?,
    onExportBugReportSlice: ((String) -> Unit)?,
    debugReportsEnabled: Boolean,
) {
    // 1. Synchronous O(1) cache hit for finalized messages (zero async flash on LazyColumn scroll).
    // Tiny finalized messages (<= 2KB) also render immediately on first composition.
    val cachedFinal = remember(messageCache, messageId, markdownText, isStreaming, theme.fingerprint) {
        if (!isStreaming) {
            messageCache?.getFinalizedSync(messageId, markdownText, theme)
                ?: if (markdownText.length <= SYNC_FINALIZE_THRESHOLD_CHARS) {
                    messageCache?.finalizeAndCache(messageId, markdownText, theme)
                        ?: renderFullFinalized(messageId, markdownText, theme)
                } else {
                    null
                }
        } else {
            null
        }
    }

    val latestText by rememberUpdatedState(markdownText)
    val latestTheme by rememberUpdatedState(theme)
    val latestScrolling by rememberUpdatedState(isScrollInProgress)

    var asyncDoc by remember(messageId) { mutableStateOf<RenderedAssistantDocument?>(cachedFinal) }

    // 2. Off-main Dispatchers.Default pipeline (conflated + scroll-aware frame pacing).
    LaunchedEffect(
        messageCache,
        messageId,
        isStreaming,
        theme.fingerprint,
        if (isStreaming) Unit else markdownText,
    ) {
        if (!isStreaming) {
            if (cachedFinal != null) {
                asyncDoc = cachedFinal
                return@LaunchedEffect
            }
            val finalDoc = withContext(Dispatchers.Default) {
                messageCache?.finalizeAndCache(messageId, latestText, latestTheme)
                    ?: renderFullFinalized(messageId, latestText, latestTheme)
            }
            asyncDoc = finalDoc
            return@LaunchedEffect
        }

        // Streaming mode: event-driven conflation -> zero wakeups when idle/waiting on tools.
        var lastCommitMark: TimeSource.Monotonic.ValueTimeMark? = null
        snapshotFlow { latestText }
            .distinctUntilChanged()
            .conflate()
            .collect { _ ->
                // Scroll-aware backpressure: give user fling gestures full 120Hz budget, and
                // align active non-scrolling streaming with the controller's unified ~33ms cadence
                // (eliminating triple-timer beating/stutter).
                val cadenceMs = if (latestScrolling()) 200L else 33L
                val elapsed = lastCommitMark?.elapsedNow()?.inWholeMilliseconds ?: Long.MAX_VALUE
                if (elapsed < cadenceMs) {
                    delay((cadenceMs - elapsed).coerceAtLeast(1L))
                }
                val snapshot = latestText
                val activeTheme = latestTheme
                val doc = withContext(Dispatchers.Default) {
                    messageCache?.updateStreamingOffMain(messageId, snapshot, activeTheme)
                        ?: renderFullStreamingFallback(messageId, snapshot, activeTheme)
                }
                asyncDoc = doc
                lastCommitMark = TimeSource.Monotonic.markNow()
            }
    }

    val doc = cachedFinal ?: asyncDoc

    // Avoid wrapping the entire multi-block LazyColumn item in SelectionContainer:
    // on Compose Multiplatform/iOS, SelectionRegistrar tracks every text layout across every
    // scroll offset tick and causes severe scroll jank.
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (doc != null) {
            // SKIPPED IN O(1) ON ~95% OF STREAMING TICKS (doc.frozenBlocks === previous)!
            FrozenBlocksSection(
                blocks = doc.frozenBlocks,
                assistantBodyStyle = assistantBodyStyle,
                onPreviewArtifact = onPreviewArtifact,
                onRichUiAction = onRichUiAction,
                onExportBugReportSlice = onExportBugReportSlice,
                debugReportsEnabled = debugReportsEnabled,
            )
            if (doc.tailPrefixBlocks.items.isNotEmpty()) {
                val baseIdx = doc.frozenBlocks.items.size
                doc.tailPrefixBlocks.items.forEachIndexed { idx, block ->
                    key(block.key) {
                        RenderedBlockItem(
                            block = block,
                            isFirst = baseIdx == 0 && idx == 0,
                            assistantBodyStyle = assistantBodyStyle,
                            onPreviewArtifact = onPreviewArtifact,
                            onRichUiAction = onRichUiAction,
                            onExportBugReportSlice = onExportBugReportSlice,
                            debugReportsEnabled = debugReportsEnabled,
                        )
                    }
                }
            }
            // ONLY THIS SINGLE NODE RECOMPOSES ON STREAMING TICKS!
            doc.activeTailBlock?.let { tail ->
                key(tail.key) {
                    RenderedBlockItem(
                        block = tail,
                        isFirst = doc.frozenBlocks.items.isEmpty() && doc.tailPrefixBlocks.items.isEmpty(),
                        assistantBodyStyle = assistantBodyStyle,
                        onPreviewArtifact = onPreviewArtifact,
                        onRichUiAction = onRichUiAction,
                        onExportBugReportSlice = onExportBugReportSlice,
                        debugReportsEnabled = debugReportsEnabled,
                    )
                }
            }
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

private const val SYNC_FINALIZE_THRESHOLD_CHARS = 2_048

@Composable
private fun FrozenBlocksSection(
    blocks: ImmutableBlockList,
    assistantBodyStyle: TextStyle,
    onPreviewArtifact: ((language: String, content: String) -> Unit)?,
    onRichUiAction: ((actionType: String, payload: String, label: String) -> Unit)?,
    onExportBugReportSlice: ((String) -> Unit)?,
    debugReportsEnabled: Boolean,
) {
    blocks.items.forEachIndexed { idx, block ->
        key(block.key) {
            RenderedBlockItem(
                block = block,
                isFirst = idx == 0,
                assistantBodyStyle = assistantBodyStyle,
                onPreviewArtifact = onPreviewArtifact,
                onRichUiAction = onRichUiAction,
                onExportBugReportSlice = onExportBugReportSlice,
                debugReportsEnabled = debugReportsEnabled,
            )
        }
    }
}

@Composable
private fun RenderedBlockItem(
    block: RenderedBlock,
    isFirst: Boolean,
    assistantBodyStyle: TextStyle,
    onPreviewArtifact: ((language: String, content: String) -> Unit)?,
    onRichUiAction: ((actionType: String, payload: String, label: String) -> Unit)?,
    onExportBugReportSlice: ((String) -> Unit)?,
    debugReportsEnabled: Boolean,
) {
    val colors = Kira.colors
    when (block) {
        is RenderedBlock.Structured -> {
            RichChatCard(block.part, debugReportsEnabled, onRichUiAction, onExportBugReportSlice)
        }
        is RenderedBlock.Heading -> {
            CompositionLocalProvider(LocalLayoutDirection provides if (block.isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                Text(
                    text = block.formatted,
                    style = Kira.typography.title.copy(
                        fontSize = when (block.level) {
                            1 -> 17.5.sp
                            2 -> 16.sp
                            else -> 15.sp
                        },
                        lineHeight = 24.sp,
                        textDirection = if (block.isRtl) TextDirection.Rtl else TextDirection.Ltr,
                    ),
                    color = colors.onSurface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = if (!isFirst) 6.dp else 0.dp, bottom = 2.dp)
                        .semantics { heading() },
                )
            }
        }
        is RenderedBlock.Bullet -> {
            CompositionLocalProvider(LocalLayoutDirection provides if (block.isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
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
                            textDirection = if (block.isRtl) TextDirection.Rtl else TextDirection.Ltr,
                        ),
                        color = colors.primary,
                    )
                    Text(
                        text = block.formatted,
                        style = assistantBodyStyle.copy(
                            textDirection = if (block.isRtl) TextDirection.Rtl else TextDirection.Ltr,
                        ),
                        color = colors.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        is RenderedBlock.OrderedItem -> {
            CompositionLocalProvider(LocalLayoutDirection provides if (block.isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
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
                            textDirection = if (block.isRtl) TextDirection.Rtl else TextDirection.Ltr,
                        ),
                        color = colors.primary,
                    )
                    Text(
                        text = block.formatted,
                        style = assistantBodyStyle.copy(
                            textDirection = if (block.isRtl) TextDirection.Rtl else TextDirection.Ltr,
                        ),
                        color = colors.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        is RenderedBlock.Quote -> {
            CompositionLocalProvider(LocalLayoutDirection provides if (block.isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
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
                        text = block.formatted,
                        style = assistantBodyStyle.copy(
                            fontStyle = FontStyle.Italic,
                            textDirection = if (block.isRtl) TextDirection.Rtl else TextDirection.Ltr,
                        ),
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        is RenderedBlock.HorizontalRule -> KiraDivider(modifier = Modifier.padding(vertical = 2.dp))
        is RenderedBlock.Table -> RenderedTableBlock(block = block)
        is RenderedBlock.Paragraph -> {
            CompositionLocalProvider(LocalLayoutDirection provides if (block.isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                Text(
                    text = block.formatted,
                    style = assistantBodyStyle.copy(
                        textDirection = if (block.isRtl) TextDirection.Rtl else TextDirection.Ltr,
                    ),
                    color = colors.onSurface,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        is RenderedBlock.Code -> RenderedCodeBlock(
            block = block,
            onPreviewArtifact = onPreviewArtifact,
        )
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
    messageCache: AssistantMessageCache?,
    onOpenScheduleHistory: ((daemonId: String, scheduleId: String, title: String, daemonLabel: String) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = Kira.colors
    val clipboard = LocalClipboardManager.current
    val accent = when {
        scheduled.failed -> colors.danger
        scheduled.priority == "high" -> colors.warning
        scheduled.priority == "low" -> colors.onSurfaceVariant
        else -> colors.primary
    }
    val stripeColor = accent.copy(alpha = 0.85f)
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
    val formattedBody = remember(messageCache, cleanedScheduledBody, inlineCodeBg, inlineCodeFg, linkColor, bodyIsRtl) {
        if (cleanedScheduledBody.isNotBlank()) {
            messageCache?.inlineMarkdown(cleanedScheduledBody, inlineCodeBg, inlineCodeFg, linkColor, bodyIsRtl)
                ?: formatInlineMarkdown(cleanedScheduledBody, inlineCodeBg, inlineCodeFg, linkColor, bodyIsRtl)
        } else {
            null
        }
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(ScheduleCardShape)
            .background(KiraLayers.raised)
            .drawBehind {
                val barPx = 3.dp.toPx()
                val x = if (layoutDirection == LayoutDirection.Rtl) size.width - barPx else 0f
                drawRect(stripeColor, Offset(x, 0f), Size(barPx, size.height))
            }
            .border(0.5.dp, colors.borderSubtle, ScheduleCardShape)
            .then(openHistoryMod)
            .padding(start = 15.dp, end = 12.dp, top = 10.dp, bottom = 10.dp)
            .testTag("chat.msg.$messageId.schedule-card"),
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
                    var rawCopied by remember(scheduled.rawDetails) { mutableStateOf(false) }
                    LaunchedEffect(rawCopied) {
                        if (rawCopied) {
                            delay(1_500)
                            rawCopied = false
                        }
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(CodeBlockShape)
                            .background(colors.surface)
                            .border(0.5.dp, colors.borderSubtle, CodeBlockShape)
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            val rawCopyLabel = stringResource(if (rawCopied) Res.string.code_copied else Res.string.code_copy)
                            Text(
                                text = rawCopyLabel,
                                style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                                color = if (rawCopied) colors.success else colors.primary,
                                modifier = Modifier
                                    .kiraClickable(shape = ActionPillShape, role = Role.Button) {
                                        clipboard.setText(AnnotatedString(scheduled.rawDetails))
                                        rawCopied = true
                                    }
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                        Text(
                            text = scheduled.rawDetails,
                            style = Kira.typography.caption.copy(
                                fontFamily = FontFamily.Monospace,
                                textDirection = TextDirection.Ltr,
                            ),
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RenderedTableBlock(
    block: RenderedBlock.Table,
    modifier: Modifier = Modifier,
) {
    val colors = Kira.colors
    val fontScale = LocalDensity.current.fontScale.coerceIn(1f, 1.4f)
    val colCount = block.headers.cells.size.coerceAtLeast(1)
    val horizontalPad = 12.dp
    val colGap = 12.dp
    val colWidths = remember(block.colWidthsDpBase, fontScale) {
        block.colWidthsDpBase.values.map { (it * fontScale).dp }
    }
    val totalChrome = horizontalPad * 2 + colGap * (colCount - 1)
    val tableMinWidth = remember(colWidths, totalChrome) {
        colWidths.fold(totalChrome) { acc, w -> acc + w }
    }
    val headerBaseStyle = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold)
    val cellBaseStyle = Kira.typography.caption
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
                block.headers.cells.forEachIndexed { cIdx, header ->
                    Text(
                        text = header.formatted,
                        style = headerBaseStyle.copy(
                            textDirection = if (header.isRtl) TextDirection.Rtl else TextDirection.Ltr,
                        ),
                        color = colors.onSurface,
                        modifier = Modifier.width(colWidths[cIdx]),
                    )
                }
            }
            block.rows.rows.forEachIndexed { rIdx, row ->
                KiraDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(if (rIdx % 2 == 1) colors.surfaceVariant.copy(alpha = 0.4f) else Color.Transparent)
                        .padding(horizontal = horizontalPad, vertical = 7.dp),
                    horizontalArrangement = Arrangement.spacedBy(colGap),
                ) {
                    row.cells.forEachIndexed { cIdx, cell ->
                        Text(
                            text = cell.formatted,
                            style = cellBaseStyle.copy(
                                textDirection = if (cell.isRtl) TextDirection.Rtl else TextDirection.Ltr,
                            ),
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
private fun RenderedCodeBlock(
    block: RenderedBlock.Code,
    onPreviewArtifact: ((language: String, content: String) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = Kira.colors
    val clipboard = LocalClipboardManager.current
    var copied by remember(block.key) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_500)
            copied = false
        }
    }
    val copyLabel = stringResource(if (copied) Res.string.code_copied else Res.string.code_copy)
    val previewLabel = stringResource(Res.string.code_preview)
    val showPreview = onPreviewArtifact != null && block.canPreview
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
                if (showPreview) {
                    Row(
                        modifier = Modifier
                            .testTag("code.preview.${block.blockIndex}")
                            .kiraActionSemantics(previewLabel, Role.Button, onClick = {
                                onPreviewArtifact.invoke(block.language, block.rawCode)
                            })
                            .kiraClickable(shape = ActionPillShape, role = Role.Button, onClick = {
                                onPreviewArtifact.invoke(block.language, block.rawCode)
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
                        .testTag("code.copy.${block.blockIndex}")
                        .kiraActionSemantics(copyLabel, Role.Button, onClick = {
                            clipboard.setText(AnnotatedString(block.rawCode))
                            copied = true
                        })
                        .kiraClickable(shape = ActionPillShape, role = Role.Button, onClick = {
                            clipboard.setText(AnnotatedString(block.rawCode))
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
            text = block.highlighted,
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
                val highlighted by produceState(
                    initialValue = if (content.length <= SYNC_FINALIZE_THRESHOLD_CHARS) {
                        highlightCode(
                            code = content,
                            keywordColor = colors.primary,
                            stringColor = colors.success,
                            commentColor = colors.onSurfaceVariant,
                            numberColor = colors.warning,
                            language = language,
                        )
                    } else {
                        AnnotatedString(content)
                    },
                    key1 = content,
                    key2 = colors.isDark,
                    key3 = language,
                ) {
                    if (content.length > SYNC_FINALIZE_THRESHOLD_CHARS) {
                        value = withContext(Dispatchers.Default) {
                            highlightCode(
                                code = content,
                                keywordColor = colors.primary,
                                stringColor = colors.success,
                                commentColor = colors.onSurfaceVariant,
                                numberColor = colors.warning,
                                language = language,
                            )
                        }
                    }
                }
                SelectionContainer {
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
