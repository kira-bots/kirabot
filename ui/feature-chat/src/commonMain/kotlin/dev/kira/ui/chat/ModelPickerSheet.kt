@file:OptIn(ExperimentalLayoutApi::class)

package dev.kira.ui.chat

import dev.kira.ui.designsystem.components.KiraLayers
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraSegmentedControl
import dev.kira.ui.designsystem.components.KiraSheet
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.components.KiraVectorIcon
import dev.kira.ui.designsystem.components.kiraActionSemantics
import dev.kira.ui.designsystem.components.kiraClickable
import dev.kira.ui.designsystem.components.KiraSelectionSurface
import dev.kira.ui.designsystem.components.selectionColors
import dev.kira.ui.designsystem.resources.chat_picker_account_error
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.chat_close_picker
import dev.kira.ui.designsystem.resources.picker_auto
import dev.kira.ui.designsystem.resources.picker_auto_hint
import dev.kira.ui.designsystem.resources.picker_auto_none
import dev.kira.ui.designsystem.resources.picker_auto_uses
import dev.kira.ui.designsystem.resources.picker_badge_audio
import dev.kira.ui.designsystem.resources.picker_badge_image
import dev.kira.ui.designsystem.resources.picker_badge_reasoning
import dev.kira.ui.designsystem.resources.picker_badge_tools
import dev.kira.ui.designsystem.resources.picker_badge_vision
import dev.kira.ui.designsystem.resources.picker_cant_use
import dev.kira.ui.designsystem.resources.picker_chip_auto
import dev.kira.ui.designsystem.resources.picker_chip_description
import dev.kira.ui.designsystem.resources.picker_chip_unavailable
import dev.kira.ui.designsystem.resources.picker_clear_search
import dev.kira.ui.designsystem.resources.picker_compatible_section
import dev.kira.ui.designsystem.resources.picker_configure
import dev.kira.ui.designsystem.resources.picker_connect_more_providers
import dev.kira.ui.designsystem.resources.picker_context_k
import dev.kira.ui.designsystem.resources.picker_context_m
import dev.kira.ui.designsystem.resources.picker_discovery_auth
import dev.kira.ui.designsystem.resources.picker_discovery_network
import dev.kira.ui.designsystem.resources.picker_discovery_other
import dev.kira.ui.designsystem.resources.picker_discovery_policy
import dev.kira.ui.designsystem.resources.picker_discovery_rate_limit
import dev.kira.ui.designsystem.resources.picker_empty
import dev.kira.ui.designsystem.resources.picker_filter_audio
import dev.kira.ui.designsystem.resources.picker_filter_long_context
import dev.kira.ui.designsystem.resources.picker_filter_ready
import dev.kira.ui.designsystem.resources.picker_filter_reasoning
import dev.kira.ui.designsystem.resources.picker_filter_tools
import dev.kira.ui.designsystem.resources.picker_filter_vision
import dev.kira.ui.designsystem.resources.picker_manual_hint
import dev.kira.ui.designsystem.resources.picker_manual_problem
import dev.kira.ui.designsystem.resources.picker_no_model
import dev.kira.ui.designsystem.resources.picker_none_configured
import dev.kira.ui.designsystem.resources.picker_not_set_up
import dev.kira.ui.designsystem.resources.picker_price
import dev.kira.ui.designsystem.resources.picker_prices_from
import dev.kira.ui.designsystem.resources.picker_prices_stale
import dev.kira.ui.designsystem.resources.picker_reason_account_off
import dev.kira.ui.designsystem.resources.picker_reason_budget
import dev.kira.ui.designsystem.resources.picker_reason_cheapest
import dev.kira.ui.designsystem.resources.picker_reason_first_available
import dev.kira.ui.designsystem.resources.picker_reason_key_missing
import dev.kira.ui.designsystem.resources.picker_reason_main_role
import dev.kira.ui.designsystem.resources.picker_reason_other
import dev.kira.ui.designsystem.resources.picker_reason_provider_not_set_up
import dev.kira.ui.designsystem.resources.picker_reason_removed
import dev.kira.ui.designsystem.resources.picker_reason_route_off
import dev.kira.ui.designsystem.resources.picker_reason_space_default
import dev.kira.ui.designsystem.resources.picker_refresh
import dev.kira.ui.designsystem.resources.picker_refreshing
import dev.kira.ui.designsystem.resources.picker_removed_model
import dev.kira.ui.designsystem.resources.picker_role_fast
import dev.kira.ui.designsystem.resources.picker_role_main
import dev.kira.ui.designsystem.resources.picker_search
import dev.kira.ui.designsystem.resources.picker_status_account_off
import dev.kira.ui.designsystem.resources.picker_status_add
import dev.kira.ui.designsystem.resources.picker_status_budget
import dev.kira.ui.designsystem.resources.picker_status_deprecated
import dev.kira.ui.designsystem.resources.picker_status_key_missing
import dev.kira.ui.designsystem.resources.picker_status_route_off
import dev.kira.ui.designsystem.resources.picker_status_set_up
import dev.kira.ui.designsystem.resources.picker_title
import dev.kira.ui.designsystem.resources.settings_thinking_effort
import dev.kira.ui.designsystem.resources.thinking_high
import dev.kira.ui.designsystem.resources.thinking_low
import dev.kira.ui.designsystem.resources.thinking_max
import dev.kira.ui.designsystem.resources.thinking_medium
import dev.kira.ui.designsystem.resources.thinking_minimal
import dev.kira.ui.designsystem.resources.thinking_none
import dev.kira.ui.designsystem.resources.thinking_xhigh
import dev.kira.ui.kit.theme.Kira
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** Why a model row can't be used as is. */
enum class ModelStatusUi { DEPRECATED, ADD, SET_UP, ACCOUNT_OFF, ROUTE_OFF, KEY_MISSING, BUDGET_REACHED }

