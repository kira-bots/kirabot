package dev.kira.ui.designsystem.components

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import dev.kira.ui.markdown.MarkdownBlock
import dev.kira.ui.markdown.PREVIEWABLE_CODE_LANGS
import dev.kira.ui.markdown.formatInlineMarkdown
import dev.kira.ui.markdown.highlightCode
import dev.kira.ui.markdown.isFirstStrongRtl
import dev.kira.ui.markdown.parseMarkdownBlocks

private val SAVEABLE_SCRIPT_LANGS = setOf("python", "bash", "sh", "js", "node")

@Immutable
internal data class RenderThemeSpec(
    val isDark: Boolean,
    val inlineCodeBg: Color,
    val inlineCodeFg: Color,
    val linkColor: Color,
    val keywordColor: Color,
    val stringColor: Color,
    val commentColor: Color,
    val numberColor: Color,
) {
    /** Compact 64-bit fingerprint covering Dark/Light and every syntax/inline palette color. */
    val fingerprint: Long =
        (if (isDark) 1L else 0L) xor
            (inlineCodeBg.value.toLong() * 31L) xor
            (inlineCodeFg.value.toLong() * 131L) xor
            (linkColor.value.toLong() * 521L) xor
            (keywordColor.value.toLong() * 2053L) xor
            (stringColor.value.toLong() * 8209L) xor
            (commentColor.value.toLong() * 32771L) xor
            (numberColor.value.toLong() * 65537L)
}

@Immutable
internal data class ImmutableBlockList(val items: List<RenderedBlock>) {
    companion object {
        val Empty = ImmutableBlockList(emptyList())
    }
}

@Immutable
internal data class RenderedTableCell(
    val formatted: AnnotatedString,
    val isRtl: Boolean,
)

@Immutable
internal data class ImmutableTableCellList(val cells: List<RenderedTableCell>)

@Immutable
internal data class ImmutableTableRows(val rows: List<ImmutableTableCellList>)

@Immutable
internal data class ImmutableFloatList(val values: List<Float>)

/**
 * Self-contained `@Immutable` pre-rendered assistant document produced strictly off the UI thread.
 *
 * [frozenBlocks] holds completed prefix blocks and preserves object identity (`===`) across
 * intra-block streaming ticks so `FrozenBlocksSection` skips in a single reference check.
 * [tailPrefixBlocks] is normally empty and only holds extra unfrozen blocks before a safe freeze
 * boundary. [activeTailBlock] is the single live trailing block being appended to during streaming
 * (`null` when finalized).
 */
@Immutable
internal data class RenderedAssistantDocument(
    val messageId: String,
    val isStreaming: Boolean,
    val hasSaveableScript: Boolean,
    val frozenBlocks: ImmutableBlockList,
    val tailPrefixBlocks: ImmutableBlockList = ImmutableBlockList.Empty,
    val activeTailBlock: RenderedBlock? = null,
) {
    /** Flat view of all rendered blocks in document order (used by equivalence tests). */
    fun allBlocks(): List<RenderedBlock> = buildList(
        frozenBlocks.items.size + tailPrefixBlocks.items.size + if (activeTailBlock != null) 1 else 0,
    ) {
        addAll(frozenBlocks.items)
        addAll(tailPrefixBlocks.items)
        if (activeTailBlock != null) add(activeTailBlock)
    }
}

@Immutable
internal sealed interface RenderedBlock {
    /**
     * Deterministic key (`"$messageId:b:$blockIndex"`). When [RenderedAssistantDocument.activeTailBlock]
     * at index K freezes into `frozenBlocks[K]`, it preserves the exact same [key] so Compose retains
     * horizontal scroll state, copied feedback, and rich card tab selection with zero flicker.
     */
    val key: String

    @Immutable
    data class Heading(
        override val key: String,
        val level: Int,
        val formatted: AnnotatedString,
        val isRtl: Boolean,
    ) : RenderedBlock

    @Immutable
    data class Paragraph(
        override val key: String,
        val formatted: AnnotatedString,
        val isRtl: Boolean,
    ) : RenderedBlock

