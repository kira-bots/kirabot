package dev.kira.domain.providers

import dev.kira.core.common.SimpleLock
import dev.kira.core.database.KiraStore
import dev.kira.core.database.db.Provider_account
import dev.kira.core.database.db.Route
import dev.kira.core.database.storeDispatcher
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.model.ProviderAccountId
import dev.kira.core.model.RouteId
import dev.kira.core.model.wireValueOf
import dev.kira.security.net.AddressClass
import dev.kira.security.net.AddressClassifier
import dev.kira.security.net.AllowedDestination
import dev.kira.security.net.DestinationPolicy
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.IpAddress
import dev.kira.security.net.Origin
import dev.kira.security.secrets.SecretRef
import dev.kira.security.secrets.SecretStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.coroutines.cancellation.CancellationException

private val providerJson = Json { ignoreUnknownKeys = true; encodeDefaults = false }

internal fun Provider_account.toDomain(): ProviderAccount {
    val headers = runCatching {
        providerJson.parseToJsonElement(extra_headers_json).jsonObject.mapValues { it.value.jsonPrimitive.content }
    }.getOrDefault(emptyMap())
    return ProviderAccount(
        id = ProviderAccountId(id),
        label = label,
        dialect = wireValueOf(dialect),
        authKind = wireValueOf(auth_kind),
        baseUrl = base_url,
        allowCleartext = allow_cleartext != 0L,
        secretRef = secret_ref?.let(::SecretRef),
        extraHeaders = headers,
        enabled = enabled != 0L,
        validatedAt = validated_at,
        createdAt = created_at,
        updatedAt = updated_at,
    )
}

internal fun Route.toDomain(): ProviderRoute {
    val overrides = runCatching {
        providerJson.decodeFromString<CapabilityOverrides>(capabilities_json)
    }.getOrDefault(CapabilityOverrides())
    val opts = runCatching {
        providerJson.parseToJsonElement(options_json).jsonObject
    }.getOrDefault(JsonObject(emptyMap()))
    return ProviderRoute(
        id = RouteId(id),
        accountId = ProviderAccountId(account_id),
        modelId = model_id,
        displayName = display_name,
        role = role?.let { wireValueOf<ModelRole>(it) },
        priority = priority.toInt(),
        enabled = enabled != 0L,
        capabilityOverrides = overrides,
        options = opts,
        createdAt = created_at,
        updatedAt = updated_at,
    )
}

/** Read-only provider account lookup SPI for sibling domain modules (architecture §2). */
interface AccountLookup {
    fun listCached(): List<ProviderAccount>

    fun getCached(id: ProviderAccountId): ProviderAccount?
}

/** Read-only provider route lookup SPI for sibling domain modules (architecture §2). */
interface RouteLookup {
    fun listCached(): List<ProviderRoute>

    fun getCached(id: RouteId): ProviderRoute?
}

/**
 * Cached provider account repository with keystore custody and live [DestinationPolicy] allowlist sync
 * (T-R1-PROV-01). Reads hit an in-memory snapshot invalidated on store commits (≤ 1 ms lookup target).
 */
