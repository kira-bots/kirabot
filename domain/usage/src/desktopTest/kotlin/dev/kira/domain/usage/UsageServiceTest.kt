package dev.kira.domain.usage

import dev.kira.core.common.KiraClock
import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStore
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.OutboxWorker
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.model.ChatId
import dev.kira.core.model.Outcome
import dev.kira.core.model.ProviderAccountId
import dev.kira.core.model.RouteId
import dev.kira.core.model.SpaceId
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.providers.BundledCatalog
import dev.kira.domain.providers.CatalogService
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.ModelPricing
import dev.kira.domain.providers.TokenUsage
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Cost calculation, budget warnings/blocks and async outbox usage accounting (T-R1-PROV-07, AT-COST-01/02). */
class UsageServiceTest {
    private suspend fun withStore(now: Long, block: suspend (KiraStore) -> Unit) {
        val dir = Files.createTempDirectory("kira-usage-test").toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test", clock = { now })
        val opened = opener.open() as StoreOpenResult.Opened
        try {
            block(opened.store)
        } finally {
            opened.store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun computesExactMicroDollarCostsForTokensCacheAndAudio() {
        val pricing = ModelPricing(
            inputMicrosPerMillion = 2_000_000, // $2 / 1M
            cachedInputMicrosPerMillion = 500_000, // $0.50 / 1M
            cacheWriteMicrosPerMillion = 2_500_000, // $2.50 / 1M
            outputMicrosPerMillion = 8_000_000, // $8 / 1M
            audioInputMicrosPerMinute = 10_000, // $0.01 / min
            audioOutputMicrosPerMinute = 20_000, // $0.02 / min
        )
        // 1M total input (500k cached + 500k uncached) + 100k cache write + 250k output + 30s audio in + 60s audio out
        // = $1.00 + $0.25 + $0.25 + $2.00 + $0.005 + $0.02 = $3.525 = 3_525_000 micros
        val usage = TokenUsage(
            inputTokens = 1_000_000,
            cachedInputTokens = 500_000,
            cacheWriteTokens = 100_000,
            outputTokens = 250_000,
            audioInputSeconds = 30.0,
            audioOutputSeconds = 60.0,
        )
        val calc = CostCalculator.calculate(usage, pricing, "v1", priceStale = false)
        assertEquals(3_525_000L, calc.costMicros)
        assertFalse(calc.estimated)

        // Missing usage is flagged as estimated
        val missing = CostCalculator.calculate(null, pricing, "v1")
        assertTrue(missing.estimated)
        assertEquals(0L, missing.costMicros)
    }

    /**
     * The live suite's models are priced from the bundled catalog. The usage is the 20-turn live benchmark's total
     * (run 46486477875), which was recorded at $0 as an estimate before these entries existed:
     * 5,195 uncached × $0.15 + 66,176 cached × $0.075 + 5,670 output × $0.60 per 1M = 779 + 4,963 + 3,402 micros.
     */
    @Test fun liveSuiteModelsArePricedFromTheBundledCatalog() {
        val catalog = CatalogService(pinnedPublicKey = null)
        val usage = TokenUsage(inputTokens = 71_371, cachedInputTokens = 66_176, outputTokens = 5_670)
        val mini = catalog.lookup(Dialect.OPENAI_RESPONSES, "gpt-4o-mini")?.pricing
        val calc = CostCalculator.calculate(usage, mini, BundledCatalog.default.version)
        assertEquals(9_144L, calc.costMicros)
        assertFalse(calc.estimated)

        val nano = catalog.lookup(Dialect.OPENAI_RESPONSES, "gpt-5-nano")?.pricing
        // 5,195 × $0.05 + 66,176 × $0.005 + 5,670 × $0.40 per 1M = 260 + 331 + 2,268 micros.
        assertEquals(2_859L, CostCalculator.calculate(usage, nano, BundledCatalog.default.version).costMicros)
    }

    @Test fun outboxUsageRecordingAndBudgetGuardWarnAndBlock() = runTest {
        val now = BundledCatalog.GENERATED_AT_MILLIS + 10_000L
        withStore(now) { store ->
            val clock = KiraClock { now }
            val catalog = CatalogService(pinnedPublicKey = null, clock = clock)
            val usageService = UsageService(store, catalog, clock)
            val guard = BudgetGuard(store, clock)
            val worker = OutboxWorker(store, mapOf(usageService.outboxHandler()))

            val accountId = ProviderAccountId("acc-openai")
            store.usage.createBudget(accountId = accountId.value, periodKind = "monthly", limitMicros = 1_000_000L, warnPercent = 80, blockOnExceed = true)

            // Under threshold -> Allowed
            assertEquals(BudgetCheck.Allowed, guard.evaluate(accountId, estimatedCallMicros = 500_000L))

            // Record 500k input + 50k output on gpt-4.1 => 500k*$2/1M ($1.00? wait: 250k*$2/1M = $0.50 + 37.5k*$8/1M = $0.30 => $0.80 = 800_000 micros)
            val enqueued = usageService.enqueueRecord(
                dedupeKey = "call-1",
                spaceId = SpaceId("space-1"),
                chatId = ChatId("chat-1"),
                runId = null,
                accountId = accountId,
                routeId = RouteId("route-1"),
                dialect = Dialect.OPENAI_RESPONSES,
                modelId = "gpt-4.1",
                usage = TokenUsage(inputTokens = 250_000, outputTokens = 37_500),
            )
            assertIs<Outcome.Success<Boolean>>(enqueued)
            assertTrue(enqueued.value)
            assertEquals(1, worker.drain())

            val summary = usageService.aggregateSince(now - 60_000L, accountId)
            assertEquals(1, summary.totalCalls)
            assertEquals(800_000L, summary.costMicros)
            assertFalse(summary.hasEstimates)

            // 800k + 100k = 900k >= 80% warn, <= 1M limit -> Warn
            val warn = guard.evaluate(accountId, estimatedCallMicros = 100_000L)
            assertIs<BudgetCheck.Warn>(warn)

            // 800k + 250k = 1.05M > 1M limit with blockOnExceed -> Blocked
            val blocked = guard.evaluate(accountId, estimatedCallMicros = 250_000L)
            assertIs<BudgetCheck.Blocked>(blocked)
        }
    }
}
