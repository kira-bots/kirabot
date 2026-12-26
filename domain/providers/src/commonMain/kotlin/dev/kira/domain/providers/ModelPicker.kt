package dev.kira.domain.providers

import dev.kira.core.common.SimpleLock
import dev.kira.core.database.KiraStore
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.model.ProviderAccountId
import dev.kira.core.model.RouteId
import dev.kira.security.net.Origin

/**
 * The in-chat model picker (C-08, architecture §7.4): one section per provider family, built from the configured
 * routes, the signed catalog and each account's live model list. Nothing here is a hardcoded model list.
 */
enum class ProviderFamily(val label: String) {
    OPENAI("OpenAI"),
    ANTHROPIC("Anthropic"),
    GEMINI("Google Gemini"),
    OPENCODE_GO("OpenCode Go"),
    OPENROUTER("OpenRouter"),
    COMPATIBLE("OpenAI-compatible & local"),
    ;

    companion object {
        const val OPENROUTER_HOST: String = "openrouter.ai"
        const val OPENCODE_HOST: String = "opencode.ai"

        fun of(account: ProviderAccount): ProviderFamily = when (account.dialect) {
            Dialect.OPENAI_RESPONSES -> OPENAI
            Dialect.ANTHROPIC_MESSAGES -> ANTHROPIC
            Dialect.GEMINI -> GEMINI
            Dialect.OPENAI_CHAT_COMPAT -> {
                val host = Origin.parse(account.baseUrl)?.host?.lowercase().orEmpty()
                when {
                    host == OPENCODE_HOST || host.endsWith(".$OPENCODE_HOST") -> OPENCODE_GO
                    account.authKind == AuthKind.OPENROUTER_PKCE || host == OPENROUTER_HOST || host.endsWith(".$OPENROUTER_HOST") -> OPENROUTER
                    else -> COMPATIBLE
                }
            }
        }

        /** The family whose models the bundled catalog lists under [dialect]; compatible servers have none. */
        fun catalogFamily(dialect: Dialect): ProviderFamily? = when (dialect) {
            Dialect.OPENAI_RESPONSES -> OPENAI
            Dialect.ANTHROPIC_MESSAGES -> ANTHROPIC
            Dialect.GEMINI -> GEMINI
            Dialect.OPENAI_CHAT_COMPAT -> null
        }
    }
}

/** What a chat uses for its replies: Kira's routing (Auto) or one route the user picked (Manual). */
sealed interface ModelSelection {
    data object Auto : ModelSelection

    data class Manual(val routeId: RouteId) : ModelSelection

    val wire: String get() = when (this) {
        Auto -> AUTO_WIRE
        is Manual -> "$ROUTE_PREFIX${routeId.value}"
    }

    companion object {
        private const val AUTO_WIRE = "auto"
        private const val ROUTE_PREFIX = "route:"

        fun parse(value: String?): ModelSelection? = when {
            value == null -> null
            value == AUTO_WIRE -> Auto
            value.startsWith(ROUTE_PREFIX) && value.length > ROUTE_PREFIX.length -> Manual(RouteId(value.removePrefix(ROUTE_PREFIX)))
            else -> null
        }
    }
}

/**
 * Persists the picker choice per chat in the encrypted settings table. A chat without its own choice uses the
 * last choice made in the picker, so a new chat starts with the model the user last picked.
 */
class ModelSelectionStore(private val store: KiraStore) {
    fun forChat(chatId: String?): ModelSelection =
        chatId?.let { ModelSelection.parse(store.settings.get(chatKey(it))) }
            ?: ModelSelection.parse(store.settings.get(DEFAULT_KEY))
            ?: ModelSelection.Auto

    fun set(chatId: String?, selection: ModelSelection) {
        if (chatId != null) store.settings.put(chatKey(chatId), selection.wire)
        store.settings.put(DEFAULT_KEY, selection.wire)
    }

    fun clearChat(chatId: String) = store.settings.delete(chatKey(chatId))

    companion object {
        const val DEFAULT_KEY: String = "routing.selection.default"

        fun chatKey(chatId: String): String = "routing.selection.chat.$chatId"
    }
}

/** Why a model can or can't answer right now. Only [READY] and [DEPRECATED] models can be used as they are. */
enum class ModelAvailability {
    READY,

    /** Usable, but the catalog lists a deprecation date. */
    DEPRECATED,

    /** Listed by the catalog or the provider, not added to Kira yet; picking it adds it. */
    NOT_ADDED,

