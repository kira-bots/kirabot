package dev.kira.app

import dev.kira.app.di.KiraRuntime
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.model.RouteId
import dev.kira.domain.orchestrator.Orchestrator
import dev.kira.domain.providers.AutoReason
import dev.kira.domain.providers.EffectiveModel
import dev.kira.domain.providers.ModelAvailability
import dev.kira.domain.providers.ModelFilter
import dev.kira.domain.providers.ModelPickerService
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.ModelSelection
import dev.kira.domain.providers.ModelSelectionStore
import dev.kira.domain.providers.ModelSource
import dev.kira.domain.providers.PickerModel
import dev.kira.domain.providers.PriceTier
import dev.kira.domain.providers.ProviderFamily
import dev.kira.domain.providers.ThinkingEffortSupport
import dev.kira.domain.usage.BudgetCheck
import dev.kira.ui.chat.AutoReasonUi
import dev.kira.ui.chat.DiscoveryErrorUi
import dev.kira.ui.chat.ModelAccountErrorUi
import dev.kira.ui.chat.ModelBadgeUi
import dev.kira.ui.chat.ModelFilterId
import dev.kira.ui.chat.ModelFilterUi
import dev.kira.ui.chat.ModelOptionUi
import dev.kira.ui.chat.ModelPickerActions
import dev.kira.ui.chat.ModelPickerUi
import dev.kira.ui.chat.ModelPriceUi
import dev.kira.ui.chat.ModelProblemUi
import dev.kira.ui.chat.ModelRoleUi
import dev.kira.ui.chat.ModelSectionUi
import dev.kira.ui.chat.ModelStatusUi
import dev.kira.ui.chat.UnavailableReasonUi
import dev.kira.ui.settings.ModelProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile

/** A provider setup the picker asked for: the Settings form opens with this provider and endpoint. */
data class ModelSetupRequest(val provider: ModelProvider, val endpoint: String = "")

/** Which route answered a message: its "Provider · Model" label, or [removed] when the route no longer exists. */
data class AnsweredBy(val label: String?, val removed: Boolean)

/**
 * Connects the in-chat model picker (C-08) to the runtime: builds [ModelPickerUi] from [ModelPickerService],
 * stores the per-chat choice, and gives the conversation engine the manual route to use. It produces data only;
 * the composables turn it into localized text from the string resources.
 */
