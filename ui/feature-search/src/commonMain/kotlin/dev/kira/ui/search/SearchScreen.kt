package dev.kira.ui.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraEmptyState
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraListRow
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.theme.KiraSpacing

@Immutable
data class SearchHitUi(
    val messageId: String,
    val chatId: String,
    val chatTitle: String,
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
    Box(
        modifier = modifier.fillMaxSize().testTag("search.root"),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .padding(horizontal = KiraSpacing.l, vertical = KiraSpacing.m),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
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
                            contentDescriptionText = "Clear",
                            onClick = { onQueryChange("") },
                            sizeDp = 28,
                            modifier = Modifier.testTag("search.clear"),
                        )
                    }
                } else {
                    null
                },
                modifier = Modifier.fillMaxWidth().testTag("search.input"),
            )

            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { KiraChip("All", state.roleFilter == null, { onRoleFilterChange(null) }) }
                item { KiraChip("You", state.roleFilter == "user", { onRoleFilterChange("user") }) }
                item { KiraChip("Kira", state.roleFilter == "assistant", { onRoleFilterChange("assistant") }) }
                item { KiraChip("With files", state.hasAttachmentOnly, onToggleAttachmentOnly, icon = KiraIconKind.ATTACH) }
            }

            if (state.hits.isEmpty()) {
                KiraEmptyState(
                    title = if (state.query.isBlank()) "Search your history" else strings.noResults,
                    subtitle = if (state.query.isBlank()) {
                        "Find past messages and attachments in English or Arabic — runs privately on your device."
                    } else {
                        "Try another keyword or clear the active filter."
                    },
                    icon = KiraIconKind.SEARCH,
                    modifier = Modifier.testTag("search.empty"),
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f).testTag("search.results"),
                ) {
                    itemsIndexed(state.hits, key = { _, hit -> hit.messageId }) { idx, hit ->
                        KiraListRow(
                            title = hit.chatTitle.ifBlank { "Conversation" },
                            subtitle = hit.snippet,
                            leadingIcon = KiraIconKind.CHAT,
                            trailingText = hit.roleLabel,
                            showChevron = true,
                            onClick = { onOpenHit(hit.chatId, hit.messageId) },
                            modifier = Modifier.testTag("search.hit.${hit.messageId}"),
                        )
                        if (idx < state.hits.lastIndex) {
                            KiraDivider()
                        }
                    }
                }
            }
        }
    }
}
