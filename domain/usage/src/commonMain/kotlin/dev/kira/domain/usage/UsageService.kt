package dev.kira.domain.usage

import dev.kira.core.common.KiraClock
import dev.kira.core.database.KiraStore
import dev.kira.core.database.OutboxHandler
import dev.kira.core.database.outboxHandler
import dev.kira.core.database.storeDispatcher
import dev.kira.core.model.ChatId
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.model.ProviderAccountId
import dev.kira.core.model.RouteId
import dev.kira.core.model.RunId
import dev.kira.core.model.SpaceId
import dev.kira.domain.providers.ModelCatalogLookup
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.ModelPricing
import dev.kira.domain.providers.TokenUsage
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.roundToLong

data class CostCalculation(
    val costMicros: Long,
    val estimated: Boolean,
    val priceVersion: String,
)

/**
 * Exact integer micro-dollar cost calculation (T-R1-PROV-07, architecture §7.5, AT-COST-01).
 * 1 USD = 1_000_000 micros. Audio is counted in seconds against per-minute catalog rates.
 */
object CostCalculator {
    private const val ONE_MILLION = 1_000_000L
    internal const val DEFAULT_GENERATED_IMAGE_MICROS = 39_000L

    fun calculate(
        usage: TokenUsage?,
        pricing: ModelPricing?,
        priceVersion: String,
        priceStale: Boolean = false,
    ): CostCalculation {
        if (usage == null || pricing == null) {
            val fallbackImageCost = (usage?.generatedImageCount ?: 0).coerceAtLeast(0).toLong() * DEFAULT_GENERATED_IMAGE_MICROS
            return CostCalculation(costMicros = fallbackImageCost, estimated = true, priceVersion = priceVersion)
        }
        val uncachedIn = maxOf(0L, usage.inputTokens - usage.cachedInputTokens)
        val tokenCost =
            mulDivRound(uncachedIn, pricing.inputMicrosPerMillion, ONE_MILLION) +
                mulDivRound(usage.cachedInputTokens, pricing.cachedInputMicrosPerMillion, ONE_MILLION) +
                mulDivRound(usage.cacheWriteTokens, pricing.cacheWriteMicrosPerMillion, ONE_MILLION) +
                mulDivRound(usage.outputTokens, pricing.outputMicrosPerMillion, ONE_MILLION)
        val audioCost =
            ((usage.audioInputSeconds / 60.0) * pricing.audioInputMicrosPerMinute).roundToLong() +
                ((usage.audioOutputSeconds / 60.0) * pricing.audioOutputMicrosPerMinute).roundToLong()
        val imgCount = usage.generatedImageCount.coerceAtLeast(0).toLong()
        val imageCost = if (imgCount > 0L) {
            val perImg = pricing.imageOutputMicrosPerImage.takeIf { it > 0L } ?: DEFAULT_GENERATED_IMAGE_MICROS
            if (tokenCost >= imgCount * perImg / 2L) 0L else imgCount * perImg
        } else {
            0L
        }
        return CostCalculation(
            costMicros = maxOf(0L, tokenCost + audioCost + imageCost),
            estimated = priceStale || (imgCount > 0L && pricing.imageOutputMicrosPerImage <= 0L),
            priceVersion = priceVersion,
        )
    }

    /** Pre-call conservative upper-bound estimate used by [BudgetGuard] (AT-COST-02). */
    fun estimateMaxCostMicros(
        estimatedInputTokens: Long,
        maxOutputTokens: Long,
        pricing: ModelPricing?,
    ): Long {
        if (pricing == null) return 0L
        return mulDivRound(maxOf(0L, estimatedInputTokens), pricing.inputMicrosPerMillion, ONE_MILLION) +
            mulDivRound(maxOf(0L, maxOutputTokens), pricing.outputMicrosPerMillion, ONE_MILLION)
    }

    private fun mulDivRound(count: Long, ratePerMillion: Long, denom: Long): Long {
        if (count <= 0L || ratePerMillion <= 0L) return 0L
        // Split to avoid Long overflow when count * ratePerMillion exceeds Long.MAX_VALUE
        val whole = (count / denom) * ratePerMillion
        val rem = ((count % denom) * ratePerMillion + denom / 2) / denom
        return whole + rem
    }
}

enum class BudgetPeriod(val wire: String, val windowMillis: Long) {
    DAILY("daily", 24L * 60 * 60 * 1000),
    MONTHLY("monthly", 30L * 24 * 60 * 60 * 1000),
}

data class SpendingBudget(
    val id: String,
    val accountId: ProviderAccountId?,
    val period: BudgetPeriod,
    val limitMicros: Long,
    val warnPercent: Int,
    val blockOnExceed: Boolean,
)