class ChatModelPicker(
    private val rt: KiraRuntime,
    private val scope: CoroutineScope,
    private val onSelectionChanged: suspend () -> Unit,
    private val onSetupRequested: (ModelSetupRequest) -> Unit,
) : ModelPickerActions {
    val service = ModelPickerService(rt.accounts, rt.routes, rt.catalog, rt.routeSelector, rt.dialects) { accountId ->
        rt.budgetGuard.evaluate(accountId, 0L) is BudgetCheck.Blocked
    }
    val selections = ModelSelectionStore(rt.store)

    private val _ui = MutableStateFlow(ModelPickerUi())
    val ui: StateFlow<ModelPickerUi> = _ui.asStateFlow()

    @Volatile
    private var chatId: String? = null
    @Volatile
    private var spaceDefault: RouteId? = null
    @Volatile
    private var open = false
    @Volatile
    private var query = ""
    @Volatile
    private var filters: Set<ModelFilter> = emptySet()
    @Volatile
    private var refreshing = false
    private var discoveredOnce = false
    @Volatile
    private var notice: ModelProblemUi? = null
    private var filterRebuildJob: Job? = null
    private var chooseJob: Job? = null
    @Volatile
    private var rebuildGeneration: Long = 0L

    /** The manual route for [chatId], or null when the chat uses Auto. */
    fun explicitRoute(chatId: String?): RouteId? = (selections.forChat(chatId) as? ModelSelection.Manual)?.routeId

    fun answeredBy(routeId: String?): AnsweredBy? {
        routeId ?: return null
        val route = rt.routes.getCached(RouteId(routeId)) ?: return AnsweredBy(null, removed = true)
        return AnsweredBy(route.displayName.ifBlank { route.modelId }, removed = false)
    }

    fun bind(chatId: String?, spaceDefaultRouteId: RouteId?) {
        this.chatId = chatId
        this.spaceDefault = spaceDefaultRouteId
        rebuild()
    }

    fun rebuild() {
        filterRebuildJob?.cancel()
        val gen = ++rebuildGeneration
        val built = buildUiSnapshot()
        if (rebuildGeneration == gen) {
            _ui.value = built
        }
    }

    private fun rebuildAsync() {
        val gen = ++rebuildGeneration
        filterRebuildJob?.cancel()
        filterRebuildJob = scope.launch(Dispatchers.Default) {
            val built = buildUiSnapshot()
            if (rebuildGeneration == gen) {
                _ui.value = built
            }
        }
    }

    private fun buildUiSnapshot(): ModelPickerUi {
        val currentChatId = chatId
        val currentSpaceDefault = spaceDefault
        val isOpen = open
        val currentQuery = query
        val currentFilters = filters
        val isRefreshing = refreshing
        val currentNotice = notice
        val selection = selections.forChat(currentChatId)
        val effective = service.effective(selection, currentSpaceDefault)
        val autoPick = service.autoPick(currentSpaceDefault)
        val manual = effective as? EffectiveModel.Manual
        val problem = manual?.takeUnless { it.usable }?.let { ModelProblemUi(it.model?.displayName, reasonOf(it.model?.availability)) }
        val selectedRoute = (selection as? ModelSelection.Manual)?.routeId
        val catalogState = rt.catalog.state.value
        val supportedEfforts = service.supportedThinkingEfforts(selection, currentSpaceDefault)
        val storedEffort = ThinkingEffortSupport.normalize(rt.store.settings.get(Orchestrator.THINKING_EFFORT_SETTING))
            ?: Orchestrator.DEFAULT_THINKING_EFFORT
        return ModelPickerUi(
            auto = effective is EffectiveModel.Auto,
            autoModel = autoPick?.let { "${it.route.account.label} · ${it.route.route.displayName}" },
            autoModelName = autoPick?.route?.route?.displayName,
            autoReason = autoPick?.reason?.let {
                when (it) {
                    AutoReason.SPACE_DEFAULT -> AutoReasonUi.SPACE_DEFAULT
                    AutoReason.ROLE_DEFAULT -> AutoReasonUi.MAIN_ROLE
                    AutoReason.LOWEST_PRIORITY -> AutoReasonUi.FIRST_AVAILABLE
                    AutoReason.CHEAPEST -> AutoReasonUi.CHEAPEST
                }
            },
            manualModel = manual?.model?.displayName,
            problem = problem,
            open = isOpen,
            query = currentQuery,
            filters = ModelFilter.entries.map { ModelFilterUi(it.toUi(), it in currentFilters) },
            sections = if (!isOpen) {
                emptyList()
            } else {
                service.sections(currentQuery, currentFilters).map { section ->
                    val cleanedAccountLabels = section.accountLabels
                        .map { cleanDisplayAccountLabel(it, section.family) }
                        .filter { it.isNotBlank() }
                        .distinct()
                    val deduplicated = deduplicateSectionModels(section.models, selectedRoute, section.family)
                    val sectionAccountsSummary = when {
                        section.accountLabels.size > 1 && cleanedAccountLabels.all { isDefaultFamilyAccountLabel(it, section.family) } ->
                            "${section.accountLabels.size} keys"
                        cleanedAccountLabels.size == 1 && isDefaultFamilyAccountLabel(cleanedAccountLabels.first(), section.family) ->
                            null
                        cleanedAccountLabels.isNotEmpty() -> cleanedAccountLabels.joinToString(" · ")
                        else -> null
                    }
                    ModelSectionUi(
                        id = section.family.name.lowercase(),
                        providerName = section.family.label.takeUnless { section.family == ProviderFamily.COMPATIBLE },
                        configured = section.configured,
                        accountsLabel = sectionAccountsSummary,
                        error = section.discoveryError?.toUi(),
                        accountErrors = section.accountErrors.map { ModelAccountErrorUi(cleanDisplayAccountLabel(it.accountLabel, section.family), it.error.toUi()) },
                        models = deduplicated,
                    )
                }
            },
            refreshing = isRefreshing,
            notice = currentNotice,
            catalogDate = catalogState.catalog.priceEvidenceDate,
            pricesStale = catalogState.isPriceStale,
            thinkingEffort = ThinkingEffortSupport.coerceEffort(storedEffort, supportedEfforts) ?: storedEffort,
            supportedThinkingEfforts = supportedEfforts,
        )
    }

    override fun open() {
        open = true
        notice = null
        rebuild()
        if (!discoveredOnce) refresh()
    }

    override fun dismiss() {
        open = false
        query = ""
        notice = null
        rebuild()
    }

    override fun chooseAuto() {
        selections.set(chatId, ModelSelection.Auto)
        dismiss()
        scope.launch { onSelectionChanged() }
    }

    override fun choose(key: String) {
        val model = service.sections().asSequence().flatMap { it.models }.firstOrNull { it.key == key } ?: return
        if (model.availability == ModelAvailability.PROVIDER_NOT_CONFIGURED) {
            configure(model.family.name.lowercase())
            return
        }
        if (!model.availability.selectable) {
            notice = ModelProblemUi(model.displayName, reasonOf(model.availability))
            rebuild()
            return
        }
        chooseJob?.cancel()
        chooseJob = scope.launch {
            when (val ensured = service.ensureRoute(model)) {
                is Outcome.Success -> {
                    selections.set(chatId, ModelSelection.Manual(ensured.value))
                    open = false
                    query = ""
                    notice = null
                    rebuild()
                    onSelectionChanged()
                }
                is Outcome.Failure -> {
                    notice = ModelProblemUi(model.displayName, reasonOf(model.availability))
                    rebuild()
                }
            }
        }
    }

    override fun search(query: String) {
        this.query = query
        _ui.update { it.copy(query = query) }
        rebuildAsync()
    }

    override fun toggleFilter(id: ModelFilterId) {
        val filter = ModelFilter.entries.first { it.toUi() == id }
        val nextFilters = if (filter in filters) filters - filter else filters + filter
        filters = nextFilters
        _ui.update { cur -> cur.copy(filters = ModelFilter.entries.map { ModelFilterUi(it.toUi(), it in nextFilters) }) }
        rebuildAsync()
    }

    override fun refresh() {
        if (refreshing) return
        refreshing = true
        discoveredOnce = true
        rebuild()
        scope.launch {
            try {
                rt.syncAllDestinations()
                service.refreshDiscovery()
            } finally {
                refreshing = false
                rebuild()
            }
        }
    }

    override fun selectThinkingEffort(effort: String) {
        val normalized = effort.trim().lowercase().takeIf { it in Orchestrator.VALID_THINKING_EFFORTS }
            ?: Orchestrator.DEFAULT_THINKING_EFFORT
        rt.store.settings.put(Orchestrator.THINKING_EFFORT_SETTING, normalized)
        rebuild()
        scope.launch { onSelectionChanged() }
    }

    override fun configure(sectionId: String) {
        val family = ProviderFamily.entries.firstOrNull { it.name.lowercase() == sectionId } ?: return
        val request = when (family) {
            ProviderFamily.OPENAI -> ModelSetupRequest(ModelProvider.OPENAI)
            ProviderFamily.ANTHROPIC -> ModelSetupRequest(ModelProvider.ANTHROPIC)
            ProviderFamily.GEMINI -> ModelSetupRequest(ModelProvider.GEMINI)
            ProviderFamily.OPENCODE_GO -> ModelSetupRequest(ModelProvider.OPENCODE_GO)
            ProviderFamily.OPENROUTER -> ModelSetupRequest(ModelProvider.OPENROUTER)
            ProviderFamily.COMPATIBLE -> ModelSetupRequest(ModelProvider.COMPATIBLE)
        }
        open = false
        rebuild()
        onSetupRequested(request)
    }

    /**
     * Deduplicates multi-key models within the same provider section by canonical `modelId`
     * so configuring 2 Gemini API keys shows ONE clean `Gemini 4 Helium` card with compact `#1`/`#2`
     * key switchers instead of repeating every model row twice.
     */
    private fun deduplicateSectionModels(
        models: List<PickerModel>,
        selectedRoute: RouteId?,
        family: ProviderFamily,
    ): List<ModelOptionUi> {
        return distinctModelGroups(models, selectedRoute).map { group ->
            val primary = group.firstOrNull { it.routeId != null && it.routeId == selectedRoute }
                ?: group.firstOrNull { it.availability.usable }
                ?: group.first()
            val cleanedLabel = cleanDisplayAccountLabel(primary.accountLabel.orEmpty(), family)
                .takeIf { it.isNotBlank() && !it.equals(family.label, ignoreCase = true) && group.size <= 1 }
            primary.toUi(selectedRoute).copy(
                accountLabel = cleanedLabel,
                alternateKeys = alternateKeyLabels(group),
            )
        }
    }

    private fun isDefaultFamilyAccountLabel(cleaned: String, family: ProviderFamily): Boolean {
        val base = cleaned.replace(ACCOUNT_LABEL_SUFFIX_REGEX, "").trim()
        return base.equals(family.label, ignoreCase = true) ||
            (family == ProviderFamily.GEMINI && base.equals("Gemini", ignoreCase = true)) ||
            (family == ProviderFamily.OPENAI && base.equals("OpenAI", ignoreCase = true)) ||
            (family == ProviderFamily.ANTHROPIC && base.equals("Anthropic", ignoreCase = true)) ||
            (family == ProviderFamily.OPENCODE_GO && base.equals("OpenCode", ignoreCase = true))
    }

    private fun cleanDisplayAccountLabel(raw: String, family: ProviderFamily): String {
        if (raw.isBlank()) return ""
        val cleaned = raw
            .replace(PROVIDER_DOMAIN_PAREN_REGEX, "")
            .trim()
        return if (cleaned.equals("Gemini", ignoreCase = true) && family == ProviderFamily.GEMINI) {
            family.label
        } else {
            cleaned
        }
    }

    private fun PickerModel.toUi(selectedRoute: RouteId?): ModelOptionUi {
        val caps = capabilities
        return ModelOptionUi(
            key = key,
            title = displayName,
            modelId = modelId,
            accountLabel = accountLabel ?: family.label.takeUnless { family == ProviderFamily.COMPATIBLE },
            role = when (role) {
                ModelRole.MAIN -> ModelRoleUi.MAIN
                ModelRole.FAST -> ModelRoleUi.FAST
                else -> null
            },
            selected = routeId != null && routeId == selectedRoute,
            status = when (availability) {
                ModelAvailability.READY -> null
                ModelAvailability.DEPRECATED -> ModelStatusUi.DEPRECATED
                ModelAvailability.NOT_ADDED -> ModelStatusUi.ADD
                ModelAvailability.PROVIDER_NOT_CONFIGURED -> ModelStatusUi.SET_UP
                ModelAvailability.ACCOUNT_DISABLED -> ModelStatusUi.ACCOUNT_OFF
                ModelAvailability.ROUTE_DISABLED -> ModelStatusUi.ROUTE_OFF
                ModelAvailability.CREDENTIAL_MISSING -> ModelStatusUi.KEY_MISSING
                ModelAvailability.BUDGET_BLOCKED -> ModelStatusUi.BUDGET_REACHED
            },
            selectable = availability.selectable || availability == ModelAvailability.PROVIDER_NOT_CONFIGURED,
            badges = buildList {
                if (caps?.imageOut == true) add(ModelBadgeUi.IMAGE)
                if (caps?.vision == true) add(ModelBadgeUi.VISION)
                if (caps?.tools == true) add(ModelBadgeUi.TOOLS)
                if (caps?.reasoning == true) add(ModelBadgeUi.REASONING)
                if (caps?.audioIn == true || caps?.audioOut == true) add(ModelBadgeUi.AUDIO)
            },
            // A discovered model without catalog data has only the default capability guess, so no context size is shown.
            contextTokens = caps?.contextWindow?.takeIf { source != ModelSource.DISCOVERED || pricing != null },
            price = pricing?.let { p ->
                val tier = when (priceTier) {
                    PriceTier.LOW -> 1
                    PriceTier.MEDIUM -> 2
                    PriceTier.HIGH -> 3
                    PriceTier.UNKNOWN -> return@let null
                }
                ModelPriceUi(tier, p.inputMicrosPerMillion, p.outputMicrosPerMillion)
            },
        )
    }

    private fun ModelFilter.toUi(): ModelFilterId = when (this) {
        ModelFilter.VISION -> ModelFilterId.VISION
        ModelFilter.TOOLS -> ModelFilterId.TOOLS
        ModelFilter.REASONING -> ModelFilterId.REASONING
        ModelFilter.AUDIO -> ModelFilterId.AUDIO
        ModelFilter.LONG_CONTEXT -> ModelFilterId.LONG_CONTEXT
        ModelFilter.AVAILABLE -> ModelFilterId.READY
    }

    private fun KiraError.toUi(): DiscoveryErrorUi = when (this) {
        is KiraError.Auth -> DiscoveryErrorUi.AUTH
        is KiraError.Network -> DiscoveryErrorUi.NETWORK
        is KiraError.RateLimit -> DiscoveryErrorUi.RATE_LIMIT
        is KiraError.Policy -> DiscoveryErrorUi.POLICY
        else -> DiscoveryErrorUi.OTHER
    }

    private fun reasonOf(availability: ModelAvailability?): UnavailableReasonUi = when (availability) {
        null -> UnavailableReasonUi.REMOVED
        ModelAvailability.ACCOUNT_DISABLED -> UnavailableReasonUi.ACCOUNT_OFF
        ModelAvailability.ROUTE_DISABLED -> UnavailableReasonUi.ROUTE_OFF
        ModelAvailability.CREDENTIAL_MISSING -> UnavailableReasonUi.KEY_MISSING
        ModelAvailability.BUDGET_BLOCKED -> UnavailableReasonUi.BUDGET_REACHED
        ModelAvailability.PROVIDER_NOT_CONFIGURED -> UnavailableReasonUi.PROVIDER_NOT_SET_UP
        else -> UnavailableReasonUi.OTHER
    }
}