enum class ModelBadgeUi { VISION, TOOLS, REASONING, AUDIO, IMAGE }

enum class ModelRoleUi { MAIN, FAST }

/** Why Auto chose its route (architecture §7.4 order). */
enum class AutoReasonUi { SPACE_DEFAULT, MAIN_ROLE, FIRST_AVAILABLE, CHEAPEST }

/** Why a manual model can't answer. */
enum class UnavailableReasonUi { REMOVED, ACCOUNT_OFF, ROUTE_OFF, KEY_MISSING, BUDGET_REACHED, PROVIDER_NOT_SET_UP, OTHER }

enum class DiscoveryErrorUi { AUTH, NETWORK, RATE_LIMIT, POLICY, OTHER }

/** Picker filters; [READY] keeps only models that can answer now. */
enum class ModelFilterId { VISION, TOOLS, REASONING, AUDIO, LONG_CONTEXT, READY }

@Immutable
data class ModelProblemUi(val modelName: String?, val reason: UnavailableReasonUi)

/** Catalog price per million tokens, in micro-dollars, with a 1–3 tier. */
@Immutable
data class ModelPriceUi(val tier: Int, val inputMicrosPerMillion: Long, val outputMicrosPerMillion: Long)

/** One model row. Names and IDs are data; every word around them comes from the string resources. */
@Immutable
data class ModelOptionUi(
    val key: String,
    val title: String,
    val modelId: String,
    val accountLabel: String?,
    val role: ModelRoleUi? = null,
    val selected: Boolean = false,
    val status: ModelStatusUi? = null,
    val selectable: Boolean = true,
    val badges: List<ModelBadgeUi> = emptyList(),
    val contextTokens: Int? = null,
    val price: ModelPriceUi? = null,
    /** When multiple API keys serve the same canonical model, compact `(label, pickerKey)` switchers e.g. `#1`, `#2`. */
    val alternateKeys: List<Pair<String, String>> = emptyList(),
)

/** A provider family section. [providerName] is the brand name; null means the OpenAI-compatible & local section. */
@Immutable
data class ModelSectionUi(
    val id: String,
    val providerName: String?,
    val configured: Boolean,
    val accountsLabel: String? = null,
    val error: DiscoveryErrorUi? = null,
    val models: List<ModelOptionUi> = emptyList(),
    val accountErrors: List<ModelAccountErrorUi> = emptyList(),
)

@Immutable
data class ModelAccountErrorUi(val accountLabel: String, val error: DiscoveryErrorUi)

@Immutable
data class ModelFilterUi(val id: ModelFilterId, val selected: Boolean)