    @Immutable
    data class Bullet(
        override val key: String,
        val indentLevel: Int,
        val formatted: AnnotatedString,
        val isRtl: Boolean,
    ) : RenderedBlock

    @Immutable
    data class OrderedItem(
        override val key: String,
        val number: String,
        val indentLevel: Int,
        val formatted: AnnotatedString,
        val isRtl: Boolean,
    ) : RenderedBlock

    @Immutable
    data class Quote(
        override val key: String,
        val formatted: AnnotatedString,
        val isRtl: Boolean,
    ) : RenderedBlock

    @Immutable
    data class HorizontalRule(override val key: String) : RenderedBlock

    @Immutable
    data class Code(
        override val key: String,
        val language: String,
        val rawCode: String,
        val highlighted: AnnotatedString,
        val canPreview: Boolean,
        val blockIndex: Int,
    ) : RenderedBlock

    @Immutable
    data class Table(
        override val key: String,
        val headers: ImmutableTableCellList,
        val rows: ImmutableTableRows,
        val colWidthsDpBase: ImmutableFloatList,
    ) : RenderedBlock

    @Immutable
    data class Structured(
        override val key: String,
        val part: RichPart,
    ) : RenderedBlock
}

internal fun blockKey(messageId: String, blockIndex: Int): String = "$messageId:b:$blockIndex"

internal fun renderMarkdownBlock(
    block: MarkdownBlock,
    messageId: String,
    blockIndex: Int,
    theme: RenderThemeSpec,
    formatInline: (raw: String, isRtl: Boolean) -> AnnotatedString,
    highlightCodeFn: (code: String) -> AnnotatedString,
): RenderedBlock {
    val key = blockKey(messageId, blockIndex)
    return when (block) {
        is MarkdownBlock.Heading -> {
            val isRtl = isFirstStrongRtl(block.text)
            RenderedBlock.Heading(
                key = key,
                level = block.level,
                formatted = formatInline(block.text, isRtl),
                isRtl = isRtl,
            )
        }
        is MarkdownBlock.Paragraph -> {
            val isRtl = isFirstStrongRtl(block.text)
            RenderedBlock.Paragraph(
                key = key,
                formatted = formatInline(block.text, isRtl),
                isRtl = isRtl,
            )
        }
        is MarkdownBlock.Bullet -> {
            val isRtl = isFirstStrongRtl(block.text)
            RenderedBlock.Bullet(
                key = key,
                indentLevel = block.indentLevel,
                formatted = formatInline(block.text, isRtl),
                isRtl = isRtl,
            )
        }
        is MarkdownBlock.OrderedItem -> {
            val isRtl = isFirstStrongRtl(block.text)
            RenderedBlock.OrderedItem(
                key = key,
                number = block.number,
                indentLevel = block.indentLevel,
                formatted = formatInline(block.text, isRtl),
                isRtl = isRtl,
            )
        }
        is MarkdownBlock.Quote -> {
            val isRtl = isFirstStrongRtl(block.text)
            RenderedBlock.Quote(
                key = key,
                formatted = formatInline(block.text, isRtl),
                isRtl = isRtl,
            )
        }
        MarkdownBlock.HorizontalRule -> RenderedBlock.HorizontalRule(key = key)
        is MarkdownBlock.Code -> RenderedBlock.Code(
            key = key,
            language = block.language,
            rawCode = block.content,
            highlighted = highlightCodeFn(block.content),
            canPreview = block.language.lowercase() in PREVIEWABLE_CODE_LANGS,
            blockIndex = blockIndex,
        )
        is MarkdownBlock.Table -> {
            val colCount = block.headers.size.coerceAtLeast(1)
            val headerCells = block.headers.map { raw ->
                val isRtl = isFirstStrongRtl(raw)
                RenderedTableCell(formatted = formatInline(raw, isRtl), isRtl = isRtl)
            }
            val renderedRows = block.rows.map { row ->
                ImmutableTableCellList(
                    List(block.headers.size) { cIdx ->
                        val raw = row.getOrElse(cIdx) { "" }
                        val isRtl = isFirstStrongRtl(raw)
                        RenderedTableCell(formatted = formatInline(raw, isRtl), isRtl = isRtl)
                    },
                )
            }
            val baseWidths = List(colCount) { cIdx ->
                val headerChars = headerCells.getOrNull(cIdx)?.formatted?.text.orEmpty()
                    .lineSequence().maxOfOrNull { it.length } ?: 0
                var maxChars = headerChars
                renderedRows.forEach { row ->
                    val cellChars = row.cells.getOrNull(cIdx)?.formatted?.text.orEmpty()
                        .lineSequence().maxOfOrNull { it.length } ?: 0
                    if (cellChars > maxChars) maxChars = cellChars
                }
                ((maxChars * 7.2f) + 18f).coerceIn(76f, 168f)
            }
            RenderedBlock.Table(
                key = key,
                headers = ImmutableTableCellList(headerCells),
                rows = ImmutableTableRows(renderedRows),
                colWidthsDpBase = ImmutableFloatList(baseWidths),
            )
        }
    }
}

