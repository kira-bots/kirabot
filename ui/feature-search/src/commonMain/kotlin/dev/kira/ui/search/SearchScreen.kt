package dev.kira.ui.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraEmptyState
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraListRow
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.components.LocalKiraOverlayInsets
import dev.kira.ui.designsystem.components.kiraActionSemantics
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.all
import dev.kira.ui.designsystem.resources.chat_role_kira
import dev.kira.ui.designsystem.resources.chat_role_you
import dev.kira.ui.designsystem.resources.clear
import dev.kira.ui.designsystem.resources.conversation
import dev.kira.ui.designsystem.resources.find_past_messages_and_attachments_in
import dev.kira.ui.designsystem.resources.search_your_history
import dev.kira.ui.designsystem.resources.try_another_keyword_or_clear_the
import dev.kira.ui.designsystem.resources.with_files
import dev.kira.ui.kit.theme.KiraSpacing
import org.jetbrains.compose.resources.stringResource

@Immutable
data class SearchHitUi(
    val messageId: String,
    val chatId: String,
    val chatTitle: String,
    /** A stored message role or a display label supplied by the caller. */
    val roleLabel: String,
    val snippet: String,
)

@Immutable
data class SearchScreenState(
    val query: String = "",
    val roleFilter: String? = null,
    val hasAttachmentOnly: Boolean = false,
    val hits: List<SearchHitUi> = emptyList(),
)

private val SEARCH_SNIPPET_STRUCTURED_REGEX = Regex("""\[\[kira-(?:schedule|handoff)\|[^\]]+]]\s*""")
private val SEARCH_SNIPPET_CITATION_REGEX = Regex("""\s*\[(?:m|mem|doc):[^\]]+]""")
private val SEARCH_SNIPPET_LINK_REGEX = Regex("""\[([^\]]+)]\([^)]+\)""")
private val SEARCH_SNIPPET_FENCE_REGEX = Regex("""```[A-Za-z0-9_-]*""")
private val SEARCH_SNIPPET_MD_REGEX = Regex("""(^|\s)#{1,6}\s+|(\*\*|__|~~|[`>*_]+|\|)""")
private val SEARCH_SNIPPET_WS_REGEX = Regex("""\s+""")

private fun cleanSearchSnippetText(raw: String): String = raw
    .replace(SEARCH_SNIPPET_STRUCTURED_REGEX, "")
    .replace(SEARCH_SNIPPET_CITATION_REGEX, "")
    .replace(SEARCH_SNIPPET_LINK_REGEX, "$1")
    .replace(SEARCH_SNIPPET_FENCE_REGEX, " ")
    .replace(SEARCH_SNIPPET_MD_REGEX, " ")
    .replace(SEARCH_SNIPPET_WS_REGEX, " ")
    .trim()

/** Clean bilingual EN/AR offline conversation search screen (T-R1-UI-05). */
@Composable
fun SearchScreen(
    state: SearchScreenState,
    onQueryChange: (String) -> Unit,
    onRoleFilterChange: (String?) -> Unit,
    onToggleAttachmentOnly: () -> Unit,
    onOpenHit: (chatId: String, messageId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalKiraStrings.current
    val userRoleLabel = stringResource(Res.string.chat_role_you)
    val assistantRoleLabel = stringResource(Res.string.chat_role_kira)
    val overlay = LocalKiraOverlayInsets.current
    Box(
        modifier = modifier.fillMaxSize().testTag("search.root"),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            modifier = Modifier.widthIn(max = 760.dp).fillMaxSize()
                .then(if (state.hits.isNotEmpty()) Modifier.testTag("search.results") else Modifier),
            contentPadding = PaddingValues(
                start = KiraSpacing.l,
                end = KiraSpacing.l,
                top = overlay.calculateTopPadding() + KiraSpacing.m,
                bottom = overlay.calculateBottomPadding() + KiraSpacing.l,
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "search.query", contentType = "search-input") {
                KiraTextField(
                    value = state.query,
                    onValueChange = onQueryChange,
                    placeholder = strings.searchPlaceholder,
                    leadingIcon = KiraIconKind.SEARCH,
                    singleLine = true,
                    trailingAction = if (state.query.isNotEmpty()) {
                        {
                            KiraCircleIconButton(
                                icon = KiraIconKind.CLOSE,
                                contentDescriptionText = stringResource(Res.string.clear),
                                onClick = { onQueryChange("") },
                                sizeDp = 28,
                                modifier = Modifier.testTag("search.clear"),
                            )
                        }
                    } else {
                        null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    inputModifier = Modifier.testTag("search.input"),
                )
            }
            item(key = "search.filters", contentType = "search-filters") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item(key = "filter.all", contentType = "filter-chip") {
                        KiraChip(stringResource(Res.string.all), state.roleFilter == null, { onRoleFilterChange(null) })
                    }
                    item(key = "filter.user", contentType = "filter-chip") {
                        KiraChip(userRoleLabel, state.roleFilter == "user", { onRoleFilterChange("user") })
                    }
                    item(key = "filter.assistant", contentType = "filter-chip") {
                        KiraChip(assistantRoleLabel, state.roleFilter == "assistant", { onRoleFilterChange("assistant") })
                    }
                    item(key = "filter.files", contentType = "filter-chip") {
                        KiraChip(stringResource(Res.string.with_files), state.hasAttachmentOnly, onToggleAttachmentOnly, icon = KiraIconKind.ATTACH)
                    }
                }
            }
            if (state.hits.isEmpty()) {
                item(key = "search.empty", contentType = "search-empty") {
                    KiraEmptyState(
                        title = if (state.query.isBlank()) {
                            stringResource(Res.string.search_your_history)
                        } else {
                            strings.noResults
                        },
                        subtitle = if (state.query.isBlank()) {
                            stringResource(Res.string.find_past_messages_and_attachments_in)
                        } else {
                            stringResource(Res.string.try_another_keyword_or_clear_the)
                        },
                        icon = KiraIconKind.SEARCH,
                        modifier = Modifier.testTag("search.empty"),
                    )
                }
            } else {
                itemsIndexed(
                    items = state.hits,
                    key = { idx, hit -> "${hit.messageId}:$idx" },
                    contentType = { _, _ -> "search-hit" },
                ) { idx, hit ->
                    val title = hit.chatTitle.ifBlank { stringResource(Res.string.conversation) }
                    val snippet = remember(hit.snippet) { cleanSearchSnippetText(hit.snippet) }
                    val author = when (hit.roleLabel) {
                        "user" -> userRoleLabel
                        "assistant" -> assistantRoleLabel
                        else -> hit.roleLabel
                    }
                    val name = listOf(title, snippet, author).filter { it.isNotBlank() }.joinToString(" · ")
                    val openHit = { onOpenHit(hit.chatId, hit.messageId) }
                    KiraListRow(
                        title = title,
                        subtitle = snippet,
                        leadingIcon = KiraIconKind.CHAT,
                        trailingText = author,
                        showChevron = true,
                        onClick = openHit,
                        modifier = Modifier.testTag("search.hit.${hit.messageId}")
                            .kiraActionSemantics(name, Role.Button, onClick = openHit),
                        titleMaxLines = 1,
                        subtitleMaxLines = 2,
                    )
                    if (idx < state.hits.lastIndex) {
                        KiraDivider()
                    }
                }
            }
        }
    }
}
