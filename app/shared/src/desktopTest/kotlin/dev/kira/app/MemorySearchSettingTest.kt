package dev.kira.app

import dev.kira.app.di.isolatedKira
import dev.kira.core.database.StoreSession
import dev.kira.core.model.Outcome
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.providers.AuthKind
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.ModelRole
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Settings → "Search memories by meaning" (T-R1-MEM-04). The switch names the provider before it is on, adds the
 * embedding route only when the user turns it on, and removes it when they turn it off. Chat routing never falls
 * back to the embedding model, though the app creates no Fast route and the embedding model is the cheapest.
 */
class MemorySearchSettingTest {
    @Test fun theSwitchNamesTheProviderAndAddsOrRemovesOnlyTheEmbeddingRoute() = runBlocking {
        val directory = Files.createTempDirectory("kira-memory-search").toFile().apply { deleteOnExit() }
        val koin = isolatedKira(testPlatform(directory, InMemorySecretStore())).koin
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = KiraAppController(koin, scope)
        try {
            // KiraApp starts the controller when it first composes; this test drives the controller alone.
            val rt = assertNotNull(withTimeout(20_000) { controller.start() }, "the store opens")
            assertEquals(null, controller.ui.value.settings.memorySearchProvider, "no provider that can embed: no switch")

            val account = (rt.accounts.addAccount("OpenAI", Dialect.OPENAI_RESPONSES, AuthKind.API_KEY, "https://api.openai.com", "test-key") as Outcome.Success).value
            val main = (rt.routes.addRoute(account.id, "gpt-4o-mini", role = ModelRole.MAIN) as Outcome.Success).value
            controller.refreshAll()
            assertEquals("OpenAI", controller.ui.value.settings.memorySearchProvider, "the switch names who would receive the memories")
            assertFalse(controller.ui.value.settings.memorySearchOn, "off until the user turns it on")
            assertTrue(rt.routes.listCached().none { it.role == ModelRole.EMBEDDINGS })

            controller.setMemorySearchEnabled(true)
            withTimeout(10_000) { controller.ui.first { it.settings.memorySearchOn } }
            val embedding = rt.routes.listCached().single { it.role == ModelRole.EMBEDDINGS }
            assertEquals("text-embedding-3-small", embedding.modelId)
            assertEquals(account.id, embedding.accountId)
            for (role in listOf(ModelRole.MAIN, ModelRole.FAST)) {
                for (cheapest in listOf(false, true)) {
                    val chosen = (rt.routeSelector.select(role, autoCheapest = cheapest) as Outcome.Success).value.route.id
                    assertEquals(main.id, chosen, "$role (cheapest $cheapest) must not use the embedding model")
                }
            }

            controller.setMemorySearchEnabled(false)
            withTimeout(10_000) { controller.ui.first { !it.settings.memorySearchOn } }
            assertTrue(rt.routes.listCached().none { it.role == ModelRole.EMBEDDINGS })
            assertEquals("OpenAI", controller.ui.value.settings.memorySearchProvider)
        } finally {
            scope.coroutineContext.job.cancelAndJoin()
            koin.get<StoreSession>().close()
        }
    }
}