class AccountRepository(
    private val store: KiraStore,
    private val secrets: SecretStore,
    private val dispatcher: CoroutineDispatcher = storeDispatcher,
) : AccountLookup {
    private val cacheLock = SimpleLock()
    private var cachedCommit: Long = -1L
    private var cachedAccounts: List<ProviderAccount> = emptyList()

    fun observeAll(): Flow<List<ProviderAccount>> =
        store.changes.map { listCached() }.distinctUntilChanged().flowOn(dispatcher)

    override fun listCached(): List<ProviderAccount> {
        val before = store.changes.value
        val hit = cacheLock.withLock { if (cachedCommit == before) cachedAccounts else null }
        if (hit != null) return hit
        val fresh = store.read { store.providers.listAccounts().map { it.toDomain() } }
        val after = store.changes.value
        return cacheLock.withLock {
            if (after == before && before > cachedCommit) {
                cachedCommit = before
                cachedAccounts = fresh
            }
            fresh
        }
    }

    override fun getCached(id: ProviderAccountId): ProviderAccount? = listCached().firstOrNull { it.id == id }

    /**
     * Stores [apiKey] in [SecretStore] under `provider/<accountId>` (when non-null) and creates the account row.
     * Never writes the secret to SQLite.
     */
    suspend fun addAccount(
        label: String,
        dialect: Dialect,
        authKind: AuthKind,
        baseUrl: String,
        apiKey: String? = null,
        allowCleartext: Boolean = false,
        extraHeaders: Map<String, String> = emptyMap(),
        validatedAt: Long? = null,
    ): Outcome<ProviderAccount> = withContext(dispatcher) {
        try {
            require(label.isNotBlank()) { "account label is blank" }
            val origin = Origin.parse(baseUrl) ?: return@withContext Outcome.Failure(
                KiraError.InvalidRequest("invalid provider base URL"),
            )
            if (origin.isCleartext) {
                if (!allowCleartext) {
                    return@withContext Outcome.Failure(
                        KiraError.Policy("cleartext HTTP is allowed only for user-declared local servers"),
                    )
                }
                if (!isLocalOrPrivateHost(origin.host)) {
                    return@withContext Outcome.Failure(
                        KiraError.Policy("cleartext HTTP is prohibited for public remote hosts; use HTTPS"),
                    )
                }
            }
            if (authKind != AuthKind.LOCAL_NONE && apiKey.isNullOrBlank()) {
                return@withContext Outcome.Failure(KiraError.Auth("API key is required for ${authKind.wire}"))
            }
            val accountId = store.newId()
            val secretRef = if (!apiKey.isNullOrBlank()) {
                val ref = SecretRef.provider(accountId)
                val bytes = apiKey.trim().encodeToByteArray()
                try {
                    secrets.put(ref, bytes)
                } finally {
                    bytes.fill(0)
                }
                ref
            } else {
                null
            }
            val headersJson = JsonObject(extraHeaders.mapValues { kotlinx.serialization.json.JsonPrimitive(it.value) }).toString()
            val row = try {
                store.providers.createAccount(
                    id = accountId,
                    label = label.trim(),
                    dialect = dialect.wire,
                    authKind = authKind.wire,
                    baseUrl = baseUrl.trim().trimEnd('/'),
                    allowCleartext = allowCleartext,
                    secretRef = secretRef?.value,
                    extraHeadersJson = headersJson,
                    enabled = true,
                    validatedAt = validatedAt,
                )
            } catch (e: Exception) {
                if (secretRef != null) runCatching { secrets.delete(secretRef) }
                throw e
            }
            invalidateCache()
            Outcome.Success(row.toDomain())
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalArgumentException) {
            Outcome.Failure(KiraError.InvalidRequest(e.message))
        } catch (e: Exception) {
            Outcome.Failure(KiraError.Storage(e::class.simpleName))
        }
    }

    private fun invalidateCache() = cacheLock.withLock { cachedCommit = -1L }

    suspend fun renameAccount(id: ProviderAccountId, label: String): Outcome<Unit> = withContext(dispatcher) {
        runCatchingOutcome {
            require(label.isNotBlank()) { "account label is blank" }
            store.providers.renameAccount(id.value, label.trim())
            invalidateCache()
        }
    }

    suspend fun setEnabled(id: ProviderAccountId, enabled: Boolean): Outcome<Unit> = withContext(dispatcher) {
        runCatchingOutcome {
            store.providers.setAccountEnabled(id.value, enabled)
            invalidateCache()
        }
    }

    suspend fun markValidated(id: ProviderAccountId, validatedAt: Long): Outcome<Unit> = withContext(dispatcher) {
        runCatchingOutcome {
            store.providers.markAccountValidated(id.value, validatedAt)
            invalidateCache()
        }
    }

    /**
     * Deletes the account, its routes, and its keystore secret. The secret goes first (Issue #113): the account row
     * is the only record of where its key lives, so it is deleted only once the secret store confirms the key is gone.
     * Until then the account is disabled, so it is not used, it is recorded as pending removal, and a failure is
     * returned. Calling this again, or [finishPendingRemovals] at the next start, finishes the removal. Deleting a key
     * that is already gone is not an error.
     */
    suspend fun removeAccount(id: ProviderAccountId): Outcome<Boolean> = withContext(dispatcher) {
        runCatchingOutcome {
            val existing = store.providers.getAccount(id.value)
            if (existing == null) {
                setPendingRemovals(pendingRemovals() - id.value)
                return@runCatchingOutcome false
            }
            existing.secret_ref?.let { ref ->
                setPendingRemovals(pendingRemovals() + id.value)
                store.providers.setAccountEnabled(id.value, false)
                secrets.delete(SecretRef(ref))
            }
            store.providers.deleteAccount(id.value).also {
                setPendingRemovals(pendingRemovals() - id.value)
                invalidateCache()
            }
        }
    }

    /** Retries removals whose key could not be deleted before (Issue #113). Returns how many finished. */
    suspend fun finishPendingRemovals(): Int = withContext(dispatcher) { pendingRemovals() }
        .count { id -> removeAccount(ProviderAccountId(id)) is Outcome.Success }

    private fun pendingRemovals(): Set<String> =
        store.settings.get(PENDING_REMOVAL_KEY).orEmpty().split(',').filter { it.isNotBlank() }.toSet()

    private fun setPendingRemovals(ids: Set<String>) {
        if (ids == pendingRemovals()) return
        if (ids.isEmpty()) store.settings.delete(PENDING_REMOVAL_KEY) else store.settings.put(PENDING_REMOVAL_KEY, ids.joinToString(","))
    }

    private companion object {
        /** Accounts whose removal waits for their key to be deleted, comma-separated. */
        const val PENDING_REMOVAL_KEY = "providers.pending_removal"
    }

    /** Builds the [AllowedDestination] entries for all enabled accounts so [DestinationPolicy] stays in sync. */
    fun allowedDestinations(): List<AllowedDestination> = listCached()
        .filter { it.enabled }
        .mapNotNull { account ->
            val origin = Origin.parse(account.baseUrl) ?: return@mapNotNull null
            val purposes = when (account.dialect) {
                Dialect.OPENAI_RESPONSES, Dialect.GEMINI -> setOf(EgressPurpose.PROVIDER, EgressPurpose.VOICE)
                Dialect.ANTHROPIC_MESSAGES, Dialect.OPENAI_CHAT_COMPAT -> setOf(EgressPurpose.PROVIDER)
            }
            AllowedDestination(
                origin = origin,
                purposes = purposes,
                allowCleartext = account.allowCleartext,
                label = account.label,
            )
        }
}