/** Everything the chat shows about model choice: the header chip and, when open, the picker sheet. */
@Immutable
data class ModelPickerUi(
    val auto: Boolean = true,
    /** The model Auto would use now ("OpenAI · GPT-4.1"), or null when none can answer. */
    val autoModel: String? = null,
    /** Just the model name of [autoModel], for the chip. */
    val autoModelName: String? = null,
    val autoReason: AutoReasonUi? = null,
    /** The chat's manual model name, when [auto] is false. */
    val manualModel: String? = null,
    /** Set when the chat's manual model can't answer; the chip turns into a warning. */
    val problem: ModelProblemUi? = null,
    val open: Boolean = false,
    val query: String = "",
    val filters: List<ModelFilterUi> = emptyList(),
    val sections: List<ModelSectionUi> = emptyList(),
    val refreshing: Boolean = false,
    /** A model the user tried to pick that can't be used. */
    val notice: ModelProblemUi? = null,
    val catalogDate: String? = null,
    val pricesStale: Boolean = false,
    /** Selected chat thinking/reasoning effort (`none`, `minimal`, `low`, `medium`, `high`, `xhigh`, `max`). */
    val thinkingEffort: String = "low",
    /** Exact thinking effort levels supported by the currently active model; empty hides the selector. */
    val supportedThinkingEfforts: List<String> = emptyList(),
)

/** Callbacks for [ModelPickerSheet]; the app controller implements them. */
@Stable
interface ModelPickerActions {
    fun open()
    fun dismiss()
    fun chooseAuto()
    fun choose(key: String)
    fun search(query: String)
    fun toggleFilter(id: ModelFilterId)
    fun refresh()
    fun configure(sectionId: String)
    fun selectThinkingEffort(effort: String) = Unit

    companion object {
        val None: ModelPickerActions = object : ModelPickerActions {
            override fun open() = Unit
            override fun dismiss() = Unit
            override fun chooseAuto() = Unit
            override fun choose(key: String) = Unit
            override fun search(query: String) = Unit
            override fun toggleFilter(id: ModelFilterId) = Unit
            override fun refresh() = Unit
            override fun configure(sectionId: String) = Unit
        }
    }
}

@Composable
private fun ModelPickerUi.chipLabel(): String = when {
    auto -> stringResource(Res.string.picker_chip_auto, autoModelName ?: stringResource(Res.string.picker_no_model))
    problem != null -> stringResource(Res.string.picker_chip_unavailable, manualModel ?: stringResource(Res.string.picker_removed_model))
    else -> manualModel ?: stringResource(Res.string.picker_removed_model)
}

@Composable
private fun reasonText(reason: UnavailableReasonUi): String = stringResource(
    when (reason) {
        UnavailableReasonUi.REMOVED -> Res.string.picker_reason_removed
        UnavailableReasonUi.ACCOUNT_OFF -> Res.string.picker_reason_account_off
        UnavailableReasonUi.ROUTE_OFF -> Res.string.picker_reason_route_off
        UnavailableReasonUi.KEY_MISSING -> Res.string.picker_reason_key_missing
        UnavailableReasonUi.BUDGET_REACHED -> Res.string.picker_reason_budget
        UnavailableReasonUi.PROVIDER_NOT_SET_UP -> Res.string.picker_reason_provider_not_set_up
        UnavailableReasonUi.OTHER -> Res.string.picker_reason_other
    },
)

@Composable
private fun autoSummary(picker: ModelPickerUi): String {
    val model = picker.autoModel ?: return stringResource(Res.string.picker_auto_none)
    val why = stringResource(
        when (picker.autoReason ?: AutoReasonUi.FIRST_AVAILABLE) {
            AutoReasonUi.SPACE_DEFAULT -> Res.string.picker_reason_space_default
            AutoReasonUi.MAIN_ROLE -> Res.string.picker_reason_main_role
            AutoReasonUi.FIRST_AVAILABLE -> Res.string.picker_reason_first_available
            AutoReasonUi.CHEAPEST -> Res.string.picker_reason_cheapest
        },
    )
    return stringResource(Res.string.picker_auto_uses, model, why)
}

private fun filterLabel(id: ModelFilterId): StringResource = when (id) {
    ModelFilterId.VISION -> Res.string.picker_filter_vision
    ModelFilterId.TOOLS -> Res.string.picker_filter_tools
    ModelFilterId.REASONING -> Res.string.picker_filter_reasoning
    ModelFilterId.AUDIO -> Res.string.picker_filter_audio
    ModelFilterId.LONG_CONTEXT -> Res.string.picker_filter_long_context
    ModelFilterId.READY -> Res.string.picker_filter_ready
}

private fun badgeLabel(badge: ModelBadgeUi): StringResource = when (badge) {
    ModelBadgeUi.VISION -> Res.string.picker_badge_vision
    ModelBadgeUi.TOOLS -> Res.string.picker_badge_tools
    ModelBadgeUi.REASONING -> Res.string.picker_badge_reasoning
    ModelBadgeUi.AUDIO -> Res.string.picker_badge_audio
    ModelBadgeUi.IMAGE -> Res.string.picker_badge_image
}