sealed interface BudgetCheck {
    data object Allowed : BudgetCheck

    data class Warn(val budget: SpendingBudget, val spentMicros: Long, val projectedMicros: Long) : BudgetCheck

    data class Blocked(val budget: SpendingBudget, val spentMicros: Long, val projectedMicros: Long) : BudgetCheck
}

/** Evaluates spending budgets before a model call (AT-COST-02). */
fun interface BudgetChecker {
    fun evaluate(accountId: ProviderAccountId, estimatedCallMicros: Long): BudgetCheck
}

/** Evaluates configured spending budgets before each model call (AT-COST-02). */
class BudgetGuard(
    private val store: KiraStore,
    private val clock: KiraClock = KiraClock.System,
) : BudgetChecker {
    override fun evaluate(accountId: ProviderAccountId, estimatedCallMicros: Long): BudgetCheck {
        val now = clock.nowMillis()
        val budgets = store.usage.listBudgets()
            .filter { it.account_id == null || it.account_id == accountId.value }
            .map { row ->
                SpendingBudget(
                    id = row.id,
                    accountId = row.account_id?.let(::ProviderAccountId),
                    period = if (row.period_kind == "daily") BudgetPeriod.DAILY else BudgetPeriod.MONTHLY,
                    limitMicros = row.limit_micros,
                    warnPercent = row.warn_percent.toInt(),
                    blockOnExceed = row.block_on_exceed != 0L,
                )
            }
        var warning: BudgetCheck.Warn? = null
        for (budget in budgets) {
            val since = now - budget.period.windowMillis
            val spent = store.usage.totalCostSince(since, budget.accountId?.value)
            val projected = spent + maxOf(0L, estimatedCallMicros)
            if (projected > budget.limitMicros && budget.blockOnExceed) {
                return BudgetCheck.Blocked(budget, spent, projected)
            }
            val warnThreshold = (budget.limitMicros * budget.warnPercent) / 100
            if (projected >= warnThreshold && warning == null) {
                warning = BudgetCheck.Warn(budget, spent, projected)
            }
        }
        return warning ?: BudgetCheck.Allowed
    }
}

@Serializable
data class UsageRecordPayload(
    val spaceId: String,
    val chatId: String? = null,
    val runId: String? = null,
    val accountId: String,
    val routeId: String,
    val dialect: String,
    val modelId: String,
    val tokensIn: Long = 0,
    val tokensCached: Long = 0,
    val tokensCacheWrite: Long = 0,
    val tokensOut: Long = 0,
    val tokensReasoning: Long = 0,
    val audioInSeconds: Double = 0.0,
    val audioOutSeconds: Double = 0.0,
    val generatedImageCount: Int = 0,
    val usageMissing: Boolean = false,
    val atMillis: Long,
    val triggerMessageId: String? = null,
    val purpose: String = "chat",
    val latencyMs: Long = 0L,
    val costMicrosOverride: Long? = null,
)

data class UsageSummary(
    val totalCalls: Int,
    val tokensIn: Long,
    val tokensCached: Long,
    val tokensOut: Long,
    val audioSeconds: Double,
    val costMicros: Long,
    val hasEstimates: Boolean,
)

/** Queues provider token/audio usage records without coupling callers to the usage ledger service. */
interface UsageRecorder {
    suspend fun enqueueRecord(
        dedupeKey: String,
        spaceId: SpaceId,
        chatId: ChatId?,
        runId: RunId?,
        accountId: ProviderAccountId,
        routeId: RouteId,
        dialect: Dialect,
        modelId: String,
        usage: TokenUsage?,
        triggerMessageId: String? = null,
        purpose: String = "chat",
        latencyMs: Long = 0L,
        costMicrosOverride: Long? = null,
    ): Outcome<Boolean>
}

/**
 * Records provider usage asynchronously via the outbox (`usage.record`) or synchronously,
 * and computes aggregates for settings and cost meters (T-R1-PROV-07, AT-PROV-05, AT-LIVE-05).
 */