    /** No account for this provider family exists. */
    PROVIDER_NOT_CONFIGURED,
    ACCOUNT_DISABLED,
    ROUTE_DISABLED,

    /** The account needs a key and has none stored. */
    CREDENTIAL_MISSING,

    /** A spending budget that blocks on overrun is already used up for this account. */
    BUDGET_BLOCKED,
    ;

    val usable: Boolean get() = this == READY || this == DEPRECATED
    val selectable: Boolean get() = usable || this == NOT_ADDED
}

enum class ModelSource { ROUTE, CATALOG, DISCOVERED }

/** Coarse price tier from the catalog's blended price (input weighted 3:1 over output). */
enum class PriceTier { LOW, MEDIUM, HIGH, UNKNOWN }

data class PickerModel(
    val key: String,
    val family: ProviderFamily,
    val modelId: String,
    val displayName: String,
    val accountId: ProviderAccountId?,
    val accountLabel: String?,
    val routeId: RouteId?,
    val role: ModelRole?,
    val source: ModelSource,
    val availability: ModelAvailability,
    val capabilities: CapabilitySet?,
    val pricing: ModelPricing?,
    val priceTier: PriceTier,
    val deprecatedAt: String?,
)

data class PickerSection(
    val family: ProviderFamily,
    val configured: Boolean,
    val accountLabels: List<String>,
    val models: List<PickerModel>,
    /** Set when the last model-list refresh for this family failed; the UI maps it to localized text. */
    val discoveryError: KiraError? = null,
    val accountErrors: List<AccountDiscoveryError> = emptyList(),
)

data class AccountDiscoveryError(val accountLabel: String, val error: KiraError)

/** Capability filters offered by the picker. */
enum class ModelFilter { VISION, TOOLS, REASONING, AUDIO, LONG_CONTEXT, AVAILABLE }

/** Why Auto chose its route, in the order of architecture §7.4. */
enum class AutoReason { SPACE_DEFAULT, ROLE_DEFAULT, LOWEST_PRIORITY, CHEAPEST }

data class AutoPick(val route: ResolvedRoute, val reason: AutoReason)

/** What the chat will use for its next reply, as the picker and the chat header show it. */
sealed interface EffectiveModel {
    data class Auto(val pick: AutoPick?) : EffectiveModel

    data class Manual(val model: PickerModel?, val routeId: RouteId) : EffectiveModel {
        val usable: Boolean get() = model?.availability?.usable == true
    }
}

