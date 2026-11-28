package dev.kira.ui.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.components.KiraEmptyState
import dev.kira.ui.designsystem.components.KiraSectionHeader
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.theme.Kira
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

/** Bilingual EN/AR FTS5 conversation search screen with role & attachment filters (T-R1-UI-05, AT-CHAT-05). */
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
    Column(
        modifier = modifier.fillMaxSize().padding(KiraSpacing.l).testTag("search.root"),
        verticalArrangement = Arrangement.spacedBy(KiraSpacing.m),
    ) {
        KiraSectionHeader(strings.tabSearch)
        KiraTextField(
            value = state.query,
            onValueChange = onQueryChange,
            placeholder = strings.searchPlaceholder,
            singleLine = true,
            modifier = Modifier.testTag("search.input"),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(KiraSpacing.s)) {
            KiraChip("All", state.roleFilter == null, { onRoleFilterChange(null) })
            KiraChip("User", state.roleFilter == "user", { onRoleFilterChange("user") })
            KiraChip("Assistant", state.roleFilter == "assistant", { onRoleFilterChange("assistant") })
            KiraChip("Attachments", state.hasAttachmentOnly, onToggleAttachmentOnly)
        }
        if (state.hits.isEmpty()) {
            KiraEmptyState(title = strings.tabSearch, subtitle = strings.noResults, modifier = Modifier.testTag("search.empty"))
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f).testTag("search.results"),
                verticalArrangement = Arrangement.spacedBy(KiraSpacing.s),
            ) {
                items(state.hits, key = { it.messageId }) { hit ->
                    KiraCard(
                        onClick = { onOpenHit(hit.chatId, hit.messageId) },
                        modifier = Modifier.testTag("search.hit.${hit.messageId}"),
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(KiraSpacing.s)) {
                            Text(hit.chatTitle, style = Kira.typography.label, color = Kira.colors.onSurface)
                            KiraStatusPill(hit.roleLabel)
                        }
                        Text(hit.snippet, style = Kira.typography.body, color = Kira.colors.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