class UsageService(
    private val store: KiraStore,
    private val catalog: ModelCatalogLookup,
    private val clock: KiraClock = KiraClock.System,
    private val dispatcher: CoroutineDispatcher = storeDispatcher,
) : UsageRecorder {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** Queues an idempotent outbox job so recording stays off the streaming hot path. */
    override suspend fun enqueueRecord(
        dedupeKey: String,
        spaceId: SpaceId,
        chatId: ChatId?,
        runId: RunId?,
        accountId: ProviderAccountId,
        routeId: RouteId,
        dialect: Dialect,
        modelId: String,
        usage: TokenUsage?,
        triggerMessageId: String?,
        purpose: String,
        latencyMs: Long,
        costMicrosOverride: Long?,
    ): Outcome<Boolean> = withContext(dispatcher) {
        try {
            val payload = UsageRecordPayload(
                spaceId = spaceId.value,
                chatId = chatId?.value,
                runId = runId?.value,
                accountId = accountId.value,
                routeId = routeId.value,
                dialect = dialect.wire,
                modelId = modelId,
                tokensIn = usage?.inputTokens ?: 0L,
                tokensCached = usage?.cachedInputTokens ?: 0L,
                tokensCacheWrite = usage?.cacheWriteTokens ?: 0L,
                tokensOut = usage?.outputTokens ?: 0L,
                tokensReasoning = usage?.reasoningTokens ?: 0L,
                audioInSeconds = usage?.audioInputSeconds ?: 0.0,
                audioOutSeconds = usage?.audioOutputSeconds ?: 0.0,
                generatedImageCount = usage?.generatedImageCount ?: 0,
                usageMissing = usage == null,
                atMillis = clock.nowMillis(),
                triggerMessageId = triggerMessageId,
                purpose = purpose,
                latencyMs = latencyMs,
                costMicrosOverride = costMicrosOverride,
            )
            val enqueued = store.write {
                enqueue(OUTBOX_KIND, "$OUTBOX_KIND:$dedupeKey", json.encodeToString(payload))
            }
            Outcome.Success(enqueued)
        } catch (e: Exception) {
            Outcome.Failure(KiraError.Storage(e::class.simpleName))
        }
    }

    /** Records usage immediately into the store and returns the calculated cost. */
    fun recordNow(payload: UsageRecordPayload): CostCalculation {
        val dialect = Dialect.entries.firstOrNull { it.wire == payload.dialect }
        val entry = dialect?.let { catalog.lookup(it, payload.modelId) }
        val usage = if (payload.usageMissing) {
            null
        } else {
            TokenUsage(
                inputTokens = payload.tokensIn,
                cachedInputTokens = payload.tokensCached,
                cacheWriteTokens = payload.tokensCacheWrite,
                outputTokens = payload.tokensOut,
                reasoningTokens = payload.tokensReasoning,
                audioInputSeconds = payload.audioInSeconds,
                audioOutputSeconds = payload.audioOutSeconds,
                generatedImageCount = payload.generatedImageCount,
            )
        }
        val baseCalc = CostCalculator.calculate(
            usage = usage,
            pricing = entry?.pricing,
            priceVersion = catalog.current.version,
            priceStale = catalog.isPriceStale(payload.atMillis),
        )
        val calc = if (payload.costMicrosOverride != null && payload.costMicrosOverride > 0L) {
            baseCalc.copy(costMicros = payload.costMicrosOverride, estimated = false)
        } else {
            baseCalc
        }
        store.usage.record(
            spaceId = payload.spaceId,
            chatId = payload.chatId,
            runId = payload.runId,
            accountId = payload.accountId,
            routeId = payload.routeId,
            modelId = payload.modelId,
            tokensIn = payload.tokensIn,
            tokensCached = payload.tokensCached,
            tokensCacheWrite = payload.tokensCacheWrite,
            tokensOut = payload.tokensOut,
            audioInSeconds = payload.audioInSeconds,
            audioOutSeconds = payload.audioOutSeconds,
            costMicros = calc.costMicros,
            estimated = calc.estimated,
            priceVersion = calc.priceVersion,
            atMillis = payload.atMillis,
            triggerMessageId = payload.triggerMessageId,
            purpose = payload.purpose,
            tokensReasoning = payload.tokensReasoning,
            latencyMs = payload.latencyMs,
        )
        return calc
    }

    fun outboxHandler(): Pair<String, OutboxHandler> = OUTBOX_KIND to outboxHandler { job ->
        val payload = json.decodeFromString<UsageRecordPayload>(job.payload)
        recordNow(payload)
    }

    fun aggregateSince(sinceMillis: Long, accountId: ProviderAccountId? = null): UsageSummary {
        val rows = store.usage.listSince(sinceMillis)
            .let { list -> if (accountId == null) list else list.filter { it.account_id == accountId.value } }
        return UsageSummary(
            totalCalls = rows.size,
            tokensIn = rows.sumOf { it.tokens_in },
            tokensCached = rows.sumOf { it.tokens_cached },
            tokensOut = rows.sumOf { it.tokens_out },
            audioSeconds = rows.sumOf { it.audio_in_seconds + it.audio_out_seconds },
            costMicros = rows.sumOf { it.cost_micros },
            hasEstimates = rows.any { it.estimated != 0L },
        )
    }

    companion object {
        const val OUTBOX_KIND = "usage.record"
    }
}