/** Cached route repository (T-R1-PROV-01). */
class RouteRepository(
    private val store: KiraStore,
    private val dispatcher: CoroutineDispatcher = storeDispatcher,
) : RouteLookup {
    private val cacheLock = SimpleLock()
    private var cachedCommit: Long = -1L
    private var cachedRoutes: List<ProviderRoute> = emptyList()

    fun observeAll(): Flow<List<ProviderRoute>> =
        store.changes.map { listCached() }.distinctUntilChanged().flowOn(dispatcher)

    override fun listCached(): List<ProviderRoute> {
        val before = store.changes.value
        val hit = cacheLock.withLock { if (cachedCommit == before) cachedRoutes else null }
        if (hit != null) return hit
        val fresh = store.read { store.providers.listRoutes().map { it.toDomain() } }
        val after = store.changes.value
        return cacheLock.withLock {
            if (after == before && before > cachedCommit) {
                cachedCommit = before
                cachedRoutes = fresh
            }
            fresh
        }
    }

    override fun getCached(id: RouteId): ProviderRoute? = listCached().firstOrNull { it.id == id }

    fun routesForAccount(accountId: ProviderAccountId): List<ProviderRoute> =
        listCached().filter { it.accountId == accountId }

    private fun invalidateCache() = cacheLock.withLock { cachedCommit = -1L }

    suspend fun addRoute(
        accountId: ProviderAccountId,
        modelId: String,
        displayName: String = modelId,
        role: ModelRole? = null,
        priority: Int = 0,
        capabilityOverrides: CapabilityOverrides = CapabilityOverrides(),
        options: JsonObject = JsonObject(emptyMap()),
    ): Outcome<ProviderRoute> = withContext(dispatcher) {
        runCatchingOutcome {
            require(modelId.isNotBlank()) { "model id is blank" }
            val capJson = providerJson.encodeToString(CapabilityOverrides.serializer(), capabilityOverrides)
            val created = store.providers.createRoute(
                accountId = accountId.value,
                modelId = modelId.trim(),
                displayName = displayName.trim().ifEmpty { modelId.trim() },
                role = role?.wire,
                priority = priority.toLong(),
                enabled = true,
                capabilitiesJson = capJson,
                optionsJson = options.toString(),
            ).toDomain()
            invalidateCache()
            created
        }
    }

    suspend fun setRoleAndPriority(id: RouteId, role: ModelRole?, priority: Int): Outcome<Unit> = withContext(dispatcher) {
        runCatchingOutcome {
            store.providers.setRouteRoleAndPriority(id.value, role?.wire, priority.toLong())
            invalidateCache()
        }
    }

    suspend fun setEnabled(id: RouteId, enabled: Boolean): Outcome<Unit> = withContext(dispatcher) {
        runCatchingOutcome {
            store.providers.setRouteEnabled(id.value, enabled)
            invalidateCache()
        }
    }

    suspend fun removeRoute(id: RouteId): Outcome<Boolean> = withContext(dispatcher) {
        runCatchingOutcome {
            store.providers.deleteRoute(id.value).also { invalidateCache() }
        }
    }
}