private fun statusLabel(status: ModelStatusUi): Pair<StringResource, KiraPillTone> = when (status) {
    ModelStatusUi.DEPRECATED -> Res.string.picker_status_deprecated to KiraPillTone.WARNING
    ModelStatusUi.ADD -> Res.string.picker_status_add to KiraPillTone.NEUTRAL
    ModelStatusUi.SET_UP -> Res.string.picker_status_set_up to KiraPillTone.WARNING
    ModelStatusUi.ACCOUNT_OFF -> Res.string.picker_status_account_off to KiraPillTone.DANGER
    ModelStatusUi.ROUTE_OFF -> Res.string.picker_status_route_off to KiraPillTone.DANGER
    ModelStatusUi.KEY_MISSING -> Res.string.picker_status_key_missing to KiraPillTone.DANGER
    ModelStatusUi.BUDGET_REACHED -> Res.string.picker_status_budget to KiraPillTone.DANGER
}

private fun discoveryLabel(error: DiscoveryErrorUi): StringResource = when (error) {
    DiscoveryErrorUi.AUTH -> Res.string.picker_discovery_auth
    DiscoveryErrorUi.NETWORK -> Res.string.picker_discovery_network
    DiscoveryErrorUi.RATE_LIMIT -> Res.string.picker_discovery_rate_limit
    DiscoveryErrorUi.POLICY -> Res.string.picker_discovery_policy
    DiscoveryErrorUi.OTHER -> Res.string.picker_discovery_other
}

private fun usd(micros: Long): String {
    val cents = (micros + 5_000) / 10_000
    return "$" + (cents / 100) + "." + (cents % 100).toString().padStart(2, '0')
}

/** The header chip that shows the current model and opens the picker. */
@Composable
fun ModelChip(picker: ModelPickerUi, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val warn = picker.problem != null
    val shape = RoundedCornerShape(999.dp)
    val label = picker.chipLabel()
    Row(
        modifier = modifier
            .testTag("chat.model")
            .kiraActionSemantics(stringResource(Res.string.picker_chip_description, label), Role.Button, onClick = onClick)
            .kiraClickable(
                shape = shape,
                role = Role.Button,
                onClick = onClick,
            )
            .heightIn(min = 26.dp)
            .background(if (warn) Kira.colors.warning.copy(alpha = 0.14f) else KiraLayers.raised, shape)
            .then(
                when {
                    warn -> Modifier.border(0.75.dp, Kira.colors.warning.copy(alpha = 0.6f), shape)
                    !Kira.colors.isDark -> Modifier.border(1.dp, Kira.colors.outline.copy(alpha = 0.25f), shape)
                    else -> Modifier
                },
            )
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        KiraVectorIcon(kind = KiraIconKind.SPARKLES, tint = if (warn) Kira.colors.warning else Kira.colors.accent, size = 13.dp)
        Text(
            text = label,
            maxLines = 3, overflow = TextOverflow.Ellipsis,
            style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
            color = Kira.colors.onSurface,
            modifier = Modifier.weight(1f, fill = false).testTag("chat.route").clearAndSetSemantics {},
        )
        KiraVectorIcon(kind = KiraIconKind.CHEVRON_DOWN, tint = Kira.colors.onSurfaceVariant, size = 11.dp)
    }
}

/** The in-chat model picker: Auto or one model, grouped by provider, searchable and filterable. */
@Composable
fun ModelPickerSheet(picker: ModelPickerUi, actions: ModelPickerActions) {
    KiraSelectionSurface { PickerContent(picker, actions) }
}

