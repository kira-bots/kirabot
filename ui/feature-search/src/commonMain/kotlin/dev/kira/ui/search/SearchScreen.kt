package dev.kira.ui.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraEmptyState
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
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

/** Bilingual EN/AR FTS5 search screen with capsule search bar & circular action button (T-R1-UI-05). */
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
                .widthIn(max = 820.dp)
                .padding(horizontal = KiraSpacing.l, vertical = KiraSpacing.m),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            KiraSectionHeader(
                strings.tabSearch,
                subtitle = "Instant offline FTS5 search with Arabic normalization",
                icon = KiraIconKind.SEARCH,
            )
            // Floating capsule search input + circular search button (Image 6)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                KiraTextField(
                    value = state.query,
                    onValueChange = onQueryChange,
                    placeholder = strings.searchPlaceholder,
                    leadingIcon = KiraIconKind.SEARCH,
                    singleLine = true,
                    modifier = Modifier.weight(1f).testTag("search.input"),
                )
                KiraCircleIconButton(
                    icon = KiraIconKind.SEARCH,
                    contentDescriptionText = strings.tabSearch,
                    onClick = { onQueryChange(state.query) },
                    filledPrimary = true,
                    sizeDp = 46,
                )
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(KiraSpacing.s)) {
                item { KiraChip("All", state.roleFilter == null, { onRoleFilterChange(null) }) }
                item { KiraChip("User", state.roleFilter == "user", { onRoleFilterChange("user") }) }
                item { KiraChip("Assistant", state.roleFilter == "assistant", { onRoleFilterChange("assistant") }) }
                item { KiraChip("Attachments", state.hasAttachmentOnly, onToggleAttachmentOnly, icon = KiraIconKind.ATTACH) }
            }
            if (state.hits.isEmpty()) {
                KiraEmptyState(
                    title = strings.tabSearch,
                    subtitle = strings.noResults,
                    icon = KiraIconKind.SEARCH,
                    modifier = Modifier.testTag("search.empty"),
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f).testTag("search.results"),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(state.hits, key = { it.messageId }) { hit ->
                        KiraCard(
                            onClick = { onOpenHit(hit.chatId, hit.messageId) },
                            modifier = Modifier.testTag("search.hit.${hit.messageId}"),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(hit.chatTitle, style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold), color = Kira.colors.onSurface)
                                KiraStatusPill(hit.roleLabel, tone = KiraPillTone.ACCENT)
                            }
                            Text(hit.snippet, style = Kira.typography.body, color = Kira.colors.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}