/** Resolved route paired with its owning account, effective capabilities and optional catalog pricing. */
data class ResolvedRoute(
    val route: ProviderRoute,
    val account: ProviderAccount,
    val capabilities: CapabilitySet,
    val pricing: ModelPricing?,
)

/**
 * Capability-based route selector (architecture §7.4, AT-ROUTE-01 core):
 * filters enabled routes whose owning account is enabled and whose effective capabilities satisfy [requirements],
 * then ranks by:
 *   1. explicit user choice,
 *   2. space default route,
 *   3. role default (ordered by priority),
 *   4. cheapest matching route (when [autoCheapest] is enabled).
 *
 * An explicit choice is never silently replaced: when it can't be used, [select] fails with
 * [KiraError.ProviderUnavailable] whose detail starts with [SELECTED_ROUTE_UNAVAILABLE], and the caller tells the user.
 */
/** Selects an enabled, capability-compatible [ResolvedRoute] for a turn or background call. */
interface RouteResolver {
    fun select(
        role: ModelRole,
        requirements: CapabilityRequirements = CapabilityRequirements(),
        explicitRouteId: RouteId? = null,
        spaceDefaultRouteId: RouteId? = null,
        autoCheapest: Boolean = false,
    ): Outcome<ResolvedRoute>

    /**
     * Ordered candidate chain for automatic failover on transient 429/5xx/network errors.
     * When [explicitRouteId] is non-null, returns at most that single route (never silently replaces an explicit choice).
     */
    fun selectChain(
        role: ModelRole,
        requirements: CapabilityRequirements = CapabilityRequirements(),
        explicitRouteId: RouteId? = null,
        spaceDefaultRouteId: RouteId? = null,
        autoCheapest: Boolean = false,
    ): List<ResolvedRoute> = when (val primary = select(role, requirements, explicitRouteId, spaceDefaultRouteId, autoCheapest)) {
        is Outcome.Success -> listOf(primary.value)
        is Outcome.Failure -> emptyList()
    }