// Preserve provider order and the selected route even when a catalog entry shares its key.
internal fun distinctModelGroups(models: List<PickerModel>, selectedRoute: RouteId?): List<List<PickerModel>> {
    val selected = selectedRoute?.let { route -> models.firstOrNull { it.routeId == route } }
    val keys = mutableSetOf<String>()
    val routes = mutableSetOf<RouteId>()
    return models.filter { model ->
        val route = model.routeId
        if (selected != null && model.key == selected.key && route != selectedRoute) return@filter false
        if (model.key in keys || (route != null && route in routes)) return@filter false
        keys.add(model.key)
        if (route != null) routes.add(route)
        true
    }.groupBy { it.modelId.lowercase() }.values.toList()
}

private val keySuffix = Regex("""#\d+$""")
private val ACCOUNT_LABEL_SUFFIX_REGEX = Regex("""\s*#\d+$""")
private val PROVIDER_DOMAIN_PAREN_REGEX = Regex(
    """\s*\([^)]*\.(?:googleapis\.com|openai\.com|anthropic\.com|opencode\.ai|openrouter\.ai)[^)]*\)""",
    RegexOption.IGNORE_CASE,
)

internal fun alternateKeyLabels(group: List<PickerModel>): List<Pair<String, String>> {
    if (group.size < 2) return emptyList()
    val labels = group.map { keySuffix.find(it.accountLabel.orEmpty().trimEnd())?.value }
    val preserve = null !in labels && labels.toSet().size == group.size
    return group.mapIndexed { index, model ->
        (labels[index].takeIf { preserve } ?: "#${index + 1}") to model.key
    }
}