@Composable
private fun PickerContent(picker: ModelPickerUi, actions: ModelPickerActions) {
    // Feed new text back to the IME immediately. The filtered results arrive through the controller.
    var searchText by remember { mutableStateOf(picker.query) }
    val palette = selectionColors()
    KiraSheet(onDismiss = actions::dismiss, modifier = Modifier.testTag("picker.sheet"), preferHalfHeight = false) { close ->
        BoxWithConstraints(modifier = Modifier.fillMaxWidth().imePadding()) {
            // With the keyboard up in landscape, only Search stays pinned. Every other row can scroll.
            val collapseTitle = maxHeight < 270.dp
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!collapseTitle) PickerHeading(picker, actions::refresh, close)
                KiraTextField(
                    value = searchText,
                    onValueChange = {
                        searchText = it
                        actions.search(it)
                    },
                    placeholder = stringResource(Res.string.picker_search),
                    leadingIcon = KiraIconKind.SEARCH,
                    trailingAction = if (searchText.isNotEmpty()) {
                        {
                            KiraCircleIconButton(
                                icon = KiraIconKind.CLOSE,
                                contentDescriptionText = stringResource(Res.string.picker_clear_search),
                                onClick = {
                                    searchText = ""
                                    actions.search("")
                                },
                                sizeDp = 26,
                                compact = true,
                            )
                        }
                    } else {
                        null
                    },
                    singleLine = true,
                    inputModifier = Modifier.testTag("picker.search"),
                    // Model IDs are typed as they are: no auto-capitalization or auto-correct.
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Search,
                    ),
                )
                val listState = rememberLazyListState()
                var shownSelection by remember { mutableStateOf(picker.auto) }
                var criteria by remember { mutableStateOf(picker.query to picker.filters) }
                LaunchedEffect(picker.sections, picker.query, picker.filters) {
                    val currentCriteria = picker.query to picker.filters
                    if (criteria != currentCriteria) {
                        criteria = currentCriteria
                        shownSelection = true
                        listState.scrollToItem(0)
                    } else if (!shownSelection) {
                        selectedModelIndex(picker.sections.filter { it.configured })?.let {
                            if (it > 2) listState.scrollToItem(it + 1)
                            shownSelection = true
                        }
                    }
                }
                val configuredSections = remember(picker.sections) { picker.sections.filter { it.configured } }
                val unconfiguredSections = remember(picker.sections) { picker.sections.filterNot { it.configured } }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 680.dp).testTag("picker.list"),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item(key = "model-options", contentType = "model-options") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (collapseTitle) PickerHeading(picker, actions::refresh, close)
                            // Hero Auto card — crisp, scannable primary option at the top of the sheet.
                            AutoSelectionCard(
                                picker = picker,
                                onClick = actions::chooseAuto,
                            )
                            // Compact model-aware Thinking Effort selector (only shown when the active model supports it).
                            if (picker.supportedThinkingEfforts.isNotEmpty()) {
                                ThinkingEffortCard(
                                    effort = picker.thinkingEffort,
                                    supportedEfforts = picker.supportedThinkingEfforts,
                                    onSelect = actions::selectThinkingEffort,
                                )
                            }
                            picker.problem?.let { problem ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(Kira.colors.warning.copy(alpha = 0.12f))
                                        .border(1.dp, Kira.colors.warning.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = stringResource(
                                            Res.string.picker_manual_problem,
                                            problem.modelName ?: stringResource(Res.string.picker_removed_model),
                                            reasonText(problem.reason),
                                        ),
                                        style = Kira.typography.caption,
                                        color = Kira.colors.warning,
                                        modifier = Modifier.testTag("picker.problem"),
                                    )
                                }
                            }
                            picker.notice?.let { notice ->
                                Text(
                                    text = stringResource(Res.string.picker_cant_use, notice.modelName.orEmpty(), reasonText(notice.reason)),
                                    style = Kira.typography.caption,
                                    color = palette.muted,
                                    modifier = Modifier.padding(horizontal = 4.dp).testTag("picker.notice"),
                                )
                            }
                            if (picker.filters.isNotEmpty()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState())
                                        .padding(end = 12.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    picker.filters.forEach { filter ->
                                        KiraChip(
                                            label = stringResource(filterLabel(filter.id)),
                                            selected = filter.selected,
                                            onClick = { actions.toggleFilter(filter.id) },
                                            modifier = Modifier.testTag("picker.filter.${filter.id.name.lowercase()}"),
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (configuredSections.isEmpty() && unconfiguredSections.isEmpty()) {
                        // A search or filter matched no provider and no model.
                        item(key = "no-match", contentType = "empty") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(palette.card)
                                    .padding(horizontal = 14.dp, vertical = 18.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = stringResource(Res.string.picker_empty),
                                    style = Kira.typography.body,
                                    color = palette.muted,
                                    modifier = Modifier.testTag("picker.empty"),
                                )
                            }
                        }
                    }
                    configuredSections.forEach { section ->
                        item(key = "section:${section.id}", contentType = "section-header") {
                            SectionHeader(section, onConfigure = { actions.configure(section.id) })
                        }
                        if (section.models.isEmpty()) {
                            item(key = "empty:${section.id}", contentType = "section-empty") {
                                Text(
                                    text = stringResource(Res.string.picker_empty),
                                    style = Kira.typography.caption,
                                    color = palette.muted,
                                    modifier = Modifier.padding(start = 6.dp, bottom = 6.dp),
                                )
                            }
                        }
                        items(
                            items = section.models,
                            key = { "model:${it.key}" },
                            contentType = { "model-row" },
                        ) { model ->
                            ModelRow(model, onChooseKey = actions::choose, onClick = { actions.choose(model.key) })
                        }
                    }
                    if (unconfiguredSections.isNotEmpty()) {
                        item(key = "unconfigured-providers-heading", contentType = "unconfigured-heading") {
                            Text(
                                text = stringResource(Res.string.picker_connect_more_providers),
                                style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.muted,
                                modifier = Modifier.padding(top = 12.dp, start = 4.dp, bottom = 2.dp),
                            )
                        }
                        unconfiguredSections.forEach { section ->
                            item(key = "section:${section.id}", contentType = "unconfigured-section") {
                                SectionHeader(section, onConfigure = { actions.configure(section.id) })
                            }
                        }
                    }
                    item(key = "price-note", contentType = "price-note") {
                        picker.catalogDate?.let { date ->
                            Text(
                                text = stringResource(if (picker.pricesStale) Res.string.picker_prices_stale else Res.string.picker_prices_from, date),
                                style = Kira.typography.caption,
                                color = palette.muted,
                                modifier = Modifier.padding(top = 4.dp, bottom = 8.dp, start = 4.dp).testTag("picker.price-note"),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** The lazy-list index of the selected model: each section is a header, then its models or one empty line. */
internal fun selectedModelIndex(sections: List<ModelSectionUi>): Int? {
    var index = 0
    for (section in sections) {
        index += 1
        val position = section.models.indexOfFirst { it.selected }
        if (position >= 0) return index + position
        index += section.models.size.coerceAtLeast(1)
    }
    return null
}

@Composable
private fun AutoSelectionCard(picker: ModelPickerUi, onClick: () -> Unit) {
    val palette = selectionColors()
    val shape = RoundedCornerShape(16.dp)
    val summary = autoSummary(picker)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (picker.auto) palette.selectedCard else palette.card, shape)
            .border(
                width = if (picker.auto) 1.25.dp else 0.75.dp,
                color = if (picker.auto) palette.accentBorder else palette.line,
                shape = shape,
            )
            .kiraClickable(
                shape = shape,
                role = Role.RadioButton,
                selectedState = picker.auto,
                onClick = onClick,
            )
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .testTag("picker.auto"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .background(if (picker.auto) palette.accentBg else palette.track, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            KiraVectorIcon(
                kind = KiraIconKind.SPARKLES,
                tint = if (picker.auto) palette.onAccent else Kira.colors.accent,
                size = 16.dp,
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = stringResource(Res.string.picker_auto),
                style = Kira.typography.body.copy(fontWeight = FontWeight.SemiBold),
                color = palette.ink,
            )
            Text(
                text = summary,
                style = Kira.typography.caption,
                color = palette.muted,
                modifier = Modifier.testTag("picker.auto.summary"),
            )
            Text(
                text = stringResource(if (picker.auto) Res.string.picker_auto_hint else Res.string.picker_manual_hint),
                style = Kira.typography.caption,
                color = palette.muted,
            )
        }
        if (picker.auto) {
            Box(
                modifier = Modifier.size(22.dp).background(palette.accentBg, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                KiraVectorIcon(kind = KiraIconKind.CHECK, tint = palette.onAccent, size = 13.dp)
            }
        }
    }
}

@Composable
private fun ThinkingEffortCard(
    effort: String,
    supportedEfforts: List<String>,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = selectionColors()
    val shape = RoundedCornerShape(14.dp)
    val values = remember(supportedEfforts) { supportedEfforts.map { it.lowercase() }.distinct() }
    if (values.isEmpty()) return
    val labels = values.map { thinkingEffortLabel(it) }
    val selectedIdx = values.indexOf(effort.lowercase()).coerceAtLeast(0)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(palette.card, shape)
            .border(1.dp, palette.line, shape)
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .testTag("picker.thinking"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(Res.string.settings_thinking_effort),
            style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
            color = palette.muted,
        )
        if (values.size == 1) {
            KiraStatusPill(
                text = labels.first(),
                tone = KiraPillTone.ACCENT,
                modifier = Modifier.testTag("picker.thinking.${values.first()}"),
            )
        } else if (values.size <= 4) {
            KiraSegmentedControl(
                options = labels,
                selectedIndex = selectedIdx,
                onSelect = { idx -> onSelect(values[idx]) },
                modifier = Modifier.fillMaxWidth(),
                optionTagPrefix = "picker.thinking",
            )
        } else {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                values.forEachIndexed { idx, value ->
                    KiraChip(
                        label = labels[idx],
                        selected = idx == selectedIdx,
                        onClick = { onSelect(value) },
                        modifier = Modifier.testTag("picker.thinking.$value"),
                    )
                }
            }
        }
    }
}

@Composable
private fun thinkingEffortLabel(effort: String): String = stringResource(
    when (effort.lowercase()) {
        "none" -> Res.string.thinking_none
        "minimal" -> Res.string.thinking_minimal
        "low" -> Res.string.thinking_low
        "medium" -> Res.string.thinking_medium
        "high" -> Res.string.thinking_high
        "xhigh" -> Res.string.thinking_xhigh
        "max" -> Res.string.thinking_max
        else -> Res.string.thinking_low
    },
)

@Composable
private fun PickerHeading(picker: ModelPickerUi, onRefresh: () -> Unit, onClose: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(Res.string.picker_title),
            style = Kira.typography.title,
            color = selectionColors().ink,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        KiraCircleIconButton(
            icon = KiraIconKind.REFRESH,
            contentDescriptionText = stringResource(if (picker.refreshing) Res.string.picker_refreshing else Res.string.picker_refresh),
            onClick = onRefresh,
            active = picker.refreshing,
            sizeDp = 32,
            modifier = Modifier.testTag("picker.refresh"),
        )
        KiraCircleIconButton(
            icon = KiraIconKind.CLOSE,
            contentDescriptionText = stringResource(Res.string.chat_close_picker),
            onClick = onClose,
            sizeDp = 32,
            modifier = Modifier.testTag("picker.close"),
        )
    }
}

@Composable
internal fun SectionHeader(section: ModelSectionUi, onConfigure: () -> Unit) {
    val palette = selectionColors()
    if (!section.configured) {
        val shape = RoundedCornerShape(14.dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(palette.card, shape)
                .border(1.dp, palette.line, shape)
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .testTag("picker.section.${section.id}"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = section.providerName ?: stringResource(Res.string.picker_compatible_section),
                    style = Kira.typography.body.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.ink,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = stringResource(Res.string.picker_not_set_up),
                    style = Kira.typography.caption,
                    color = palette.muted,
                )
            }
            KiraButton(
                text = stringResource(Res.string.picker_configure),
                onClick = onConfigure,
                style = KiraButtonStyle.Secondary,
                modifier = Modifier.testTag("picker.configure.${section.id}"),
            )
        }
        return
    }
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 10.dp, start = 4.dp, end = 4.dp, bottom = 2.dp).testTag("picker.section.${section.id}"),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = section.providerName ?: stringResource(Res.string.picker_compatible_section),
                style = Kira.typography.label.copy(fontWeight = FontWeight.Bold),
                color = palette.ink,
                modifier = Modifier.semantics { heading() },
            )
            section.accountsLabel?.let {
                Text(
                    text = it,
                    style = Kira.typography.caption,
                    color = palette.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        if (section.accountErrors.isNotEmpty()) {
            Column(modifier = Modifier.testTag("picker.section.${section.id}.error")) {
                section.accountErrors.forEachIndexed { index, failure ->
                    Text(
                        text = stringResource(Res.string.chat_picker_account_error, failure.accountLabel, stringResource(discoveryLabel(failure.error))),
                        style = Kira.typography.caption.copy(textDirection = TextDirection.Content),
                        color = Kira.colors.warning,
                        modifier = Modifier.testTag("picker.section.${section.id}.error.$index"),
                    )
                }
            }
        } else {
            section.error?.let {
                Text(
                    text = stringResource(discoveryLabel(it)),
                    style = Kira.typography.caption,
                    color = Kira.colors.warning,
                    modifier = Modifier.testTag("picker.section.${section.id}.error"),
                )
            }
        }
    }
}