    fun withModel(resolved: ResolvedRoute, modelId: String): ResolvedRoute
}

class RouteSelector(
    private val accounts: AccountRepository,
    private val routes: RouteRepository,
    private val catalog: CatalogService,
) : RouteResolver {
    fun resolveAll(): List<ResolvedRoute> {
        val enabledAccounts = accounts.listCached().filter { it.enabled }.associateBy { it.id }
        return routes.listCached()
            .filter { it.enabled }
            .mapNotNull { route ->
                val account = enabledAccounts[route.accountId] ?: return@mapNotNull null
                val entry = catalog.lookup(account.dialect, route.modelId)
                val baseCaps = entry?.capabilities ?: CapabilitySet()
                ResolvedRoute(
                    route = route,
                    account = account,
                    capabilities = baseCaps.withOverrides(route.capabilityOverrides),
                    pricing = entry?.pricing,
                )
            }
    }

    override fun select(
        role: ModelRole,
        requirements: CapabilityRequirements,
        explicitRouteId: RouteId?,
        spaceDefaultRouteId: RouteId?,
        autoCheapest: Boolean,
    ): Outcome<ResolvedRoute> {
        val resolved = resolveAll()
        explicitRouteId?.let { id ->
            val chosen = resolved.firstOrNull { it.route.id == id }
            return when {
                chosen == null -> Outcome.Failure(KiraError.ProviderUnavailable("$SELECTED_ROUTE_UNAVAILABLE: ${unusableReason(id)}"))
                !chosen.capabilities.satisfies(requirements) ->
                    Outcome.Failure(KiraError.ProviderUnavailable("$SELECTED_ROUTE_UNAVAILABLE: missing required capabilities"))
                else -> Outcome.Success(chosen)
            }
        }
        // A chat turn never falls back to a route kept for embeddings, transcription or live voice: such a model cannot
        // answer a chat request, and an embedding model is also the cheapest, so Auto (cheapest) would pick it.
        val candidates = resolved.filter { it.capabilities.satisfies(requirements) }
            .filter { role !in CHAT_ROLES || it.route.role == null || it.route.role in CHAT_ROLES }
        if (candidates.isEmpty()) {
            return Outcome.Failure(KiraError.Policy("no configured route satisfies required capabilities"))
        }
        spaceDefaultRouteId?.let { id ->
            candidates.firstOrNull { it.route.id == id }?.let { return Outcome.Success(it) }
        }
        candidates.filter { it.route.role == role }
            .minByOrNull { it.route.priority }
            ?.let { return Outcome.Success(it) }
        if (autoCheapest) {
            val cheapest = candidates.minWith(
                compareBy<ResolvedRoute> { it.pricing?.rankingScore ?: Long.MAX_VALUE }
                    .thenBy { it.route.priority },
            )
            return Outcome.Success(cheapest)
        }
        return Outcome.Success(candidates.minBy { it.route.priority })
    }

    override fun selectChain(
        role: ModelRole,
        requirements: CapabilityRequirements,
        explicitRouteId: RouteId?,
        spaceDefaultRouteId: RouteId?,
        autoCheapest: Boolean,
    ): List<ResolvedRoute> {
        if (explicitRouteId != null) {
            return when (val chosen = select(role, requirements, explicitRouteId, spaceDefaultRouteId, autoCheapest)) {
                is Outcome.Success -> listOf(chosen.value)
                is Outcome.Failure -> emptyList()
            }
        }
        val candidates = resolveAll()
            .filter { it.capabilities.satisfies(requirements) }
            .filter { role !in CHAT_ROLES || it.route.role == null || it.route.role in CHAT_ROLES }
        if (candidates.isEmpty()) return emptyList()
        val ordered = mutableListOf<ResolvedRoute>()
        val seen = mutableSetOf<RouteId>()
        fun addUnique(r: ResolvedRoute?) {
            if (r != null && seen.add(r.route.id)) ordered += r
        }
        spaceDefaultRouteId?.let { id -> addUnique(candidates.firstOrNull { it.route.id == id }) }
        candidates.filter { it.route.role == role }.sortedBy { it.route.priority }.forEach(::addUnique)
        if (autoCheapest) {
            candidates.sortedWith(compareBy<ResolvedRoute> { it.pricing?.rankingScore ?: Long.MAX_VALUE }.thenBy { it.route.priority })
                .forEach(::addUnique)
        } else {
            candidates.sortedBy { it.route.priority }.forEach(::addUnique)
        }
        return ordered
    }

    /**
     * [resolved] with its model replaced by [modelId] on the same account, with that model's catalog capabilities and
     * price (none when the catalog does not list it). Used for a background call that needs a faster model than the
     * route's own, such as the T1 planner, so its usage is still priced correctly.
     */
    override fun withModel(resolved: ResolvedRoute, modelId: String): ResolvedRoute {
        val entry = catalog.lookup(resolved.account.dialect, modelId)
        return resolved.copy(
            route = resolved.route.copy(modelId = modelId, displayName = entry?.displayName ?: modelId, capabilityOverrides = CapabilityOverrides()),
            capabilities = entry?.capabilities ?: CapabilitySet(),
            pricing = entry?.pricing,
        )
    }

    private fun unusableReason(id: RouteId): String {
        val route = routes.getCached(id) ?: return "route removed"
        val account = accounts.getCached(route.accountId) ?: return "account removed"
        return when {
            !account.enabled -> "account disabled"
            !route.enabled -> "route disabled"
            else -> "route unavailable"
        }
    }

    companion object {
        /** Detail prefix of the failure returned when the user's explicit route can't be used. */
        const val SELECTED_ROUTE_UNAVAILABLE: String = "selected_route_unavailable"

        /** Roles that answer chat turns; routes kept for any other role are never their fallback. */
        private val CHAT_ROLES = setOf(ModelRole.MAIN, ModelRole.FAST)

        fun isSelectedRouteUnavailable(error: KiraError): Boolean =
            error is KiraError.ProviderUnavailable && error.detail?.startsWith(SELECTED_ROUTE_UNAVAILABLE) == true
    }
}

