package dev.kira.core.database

import dev.kira.core.database.db.Budget
import dev.kira.core.database.db.Usage_record
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Usage records and spending budgets in the encrypted store (T-R1-PROV-07). */
class UsageRepository internal constructor(private val store: KiraStore) {
    fun record(
        spaceId: String,
        chatId: String?,
        runId: String?,
        accountId: String,
        routeId: String,
        modelId: String,
        tokensIn: Long,
        tokensCached: Long,
        tokensCacheWrite: Long,
        tokensOut: Long,
        audioInSeconds: Double,
        audioOutSeconds: Double,
        costMicros: Long,
        estimated: Boolean,
        priceVersion: String,
        atMillis: Long? = null,
        triggerMessageId: String? = null,
        purpose: String = "chat",
        tokensReasoning: Long = 0L,
        latencyMs: Long = 0L,
    ): Usage_record = if (purpose == "chat") {
        store.write {
            insertUsageLocked(
                spaceId, chatId, runId, accountId, routeId, modelId,
                tokensIn, tokensCached, tokensCacheWrite, tokensOut,
                audioInSeconds, audioOutSeconds, costMicros, estimated, priceVersion,
                atMillis, triggerMessageId, purpose, tokensReasoning, latencyMs,
            )
        }
    } else {
        store.writeQuiet {
            insertUsageLocked(
                spaceId, chatId, runId, accountId, routeId, modelId,
                tokensIn, tokensCached, tokensCacheWrite, tokensOut,
                audioInSeconds, audioOutSeconds, costMicros, estimated, priceVersion,
                atMillis, triggerMessageId, purpose, tokensReasoning, latencyMs,
            )
        }
    }

    private fun WriteScope.insertUsageLocked(
        spaceId: String,
        chatId: String?,
        runId: String?,
        accountId: String,
        routeId: String,
        modelId: String,
        tokensIn: Long,
        tokensCached: Long,
        tokensCacheWrite: Long,
        tokensOut: Long,
        audioInSeconds: Double,
        audioOutSeconds: Double,
        costMicros: Long,
        estimated: Boolean,
        priceVersion: String,
        atMillis: Long?,
        triggerMessageId: String?,
        purpose: String,
        tokensReasoning: Long,
        latencyMs: Long,
    ): Usage_record {
        val id = newId()
        val ts = atMillis ?: now
        db.usageQueries.insertUsage(
            id = id,
            space_id = spaceId,
            chat_id = chatId,
            run_id = runId,
            account_id = accountId,
            route_id = routeId,
            model_id = modelId,
            tokens_in = tokensIn,
            tokens_cached = tokensCached,
            tokens_cache_write = tokensCacheWrite,
            tokens_out = tokensOut,
            audio_in_seconds = audioInSeconds,
            audio_out_seconds = audioOutSeconds,
            cost_micros = costMicros,
            estimated = if (estimated) 1L else 0L,
            price_version = priceVersion,
            now = ts,
            lineage_id = identity.lineageId,
            epoch = identity.epoch,
            trigger_message_id = triggerMessageId,
            purpose = purpose,
            tokens_reasoning = tokensReasoning,
            latency_ms = latencyMs,
        )
        event(spaceId, "usage_record", id, "create", buildJsonObject {
            put("account_id", accountId)
            put("route_id", routeId)
            put("purpose", purpose)
            put("cost_micros", costMicros)
            put("estimated", estimated)
        })
        return db.usageQueries.listUsageSince(ts).executeAsList().first { it.id == id }
    }

    fun listSince(sinceMillis: Long): List<Usage_record> =
        store.db.usageQueries.listUsageSince(sinceMillis).executeAsList()

    fun forChat(chatId: String): List<Usage_record> =
        store.db.usageQueries.listUsageForChat(chatId).executeAsList()

    fun forTrigger(triggerMessageId: String): List<Usage_record> =
        store.db.usageQueries.listUsageForTrigger(triggerMessageId).executeAsList()

    fun totalCostSince(sinceMillis: Long, accountId: String? = null): Long = if (accountId == null) {
        store.db.usageQueries.sumCostSinceGlobal(sinceMillis).executeAsOne()
    } else {
        store.db.usageQueries.sumCostSinceForAccount(account_id = accountId, since = sinceMillis).executeAsOne()
    }

    fun createBudget(
        accountId: String?,
        periodKind: String = "monthly",
        limitMicros: Long,
        warnPercent: Int = 80,
        blockOnExceed: Boolean = false,
    ): Budget = store.write {
        require(limitMicros > 0) { "budget limit must be positive" }
        require(warnPercent in 1..100) { "warnPercent must be 1..100" }
        require(periodKind == "monthly" || periodKind == "daily") { "periodKind must be monthly or daily" }
        val id = newId()
        db.usageQueries.insertBudget(
            id = id,
            account_id = accountId,
            period_kind = periodKind,
            limit_micros = limitMicros,
            warn_percent = warnPercent.toLong(),
            block_on_exceed = if (blockOnExceed) 1L else 0L,
            now = now,
            lineage_id = identity.lineageId,
            epoch = identity.epoch,
        )
        event(ProviderRepository.GLOBAL_SPACE, "budget", id, "create", buildJsonObject {
            put("account_id", accountId)
            put("period_kind", periodKind)
            put("limit_micros", limitMicros)
            put("block_on_exceed", blockOnExceed)
        })
        db.usageQueries.listBudgets().executeAsList().first { it.id == id }
    }

    fun listBudgets(): List<Budget> = store.db.usageQueries.listBudgets().executeAsList()

    fun deleteBudget(id: String) = store.write {
        db.usageQueries.deleteBudget(id)
        event(ProviderRepository.GLOBAL_SPACE, "budget", id, "delete")
    }
}