private fun isSaveableCodeBlock(block: RenderedBlock): Boolean =
    block is RenderedBlock.Code && block.language.lowercase() in SAVEABLE_SCRIPT_LANGS

/** One-shot finalized renderer (uses Tier-1 inline/code caches when [cache] is provided). */
internal fun renderFullFinalized(
    messageId: String,
    text: String,
    theme: RenderThemeSpec,
    cache: AssistantMessageCache? = null,
): RenderedAssistantDocument {
    val formatInline: (String, Boolean) -> AnnotatedString = { raw, isRtl ->
        cache?.inlineMarkdown(raw, theme, isRtl)
            ?: formatInlineMarkdown(raw, theme.inlineCodeBg, theme.inlineCodeFg, theme.linkColor, isRtl)
    }
    val highlightCodeFn: (String) -> AnnotatedString = { code ->
        cache?.highlightedCode(code, theme)
            ?: highlightCode(
                code = code,
                keywordColor = theme.keywordColor,
                stringColor = theme.stringColor,
                commentColor = theme.commentColor,
                numberColor = theme.numberColor,
            )
    }
    val rendered = ArrayList<RenderedBlock>()
    var nextIndex = 0
    var hasScript = text.startsWith("[[kira-schedule|")
    for (part in parseRichChatUi(text, streaming = false)) {
        if (part is RichPart.Markdown) {
            for (md in parseMarkdownBlocks(part.text)) {
                val rb = renderMarkdownBlock(md, messageId, nextIndex++, theme, formatInline, highlightCodeFn)
                if (!hasScript && isSaveableCodeBlock(rb)) hasScript = true
                rendered.add(rb)
            }
        } else {
            rendered.add(RenderedBlock.Structured(blockKey(messageId, nextIndex++), part))
        }
    }
    return RenderedAssistantDocument(
        messageId = messageId,
        isStreaming = false,
        hasSaveableScript = hasScript,
        frozenBlocks = if (rendered.isEmpty()) ImmutableBlockList.Empty else ImmutableBlockList(rendered),
        tailPrefixBlocks = ImmutableBlockList.Empty,
        activeTailBlock = null,
    )
}

/** Fallback streaming renderer when no [AssistantMessageCache] is provided. */
internal fun renderFullStreamingFallback(
    messageId: String,
    text: String,
    theme: RenderThemeSpec,
): RenderedAssistantDocument {
    val formatInline: (String, Boolean) -> AnnotatedString = { raw, isRtl ->
        formatInlineMarkdown(raw, theme.inlineCodeBg, theme.inlineCodeFg, theme.linkColor, isRtl)
    }
    val highlightCodeFn: (String) -> AnnotatedString = { code ->
        highlightCode(
            code = code,
            keywordColor = theme.keywordColor,
            stringColor = theme.stringColor,
            commentColor = theme.commentColor,
            numberColor = theme.numberColor,
        )
    }
    val rendered = ArrayList<RenderedBlock>()
    var nextIndex = 0
    var hasScript = text.startsWith("[[kira-schedule|")
    for (part in parseRichChatUi(text, streaming = true)) {
        if (part is RichPart.Markdown) {
            for (md in parseMarkdownBlocks(part.text)) {
                val rb = renderMarkdownBlock(md, messageId, nextIndex++, theme, formatInline, highlightCodeFn)
                if (!hasScript && isSaveableCodeBlock(rb)) hasScript = true
                rendered.add(rb)
            }
        } else {
            rendered.add(RenderedBlock.Structured(blockKey(messageId, nextIndex++), part))
        }
    }
    val frozen = if (rendered.size > 1) ImmutableBlockList(rendered.subList(0, rendered.size - 1)) else ImmutableBlockList.Empty
    return RenderedAssistantDocument(
        messageId = messageId,
        isStreaming = true,
        hasSaveableScript = hasScript,
        frozenBlocks = frozen,
        tailPrefixBlocks = ImmutableBlockList.Empty,
        activeTailBlock = rendered.lastOrNull(),
    )
}