/**
 * True only for loopback, RFC 1918 private LAN, IPv6 ULA (`fc00::/7`), `localhost`, or `.local` mDNS hosts
 * (Issue #22). Public remote hosts and cloud metadata link-local addresses (`169.254.169.254`) return false.
 */
fun isLocalOrPrivateHost(host: String): Boolean {
    val clean = host.trim().lowercase().removePrefix("[").removeSuffix("]")
    if (clean == "localhost" || clean.endsWith(".localhost") || clean.endsWith(".local")) return true
    val ip = IpAddress.parse(clean) ?: return false
    return when (AddressClassifier.classify(ip)) {
        AddressClass.LOOPBACK, AddressClass.PRIVATE, AddressClass.UNIQUE_LOCAL -> true
        else -> false
    }
}

/** Recomputes [DestinationPolicy] entries whenever provider accounts (plus static/extra destinations) change. */
fun syncProviderDestinations(
    policy: DestinationPolicy,
    accounts: AccountRepository,
    extra: Collection<AllowedDestination> = emptyList(),
) {
    val entries = accounts.allowedDestinations() + extra
    val purposes = buildSet {
        add(EgressPurpose.PROVIDER)
        add(EgressPurpose.VOICE)
        extra.forEach { addAll(it.purposes) }
    }
    policy.replaceForPurposes(purposes, entries)
}

private inline fun <T> runCatchingOutcome(block: () -> T): Outcome<T> = try {
    Outcome.Success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: IllegalArgumentException) {
    Outcome.Failure(KiraError.InvalidRequest(e.message))
} catch (e: IllegalStateException) {
    Outcome.Failure(KiraError.InvalidRequest(e.message))
} catch (e: Exception) {
    Outcome.Failure(KiraError.Storage(e::class.simpleName))
}