/**
 * A row's test tag. A catalog card for a provider that is not set up gets `picker.catalog.<id>`. Without that, a
 * route serving the same model id through another account carries the same `picker.model.<id>` tag. Live run
 * 46797517537 showed gpt-4o-mini twice that way: the OpenAI card and the OpenAI-compatible relay route.
 */
internal fun modelRowTag(model: ModelOptionUi): String =
    if (model.status == ModelStatusUi.SET_UP) "picker.catalog.${model.modelId}" else "picker.model.${model.modelId}"

@Composable
internal fun ModelRow(
    model: ModelOptionUi,
    onChooseKey: ((String) -> Unit)? = null,
    onClick: () -> Unit,
) {
    val palette = selectionColors()
    val shape = RoundedCornerShape(14.dp)
    val role = model.role?.let { stringResource(if (it == ModelRoleUi.MAIN) Res.string.picker_role_main else Res.string.picker_role_fast) }
    val status = model.status?.let(::statusLabel)
    val statusText = status?.let { stringResource(it.first) }
    val contextLabel = model.contextTokens?.let { tokens ->
        when {
            tokens >= 1_000_000 -> stringResource(Res.string.picker_context_m, tokens / 1_000_000)
            else -> stringResource(Res.string.picker_context_k, tokens / 1_000)
        }
    }
    val badges = model.badges.map { stringResource(badgeLabel(it)) } + listOfNotNull(contextLabel)
    val price = model.price?.let { stringResource(Res.string.picker_price, "$".repeat(it.tier), usd(it.inputMicrosPerMillion), usd(it.outputMicrosPerMillion)) }
    val compactPrice = model.price?.let { "${usd(it.inputMicrosPerMillion)} / ${usd(it.outputMicrosPerMillion)}" }
    val subtitle = listOfNotNull(model.modelId.takeUnless { it == model.title }, model.accountLabel).joinToString(" · ")
    val description = listOfNotNull(model.title, subtitle.ifBlank { null }, role, statusText, badges.joinToString(", ").ifEmpty { null }, price).joinToString(". ")
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .kiraClickable(
                shape = shape,
                role = Role.RadioButton,
                contentDescriptionText = description,
                selectedState = model.selected,
                enabled = model.selectable,
                onClick = onClick,
            )
            .background(
                if (model.selected) palette.selectedCard
                else palette.card,
            )
            .border(
                width = if (model.selected) 1.25.dp else 0.5.dp,
                color = if (model.selected) palette.accentBorder else palette.line,
                shape = shape,
            )
            .heightIn(min = 56.dp)
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .semantics { contentDescription = description }
            .testTag(modelRowTag(model)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = model.title,
                    style = Kira.typography.body.copy(
                        fontWeight = if (model.selected) FontWeight.SemiBold else FontWeight.Medium,
                        textDirection = TextDirection.Content,
                        lineHeight = TextUnit.Unspecified,
                    ),
                    color = if (model.selectable) palette.ink else palette.muted,
                )
                if (role != null) {
                    Badge(role)
                }
                if (status != null && statusText != null) {
                    KiraStatusPill(text = statusText, tone = status.second)
                }
            }
            if (subtitle.isNotEmpty()) {
                Text(
                    text = subtitle,
                    modifier = Modifier.fillMaxWidth(),
                    style = Kira.typography.caption.copy(
                        fontFamily = FontFamily.Monospace,
                        textDirection = TextDirection.Content,
                        lineHeight = TextUnit.Unspecified,
                    ),
                    color = palette.muted,
                )
            }
            if (badges.isNotEmpty() || compactPrice != null) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    badges.take(5).forEach { Badge(it) }
                    compactPrice?.let { Badge(it) }
                }
            }
            if (model.alternateKeys.size > 1) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    model.alternateKeys.forEach { (keyLabel, targetKey) ->
                        val isActiveKey = targetKey == model.key && model.selected
                        Text(
                            text = keyLabel,
                            style = Kira.typography.caption.copy(fontWeight = if (isActiveKey) FontWeight.SemiBold else FontWeight.Medium),
                            color = if (isActiveKey) palette.onAccent else palette.badgeInk,
                            modifier = Modifier
                                .background(if (isActiveKey) palette.accentBg else palette.badgeBg, RoundedCornerShape(8.dp))
                                .border(
                                    width = if (isActiveKey) 0.75.dp else 0.5.dp,
                                    color = if (isActiveKey) palette.accentBorder else palette.line,
                                    shape = RoundedCornerShape(8.dp),
                                )
                                .kiraClickable(shape = RoundedCornerShape(8.dp), role = Role.Button) {
                                    onChooseKey?.invoke(targetKey) ?: onClick()
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }
        if (model.selected) {
            Box(
                modifier = Modifier.size(22.dp).background(palette.accentBg, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                KiraVectorIcon(kind = KiraIconKind.CHECK, tint = palette.onAccent, size = 13.dp)
            }
        }
    }
}

@Composable
private fun Badge(label: String) {
    val palette = selectionColors()
    Text(
        text = label,
        style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
        color = palette.badgeInk,
        modifier = Modifier
            .background(palette.badgeBg, RoundedCornerShape(6.dp))
            .padding(horizontal = 7.dp, vertical = 3.dp),
    )
}