class ModelPickerService(
    private val accounts: AccountRepository,
    private val routes: RouteRepository,
    private val catalog: CatalogService,
    private val selector: RouteSelector,
    private val dialects: DialectRegistry?,
    private val budgetBlocked: (ProviderAccountId) -> Boolean = { false },
) {
    private val lock = SimpleLock()
    private val discovered = mutableMapOf<ProviderAccountId, List<RemoteModel>>()
    private val discoveryErrors = mutableMapOf<ProviderAccountId, KiraError>()

    fun availability(account: ProviderAccount, route: ProviderRoute?): ModelAvailability = when {
        !account.enabled -> ModelAvailability.ACCOUNT_DISABLED
        route != null && !route.enabled -> ModelAvailability.ROUTE_DISABLED
        account.secretRef == null && account.authKind != AuthKind.LOCAL_NONE -> ModelAvailability.CREDENTIAL_MISSING
        budgetBlocked(account.id) -> ModelAvailability.BUDGET_BLOCKED
        route == null -> ModelAvailability.NOT_ADDED
        catalog.lookup(account.dialect, route.modelId)?.deprecatedAt != null -> ModelAvailability.DEPRECATED
        else -> ModelAvailability.READY
    }

    /**
     * Provider sections. With no search or filter every family is listed, so unconfigured providers can be set up from
     * the picker. While searching or filtering, only sections with a matching model, or whose provider name matches the
     * query, are kept, so the matches aren't pushed below unrelated empty sections.
     */
    fun sections(query: String = "", filters: Set<ModelFilter> = emptySet()): List<PickerSection> {
        val all = allSections(query, filters)
        val needle = query.trim()
        if (needle.isEmpty() && filters.isEmpty()) return all
        return all.filter { it.models.isNotEmpty() || (needle.isNotEmpty() && it.family.label.contains(needle, ignoreCase = true)) }
    }

    private fun allSections(query: String, filters: Set<ModelFilter>): List<PickerSection> {
        val allAccounts = accounts.listCached()
        val allRoutes = routes.listCached()
        val (found, errors) = lock.withLock { discovered.toMap() to discoveryErrors.toMap() }
        return ProviderFamily.entries.map { family ->
            val familyAccounts = allAccounts.filter { ProviderFamily.of(it) == family }
            val labels = distinctAccountLabels(familyAccounts)
            val models = mutableListOf<PickerModel>()
            val seen = mutableSetOf<String>()
            for (account in familyAccounts) {
                val displayAccountLabel = labels.getValue(account.id)
                val discoveredById = found[account.id].orEmpty().associateBy { it.id }
                for (route in allRoutes.filter { it.accountId == account.id && it.role.isChatRole() && !it.modelId.isImageOnlyModel() }) {
                    val entry = catalog.lookup(account.dialect, route.modelId)
                    if (entry != null && !entry.isChatModel()) continue
                    val remoteCaps = discoveredById[route.modelId]?.capabilities
                    val baseCaps = entry?.capabilities ?: remoteCaps ?: CapabilitySet()
                    val mergedCaps = if (baseCaps.reasoningEfforts.isEmpty() && !remoteCaps?.reasoningEfforts.isNullOrEmpty()) {
                        baseCaps.copy(reasoningEfforts = remoteCaps!!.reasoningEfforts)
                    } else {
                        baseCaps
                    }
                    seen += "${account.id.value}/${route.modelId}"
                    models += PickerModel(
                        key = "route:${route.id.value}",
                        family = family,
                        modelId = route.modelId,
                        displayName = route.displayName.ifBlank { entry?.displayName ?: route.modelId },
                        accountId = account.id,
                        accountLabel = displayAccountLabel,
                        routeId = route.id,
                        role = route.role,
                        source = ModelSource.ROUTE,
                        availability = availability(account, route),
                        capabilities = mergedCaps.withOverrides(route.capabilityOverrides),
                        pricing = entry?.pricing,
                        priceTier = tierOf(entry?.pricing),
                        deprecatedAt = entry?.deprecatedAt,
                    )
                }
                for (remote in found[account.id].orEmpty()) {
                    if (remote.kind != RemoteModelKind.CHAT) continue
                    if (remote.id.isImageOnlyModel()) continue
                    if (!seen.add("${account.id.value}/${remote.id}")) continue
                    val entry = catalog.lookup(account.dialect, remote.id)
                    if (entry?.capabilities?.decision == true) continue
                    models += PickerModel(
                        key = "discovered:${account.id.value}:${remote.id}",
                        family = family,
                        modelId = remote.id,
                        displayName = entry?.displayName ?: remote.displayName ?: remote.id,
                        accountId = account.id,
                        accountLabel = displayAccountLabel,
                        routeId = null,
                        role = null,
                        source = ModelSource.DISCOVERED,
                        availability = availability(account, null),
                        capabilities = entry?.capabilities ?: remote.capabilities,
                        pricing = entry?.pricing,
                        priceTier = tierOf(entry?.pricing),
                        deprecatedAt = entry?.deprecatedAt,
                    )
                }
            }
            // Catalog models for this family that no account lists yet: picking one adds it to the first account.
            val catalogAccount = familyAccounts.firstOrNull()
            val catalogAccountLabel = catalogAccount?.let { labels[it.id] ?: it.label }
            for (entry in catalog.current.models) {
                val dialect = Dialect.entries.firstOrNull { it.wire == entry.dialect } ?: continue
                if (ProviderFamily.catalogFamily(dialect) != family || !entry.isChatModel()) continue
                if (familyAccounts.any { "${it.id.value}/${entry.id}" in seen }) continue
                models += PickerModel(
                    key = "catalog:${family.name}:${entry.id}",
                    family = family,
                    modelId = entry.id,
                    displayName = entry.displayName,
                    accountId = catalogAccount?.id,
                    accountLabel = catalogAccountLabel,
                    routeId = null,
                    role = null,
                    source = ModelSource.CATALOG,
                    availability = catalogAccount?.let { availability(it, null) } ?: ModelAvailability.PROVIDER_NOT_CONFIGURED,
                    capabilities = entry.capabilities,
                    pricing = entry.pricing,
                    priceTier = tierOf(entry.pricing),
                    deprecatedAt = entry.deprecatedAt,
                )
            }
            val accountErrors = familyAccounts.mapNotNull { account ->
                errors[account.id]?.let { AccountDiscoveryError(labels.getValue(account.id), it) }
            }
            PickerSection(
                family = family,
                configured = familyAccounts.isNotEmpty(),
                accountLabels = familyAccounts.map { labels.getValue(it.id) },
                models = models.filter { it.matches(query, filters) }
                    .sortedWith(compareBy<PickerModel> { it.source.ordinal }.thenBy { !it.availability.usable }.thenBy { it.displayName.lowercase() }),
                discoveryError = accountErrors.firstOrNull()?.error,
                accountErrors = accountErrors,
            )
        }
    }

    /** What Auto would use right now for the main chat role, and why. */
    fun autoPick(spaceDefaultRouteId: RouteId?): AutoPick? {
        val resolved = (selector.select(ModelRole.MAIN, spaceDefaultRouteId = spaceDefaultRouteId) as? Outcome.Success)?.value
            ?: return null
        val reason = when {
            spaceDefaultRouteId != null && resolved.route.id == spaceDefaultRouteId -> AutoReason.SPACE_DEFAULT
            resolved.route.role == ModelRole.MAIN -> AutoReason.ROLE_DEFAULT
            else -> AutoReason.LOWEST_PRIORITY
        }
        return AutoPick(resolved, reason)
    }

    fun effective(selection: ModelSelection, spaceDefaultRouteId: RouteId?): EffectiveModel = when (selection) {
        ModelSelection.Auto -> EffectiveModel.Auto(autoPick(spaceDefaultRouteId))
        is ModelSelection.Manual -> EffectiveModel.Manual(modelForRoute(selection.routeId), selection.routeId)
    }

    /**
     * Returns the exact thinking effort levels supported by the currently active model (manual or auto pick),
     * incorporating live discovered capabilities when available. Empty when the model does not support thinking effort.
     */
    fun supportedThinkingEfforts(selection: ModelSelection, spaceDefaultRouteId: RouteId?): List<String> {
        val (account, modelId, caps) = when (val eff = effective(selection, spaceDefaultRouteId)) {
            is EffectiveModel.Auto -> {
                val resolved = eff.pick?.route ?: return emptyList()
                val remoteCaps = lock.withLock { discovered[resolved.account.id]?.firstOrNull { it.id == resolved.route.modelId }?.capabilities }
                val merged = if (resolved.capabilities.reasoningEfforts.isEmpty() && !remoteCaps?.reasoningEfforts.isNullOrEmpty()) {
                    resolved.capabilities.copy(reasoningEfforts = remoteCaps!!.reasoningEfforts)
                } else {
                    resolved.capabilities
                }
                Triple(resolved.account, resolved.route.modelId, merged)
            }
            is EffectiveModel.Manual -> {
                val model = eff.model ?: return emptyList()
                val account = model.accountId?.let { accounts.getCached(it) } ?: return emptyList()
                Triple(account, model.modelId, model.capabilities)
            }
        }
        return ThinkingEffortSupport.supportedEffortsFor(account.dialect, account.baseUrl, modelId, caps)
    }

    fun modelForRoute(routeId: RouteId): PickerModel? =
        sections().asSequence().flatMap { it.models }.firstOrNull { it.routeId == routeId }

    /** Discovered image-generation models across enabled accounts, for Settings -> Image Generation Model. */
    fun discoveredImageModels(): List<Pair<ProviderAccount, RemoteModel>> {
        val enabledAccounts = accounts.listCached().filter { it.enabled }.associateBy { it.id }
        val snap = lock.withLock { discovered.toMap() }
        return buildList {
            for ((accountId, remotes) in snap) {
                val acc = enabledAccounts[accountId] ?: continue
                remotes.filter { it.capabilities?.imageOut == true || it.id.isImageOnlyModel() }
                    .forEach { add(acc to it) }
            }
        }
    }

    /** Discovered chat models across all enabled accounts, for Default/Fast model pickers in Settings. */
    fun discoveredChatModels(): List<Pair<ProviderAccount, RemoteModel>> {
        val enabledAccounts = accounts.listCached().filter { it.enabled }.associateBy { it.id }
        val snap = lock.withLock { discovered.toMap() }
        return buildList {
            for ((accountId, remotes) in snap) {
                val acc = enabledAccounts[accountId] ?: continue
                remotes.filter { it.kind == RemoteModelKind.CHAT && !it.id.looksNonChat() }.forEach { add(acc to it) }
            }
        }
    }

    /**
     * Dedicated decision models (`type == "decision"`, e.g. `gemini-decision-2`, `jev-1.16`, `gpt-6-luna-decision`)
     * discovered from live provider catalogs plus bundled direct-API decision models for enabled Gemini accounts.
     */
    fun discoveredDecisionModels(): List<Pair<ProviderAccount, RemoteModel>> {
        val enabledAccounts = accounts.listCached().filter { it.enabled }
        val snap = lock.withLock { discovered.toMap() }
        val seen = mutableSetOf<String>()
        return buildList {
            for (acc in enabledAccounts) {
                snap[acc.id].orEmpty()
                    .filter { it.kind == RemoteModelKind.DECISION || it.capabilities?.decision == true }
                    .forEach { remote ->
                        if (seen.add("${acc.id.value}::${remote.id}")) add(acc to remote)
                    }
                // Google's /v1beta/models may omit decision-only models even when /v1beta/decisions accepts them.
                if (acc.dialect == Dialect.GEMINI) {
                    for (entry in catalog.current.models) {
                        if (entry.dialect == Dialect.GEMINI.wire && entry.capabilities.decision) {
                            if (seen.add("${acc.id.value}::${entry.id}")) {
                                add(
                                    acc to RemoteModel(
                                        id = entry.id,
                                        displayName = entry.displayName,
                                        ownedBy = "google",
                                        contextWindow = entry.capabilities.contextWindow,
                                        capabilities = entry.capabilities,
                                        kind = RemoteModelKind.DECISION,
                                        recommendedApi = "google-decisions",
                                        inputPriceMicrosPerMillion = entry.pricing.inputMicrosPerMillion,
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        }.sortedWith(
            compareBy<Pair<ProviderAccount, RemoteModel>>(
                { if (it.second.id == "gemini-decision-2") 0 else if (it.second.id.startsWith("jev-1.16")) 1 else 2 },
                { it.second.displayName ?: it.second.id },
            ),
        )
    }

    /** Looks up a discovered decision model's API base URL (e.g. OpenCode Go's `systemone/v1` base URL). */
    fun decisionBaseUrlFor(accountId: ProviderAccountId, modelId: String): String? = lock.withLock {
        discovered[accountId]?.firstOrNull { it.id.equals(modelId, ignoreCase = true) }?.decisionBaseUrl
    }

    /** Fetches each enabled account's live model list (through the egress broker inside the adapters). */
    suspend fun refreshDiscovery(family: ProviderFamily? = null): Map<ProviderAccountId, Outcome<Int>> {
        val registry = dialects ?: return emptyMap()
        val results = mutableMapOf<ProviderAccountId, Outcome<Int>>()
        for (account in accounts.listCached().filter { it.enabled && (family == null || ProviderFamily.of(it) == family) }) {
            val port = registry.port(account.dialect) ?: continue
            when (val listed = port.listModels(account)) {
                is Outcome.Success -> {
                    val kept = listed.value.filter {
                        it.id.isNotBlank() && (
                            it.kind == RemoteModelKind.DECISION ||
                                it.id.isImageOnlyModel() ||
                                it.capabilities?.imageOut == true ||
                                (it.kind == RemoteModelKind.CHAT && !it.id.looksNonChat())
                            )
                    }
                    val chatCount = kept.count { it.kind == RemoteModelKind.CHAT && !it.id.looksNonChat() }
                    lock.withLock {
                        discovered[account.id] = kept
                        discoveryErrors.remove(account.id)
                    }
                    results[account.id] = Outcome.Success(chatCount)
                }
                is Outcome.Failure -> {
                    lock.withLock { discoveryErrors[account.id] = listed.error }
                    results[account.id] = listed
                }
            }
        }
        return results
    }

    /**
     * Makes [model] usable as a manual choice: an existing route is returned as is, a catalog or discovered model
     * gets a route with no role, so it never changes what Auto picks.
     */
    suspend fun ensureRoute(model: PickerModel): Outcome<RouteId> {
        model.routeId?.let { return Outcome.Success(it) }
        val accountId = model.accountId ?: return Outcome.Failure(KiraError.InvalidRequest("provider not configured"))
        if (!model.availability.selectable) return Outcome.Failure(KiraError.ProviderUnavailable(model.availability.name.lowercase()))
        routes.routesForAccount(accountId).firstOrNull { it.modelId == model.modelId }?.let { return Outcome.Success(it.id) }
        val priority = (routes.listCached().maxOfOrNull { it.priority } ?: 0) + 1
        return when (val added = routes.addRoute(accountId, model.modelId, model.displayName, role = null, priority = priority)) {
            is Outcome.Success -> Outcome.Success(added.value.id)
            is Outcome.Failure -> added
        }
    }

    private fun ModelRole?.isChatRole(): Boolean = this == null || this == ModelRole.MAIN || this == ModelRole.FAST

    private fun CatalogModel.isChatModel(): Boolean =
        !capabilities.embeddings &&
            !capabilities.decision &&
            !id.isImageOnlyModel() &&
            !(capabilities.imageOut && !capabilities.tools) &&
            !id.looksNonChat()

    private fun String.isImageOnlyModel(): Boolean {
        val id = lowercase()
        return "nano-banana" in id ||
            id.startsWith("imagen") ||
            "dall-e" in id ||
            ("image" in id && ("gemini" in id || "flash" in id || "pro" in id))
    }

    private fun String.looksNonChat(): Boolean {
        val id = lowercase()
        if (id.isImageOnlyModel()) return true
        return NON_CHAT_MARKERS.any { it in id }
    }

    private fun PickerModel.matches(query: String, filters: Set<ModelFilter>): Boolean {
        val q = query.trim().lowercase()
        if (q.isNotEmpty() && listOfNotNull(displayName, modelId, accountLabel, family.label).none { q in it.lowercase() }) return false
        val caps = capabilities
        return filters.all { filter ->
            when (filter) {
                ModelFilter.VISION -> caps?.vision == true
                ModelFilter.TOOLS -> caps?.tools == true
                ModelFilter.REASONING -> caps?.reasoning == true
                ModelFilter.AUDIO -> caps?.audioIn == true || caps?.audioOut == true
                ModelFilter.LONG_CONTEXT -> (caps?.contextWindow ?: 0) >= LONG_CONTEXT_TOKENS
                ModelFilter.AVAILABLE -> availability.usable
            }
        }
    }

    companion object {
        const val LONG_CONTEXT_TOKENS: Int = 200_000
        private val NON_CHAT_MARKERS = listOf(
            "embedding", "transcribe", "whisper", "tts", "realtime", "moderation", "dall-e", "image", "decision",
        )

        fun tierOf(pricing: ModelPricing?): PriceTier = when {
            pricing == null -> PriceTier.UNKNOWN
            pricing.rankingScore <= 1_000_000L -> PriceTier.LOW
            pricing.rankingScore <= 5_000_000L -> PriceTier.MEDIUM
            else -> PriceTier.HIGH
        }

        /**
         * Gives every account in a family a distinct, credential-free display label (#125). Accounts whose label is
         * unique within the family keep it unchanged; accounts sharing a default label (e.g. two "OpenAI-compatible"
         * servers) append their sanitized host (with `:port` when non-default or needed to distinguish same-host
         * endpoints), and a 1-based suffix if even the host and port match.
         */
        fun distinctAccountLabels(accounts: List<ProviderAccount>): Map<ProviderAccountId, String> {
            if (accounts.isEmpty()) return emptyMap()
            val byLabel = accounts.groupBy { it.label.trim().lowercase() }
            val out = mutableMapOf<ProviderAccountId, String>()
            for ((_, group) in byLabel) {
                if (group.size == 1) {
                    val only = group.single()
                    out[only.id] = only.label
                    continue
                }
                val origins = group.associate { it.id to Origin.parse(it.baseUrl) }
                val distinctPortsByHost = origins.values.filterNotNull()
                    .groupBy({ it.host }, { it.port })
                    .mapValues { (_, ports) -> ports.toSet().size }
                val withOrigin = group.map { account ->
                    val origin = origins[account.id]
                    val suffix = when {
                        origin == null -> null
                        (distinctPortsByHost[origin.host] ?: 0) > 1 || !isDefaultPort(origin) ->
                            "${if (':' in origin.host) "[${origin.host}]" else origin.host}:${origin.port}"
                        else -> origin.host
                    }
                    account to if (suffix != null) "${account.label} ($suffix)" else account.label
                }
                val candidateCounts = withOrigin.groupingBy { it.second.lowercase() }.eachCount()
                val seen = mutableMapOf<String, Int>()
                for ((account, candidate) in withOrigin) {
                    val key = candidate.lowercase()
                    out[account.id] = if ((candidateCounts[key] ?: 0) > 1) {
                        val n = (seen[key] ?: 0) + 1
                        seen[key] = n
                        "$candidate #$n"
                    } else {
                        candidate
                    }
                }
            }
            return out
        }

        private fun isDefaultPort(origin: Origin): Boolean =
            (origin.scheme == "https" && origin.port == 443) || (origin.scheme == "http" && origin.port == 80)
    }
}