/**
 * Stateful O(Δ) incremental prefix-freezing streaming parser.
 *
 * Runs strictly off the UI thread (`Dispatchers.Default`) and NEVER inserts transient streaming
 * prefixes into Tier-1 finalized caches. Guarantees bit-for-bit identical [RenderedBlock] output
 * upon [finish] compared to [renderFullFinalized], while reusing 100% of already-frozen blocks.
 */
internal class IncrementalStreamingSession(
    private val messageId: String,
    private var theme: RenderThemeSpec,
) {
    private val sessionLock = UiCacheLock()

    private var lastText: String = ""
    private var frozenOffset: Int = 0
    private var frozenBlocksList: MutableList<RenderedBlock> = ArrayList()
    private var frozenSnapshot: ImmutableBlockList = ImmutableBlockList.Empty
    private var nextBlockIndex: Int = 0
    private var hasSaveableScript: Boolean = false

    // Incremental scan state for an open rich-UI card (`[[kira-ui]]` / ```kira-ui / bug-report).
    private var openRichMarkerOffset: Int = -1
    private var openRichScanPos: Int = 0
    private var openRichQuoted: Boolean = false
    private var openRichEscaped: Boolean = false

    // Line-incremental syntax highlight state for an open Markdown code fence.
    private var openCodeFenceOffset: Int = -1
    private var openCodeLang: String = ""
    private var openCodePrefix: String = ""
    private var openCodeHighlightedPrefix: AnnotatedString? = null
    private var openCodeHighlightedLen: Int = 0

    internal val frozenBlockCount: Int
        get() = sessionLock.withLock { frozenBlocksList.size }

    fun update(newText: String, newTheme: RenderThemeSpec): RenderedAssistantDocument =
        sessionLock.withLock {
            if (newTheme.fingerprint != theme.fingerprint ||
                newText.length < lastText.length ||
                !newText.startsWith(lastText)
            ) {
                reset(newTheme)
            }
            lastText = newText
            if (newText.startsWith("[[kira-schedule|")) {
                hasSaveableScript = true
            }
            val (tailPrefix, activeTail) = processTail(newText, streaming = true)
            RenderedAssistantDocument(
                messageId = messageId,
                isStreaming = true,
                hasSaveableScript = hasSaveableScript,
                frozenBlocks = frozenSnapshot,
                tailPrefixBlocks = tailPrefix,
                activeTailBlock = activeTail,
            )
        }

    fun finish(finalText: String, newTheme: RenderThemeSpec): RenderedAssistantDocument =
        sessionLock.withLock {
            if (newTheme.fingerprint != theme.fingerprint ||
                finalText.length < lastText.length ||
                !finalText.startsWith(lastText)
            ) {
                reset(newTheme)
            }
            lastText = finalText
            if (finalText.startsWith("[[kira-schedule|")) {
                hasSaveableScript = true
            }
            processTail(finalText, streaming = false)
            clearOpenCodeState()
            clearOpenRichState()
            RenderedAssistantDocument(
                messageId = messageId,
                isStreaming = false,
                hasSaveableScript = hasSaveableScript,
                frozenBlocks = frozenSnapshot,
                tailPrefixBlocks = ImmutableBlockList.Empty,
                activeTailBlock = null,
            )
        }

    private fun reset(newTheme: RenderThemeSpec) {
        theme = newTheme
        lastText = ""
        frozenOffset = 0
        frozenBlocksList = ArrayList()
        frozenSnapshot = ImmutableBlockList.Empty
        nextBlockIndex = 0
        hasSaveableScript = false
        clearOpenRichState()
        clearOpenCodeState()
    }

    private fun clearOpenRichState() {
        openRichMarkerOffset = -1
        openRichScanPos = 0
        openRichQuoted = false
        openRichEscaped = false
    }

    private fun clearOpenCodeState() {
        openCodeFenceOffset = -1
        openCodeLang = ""
        openCodePrefix = ""
        openCodeHighlightedPrefix = null
        openCodeHighlightedLen = 0
    }

    private fun appendFrozen(blocks: List<RenderedBlock>) {
        if (blocks.isEmpty()) return
        for (b in blocks) {
            if (!hasSaveableScript && isSaveableCodeBlock(b)) hasSaveableScript = true
            frozenBlocksList.add(b)
        }
        // Create a fresh ImmutableBlockList snapshot ONLY when new blocks actually freeze.
        frozenSnapshot = ImmutableBlockList(frozenBlocksList.toList())
    }

    private fun appendFrozenSingle(block: RenderedBlock) {
        if (!hasSaveableScript && isSaveableCodeBlock(block)) hasSaveableScript = true
        frozenBlocksList.add(block)
        frozenSnapshot = ImmutableBlockList(frozenBlocksList.toList())
    }

    private fun formatInlineLocal(raw: String, isRtl: Boolean): AnnotatedString =
        formatInlineMarkdown(raw, theme.inlineCodeBg, theme.inlineCodeFg, theme.linkColor, isRtl)

    private fun highlightCodeLocal(code: String): AnnotatedString =
        highlightCode(
            code = code,
            keywordColor = theme.keywordColor,
            stringColor = theme.stringColor,
            commentColor = theme.commentColor,
            numberColor = theme.numberColor,
        )

    private fun freezeMarkdownSegment(segment: String) {
        if (segment.isEmpty()) return
        val mdBlocks = parseMarkdownBlocks(segment)
        if (mdBlocks.isEmpty()) return
        val rendered = ArrayList<RenderedBlock>(mdBlocks.size)
        for (md in mdBlocks) {
            rendered.add(
                renderMarkdownBlock(
                    block = md,
                    messageId = messageId,
                    blockIndex = nextBlockIndex++,
                    theme = theme,
                    formatInline = ::formatInlineLocal,
                    highlightCodeFn = ::highlightCodeLocal,
                ),
            )
        }
        appendFrozen(rendered)
    }

    private fun processTail(text: String, streaming: Boolean): Pair<ImmutableBlockList, RenderedBlock?> {
        while (frozenOffset < text.length) {
            // Rule A: Rich-UI blocks (`[[kira-ui]]`, ```kira-ui, bug reports).
            val richMatch = text.findAnyOf(richChatMarkers, frozenOffset)
            if (richMatch != null) {
                val (markerIdx, marker) = richMatch
                if (markerIdx > frozenOffset) {
                    clearOpenCodeState()
                    freezeMarkdownSegment(text.substring(frozenOffset, markerIdx))
                    frozenOffset = markerIdx
                }
                val end = if (marker.startsWith("[")) marker.replace("[[", "[[/") else "```"
                val payloadStart = markerIdx + marker.length
                val closeIdx = incrementalRichClosingIndex(text, markerIdx, payloadStart, end, streaming)
                if (closeIdx < 0) {
                    val part = if (streaming) RichPart.Preparing else RichPart.Unavailable
                    val block = RenderedBlock.Structured(blockKey(messageId, nextBlockIndex), part)
                    if (!streaming) {
                        nextBlockIndex++
                        appendFrozenSingle(block)
                        frozenOffset = text.length
                        clearOpenRichState()
                        return ImmutableBlockList.Empty to null
                    }
                    return ImmutableBlockList.Empty to block
                }
                val decoded = decodeRichChatCard(text.substring(payloadStart, closeIdx), "bug-report" in marker)
                appendFrozenSingle(RenderedBlock.Structured(blockKey(messageId, nextBlockIndex++), decoded))
                frozenOffset = closeIdx + end.length
                clearOpenRichState()
                continue
            }

            // No rich-UI marker from frozenOffset..text.length.
            clearOpenRichState()
            val partialRichLen = if (streaming) {
                val suffixCheckStart = (text.length - MAX_RICH_MARKER_LEN).coerceAtLeast(frozenOffset)
                val tailSuffix = text.substring(suffixCheckStart)
                richChatMarkers.maxOf { marker ->
                    (marker.length - 1 downTo 1).firstOrNull { tailSuffix.endsWith(marker.take(it)) } ?: 0
                }
            } else {
                0
            }
            val visibleEnd = (text.length - partialRichLen).coerceAtLeast(frozenOffset)
            if (visibleEnd <= frozenOffset) {
                return ImmutableBlockList.Empty to null
            }

            if (!streaming) {
                clearOpenCodeState()
                freezeMarkdownSegment(text.substring(frozenOffset, visibleEnd))
                frozenOffset = visibleEnd
                return ImmutableBlockList.Empty to null
            }

            // Streaming markdown: advance frozenOffset across all provably complete boundaries.
            advanceSafeMarkdownBoundaries(text, visibleEnd)
            if (frozenOffset >= visibleEnd) {
                return ImmutableBlockList.Empty to null
            }

            // Check if the unfrozen tail is an open code fence (line-incremental highlighting fast path).
            val openFence = tryRenderOpenCodeFence(text, frozenOffset, visibleEnd)
            if (openFence != null) {
                return ImmutableBlockList.Empty to openFence
            }

            // Render ONLY the small remaining unfrozen tail (typically 1 paragraph or list item).
            val remaining = text.substring(frozenOffset, visibleEnd)
            val tailMd = parseMarkdownBlocks(remaining)
            if (tailMd.isEmpty()) {
                return ImmutableBlockList.Empty to null
            }
            if (tailMd.size == 1) {
                val single = renderMarkdownBlock(
                    block = tailMd[0],
                    messageId = messageId,
                    blockIndex = nextBlockIndex,
                    theme = theme,
                    formatInline = ::formatInlineLocal,
                    highlightCodeFn = ::highlightCodeLocal,
                )
                return ImmutableBlockList.Empty to single
            }
            val prefixRendered = ArrayList<RenderedBlock>(tailMd.size - 1)
            for (i in 0 until tailMd.lastIndex) {
                prefixRendered.add(
                    renderMarkdownBlock(
                        block = tailMd[i],
                        messageId = messageId,
                        blockIndex = nextBlockIndex + i,
                        theme = theme,
                        formatInline = ::formatInlineLocal,
                        highlightCodeFn = ::highlightCodeLocal,
                    ),
                )
            }
            val tailBlock = renderMarkdownBlock(
                block = tailMd.last(),
                messageId = messageId,
                blockIndex = nextBlockIndex + tailMd.lastIndex,
                theme = theme,
                formatInline = ::formatInlineLocal,
                highlightCodeFn = ::highlightCodeLocal,
            )
            return ImmutableBlockList(prefixRendered) to tailBlock
        }
        return ImmutableBlockList.Empty to null
    }

    /**
     * O(Δ) incremental closing delimiter scanner matching [richChatClosingIndex] exactly while
     * safely handling closing delimiters split across consecutive streaming chunks.
     */
    private fun incrementalRichClosingIndex(
        text: String,
        markerOffset: Int,
        payloadStart: Int,
        end: String,
        streaming: Boolean,
    ): Int {
        if (openRichMarkerOffset != markerOffset) {
            openRichMarkerOffset = markerOffset
            openRichScanPos = payloadStart
            openRichQuoted = false
            openRichEscaped = false
        }
        val scanLimit = if (streaming) {
            (text.length - end.length + 1).coerceAtLeast(openRichScanPos)
        } else {
            text.length
        }
        var i = openRichScanPos
        var quoted = openRichQuoted
        var escaped = openRichEscaped
        while (i < scanLimit) {
            val ch = text[i]
            if (escaped) escaped = false
            else if (quoted && ch == '\\') escaped = true
            else if (ch == '"') quoted = !quoted
            else if (quoted && ch == '\n') quoted = false
            else if (!quoted && text.startsWith(end, i)) {
                openRichScanPos = i
                openRichQuoted = quoted
                openRichEscaped = escaped
                return i
            }
            i++
        }
        openRichScanPos = i
        openRichQuoted = quoted
        openRichEscaped = escaped
        return -1
    }

    /**
     * Advances [frozenOffset] across all provably immutable Markdown boundaries inside
     * `text[frozenOffset until visibleEnd]`:
     * - Completed fenced code blocks (closed by a closing ``` line + newline)
     * - Text preceding a newly opened code fence (so the open fence sits cleanly at frozenOffset)
     * - Blank-line (`\n\n`) boundaries outside code fences followed by non-whitespace text
     */
    private fun advanceSafeMarkdownBoundaries(text: String, visibleEnd: Int) {
        var pos = frozenOffset
        var inFence = false
        var lastSafeFreeze = -1

        while (pos < visibleEnd) {
            val nl = text.indexOf('\n', pos).let { if (it < 0 || it >= visibleEnd) -1 else it }
            if (nl < 0) {
                // Incomplete final line without newline — never freeze past this line.
                break
            }
            val lineEnd = if (nl > pos && text[nl - 1] == '\r') nl - 1 else nl
            val nextLineStart = nl + 1
            val trimmedStart = skipIndent(text, pos, lineEnd)
            val isFenceLine = startsWithTripleBacktick(text, trimmedStart, lineEnd)

            if (!inFence) {
                if (isFenceLine) {
                    // Any completed markdown before this opening fence can be frozen immediately.
                    if (pos > frozenOffset) {
                        clearOpenCodeState()
                        freezeMarkdownSegment(text.substring(frozenOffset, pos))
                        frozenOffset = pos
                        lastSafeFreeze = -1
                    }
                    inFence = true
                } else if (trimmedStart >= lineEnd) {
                    // Blank line outside a fence: if non-whitespace content follows, everything up
                    // through this blank line is provably complete.
                    if (hasNonWhitespace(text, nextLineStart, visibleEnd)) {
                        lastSafeFreeze = nextLineStart
                    }
                }
            } else {
                if (isFenceLine && isClosingFenceLine(text, trimmedStart, lineEnd)) {
                    // Closing fence line completed with `\n`: freeze the entire code block!
                    inFence = false
                    clearOpenCodeState()
                    freezeMarkdownSegment(text.substring(frozenOffset, nextLineStart))
                    frozenOffset = nextLineStart
                    lastSafeFreeze = -1
                }
            }
            pos = nextLineStart
        }

        if (!inFence && lastSafeFreeze > frozenOffset) {
            clearOpenCodeState()
            freezeMarkdownSegment(text.substring(frozenOffset, lastSafeFreeze))
            frozenOffset = lastSafeFreeze
        }
    }

    /**
     * If `text[start until visibleEnd]` begins with an open Markdown code fence (```lang\n...),
     * renders it using line-incremental syntax highlighting so appending tokens to a long code
     * block only highlights newly arrived lines (O(Δ) off-main).
     */
    private fun tryRenderOpenCodeFence(text: String, start: Int, visibleEnd: Int): RenderedBlock.Code? {
        val nl = text.indexOf('\n', start).let { if (it < 0 || it >= visibleEnd) -1 else it }
        if (nl < 0) return null
        val lineEnd = if (nl > start && text[nl - 1] == '\r') nl - 1 else nl
        val trimmedStart = skipIndent(text, start, lineEnd)
        if (!startsWithTripleBacktick(text, trimmedStart, lineEnd)) return null

        val lang = text.substring(trimmedStart + 3, lineEnd).trim()
        val bodyStart = nl + 1
        // Verify no closing fence exists inside body (if one existed with trailing EOF, fall back).
        val body = text.substring(bodyStart, visibleEnd)
        if (body.trimEnd().endsWith("```") && hasStandaloneClosingFence(body)) {
            return null
        }

        val hasMultilineConstruct = "/*" in body || "\"\"\"" in body || "'''" in body
        val existingPrefixAnnotated = openCodeHighlightedPrefix
        val highlighted = if (!hasMultilineConstruct &&
            openCodeFenceOffset == start &&
            openCodeLang == lang &&
            body.length >= openCodePrefix.length &&
            body.startsWith(openCodePrefix) &&
            existingPrefixAnnotated != null
        ) {
            val lastNl = body.lastIndexOf('\n')
            var prefixAnnotated = existingPrefixAnnotated
            if (lastNl >= openCodeHighlightedLen) {
                val delta = body.substring(openCodeHighlightedLen, lastNl + 1)
                val deltaHighlighted = highlightCodeLocal(delta)
                prefixAnnotated = buildAnnotatedString {
                    append(prefixAnnotated)
                    append(deltaHighlighted)
                }
                openCodeHighlightedPrefix = prefixAnnotated
                openCodeHighlightedLen = lastNl + 1
            }
            openCodePrefix = body.substring(0, openCodeHighlightedLen)
            val trailing = body.substring(openCodeHighlightedLen)
            if (trailing.isEmpty()) {
                prefixAnnotated
            } else {
                val trailingHighlighted = highlightCodeLocal(trailing)
                buildAnnotatedString {
                    append(prefixAnnotated)
                    append(trailingHighlighted)
                }
            }
        } else {
            val full = highlightCodeLocal(body)
            if (!hasMultilineConstruct) {
                val lastNl = body.lastIndexOf('\n')
                if (lastNl >= 0) {
                    val completedPart = body.substring(0, lastNl + 1)
                    openCodeFenceOffset = start
                    openCodeLang = lang
                    openCodePrefix = completedPart
                    openCodeHighlightedPrefix = highlightCodeLocal(completedPart)
                    openCodeHighlightedLen = completedPart.length
                } else {
                    clearOpenCodeState()
                }
            } else {
                clearOpenCodeState()
            }
            full
        }

        val codeBlock = RenderedBlock.Code(
            key = blockKey(messageId, nextBlockIndex),
            language = lang,
            rawCode = body,
            highlighted = highlighted,
            canPreview = lang.lowercase() in PREVIEWABLE_CODE_LANGS,
            blockIndex = nextBlockIndex,
        )
        if (!hasSaveableScript && isSaveableCodeBlock(codeBlock)) {
            hasSaveableScript = true
        }
        return codeBlock
    }

    private companion object {
        val MAX_RICH_MARKER_LEN = richChatMarkers.maxOf { it.length }

        fun skipIndent(text: String, start: Int, end: Int): Int {
            var i = start
            while (i < end && (text[i] == ' ' || text[i] == '\t')) i++
            return i
        }

        fun startsWithTripleBacktick(text: String, start: Int, end: Int): Boolean =
            end - start >= 3 && text[start] == '`' && text[start + 1] == '`' && text[start + 2] == '`'

        fun isClosingFenceLine(text: String, start: Int, end: Int): Boolean {
            var i = start
            while (i < end && text[i] == '`') i++
            if (i - start < 3) return false
            while (i < end) {
                if (text[i] != ' ' && text[i] != '\t') return false
                i++
            }
            return true
        }

        fun hasNonWhitespace(text: String, start: Int, end: Int): Boolean {
            for (i in start until end) {
                if (!text[i].isWhitespace()) return true
            }
            return false
        }

        fun hasStandaloneClosingFence(body: String): Boolean {
            var pos = 0
            while (pos < body.length) {
                val nl = body.indexOf('\n', pos)
                val lineEnd = if (nl < 0) body.length else if (nl > pos && body[nl - 1] == '\r') nl - 1 else nl
                val trimmed = skipIndent(body, pos, lineEnd)
                if (isClosingFenceLine(body, trimmed, lineEnd)) return true
                if (nl < 0) break
                pos = nl + 1
            }
            return false
        }
    }
}
