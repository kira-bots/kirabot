package dev.kira.app

import dev.kira.app.di.isolatedKira
import dev.kira.core.testing.InMemorySecretStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Issue #111: each keystroke in Search ran the full-text query and one chat lookup per hit before the field showed
 * the new text. The query is now published at once, the search runs on the store dispatcher, and only results for
 * the query, filters and space still on screen are shown.
 */
class SearchFlowTest {
    @Test fun typingIsPublishedAtOnceAndOnlyTheLatestQuerysResultsAreShown() = runBlocking {
        val dir = Files.createTempDirectory("kira-search-flow").toFile().apply { deleteOnExit() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = KiraAppController(isolatedKira(testPlatform(dir, InMemorySecretStore())).koin, scope)
        try {
            withTimeout(60_000) {
                val rt = assertNotNull(controller.start())
                val space = rt.store.spaces.list().first().id
                val fruit = rt.store.chats.create(space, "Fruit plans")
                val trip = rt.store.chats.create(space, "Trip notes")
                repeat(3) { rt.store.messages.insertUserMessage(fruit.id, "p-$it", "Buy papaya number $it") }
                rt.store.messages.insertUserMessage(trip.id, "p-trip", "A papaya stand near the hotel")
                rt.store.messages.insertUserMessage(trip.id, "m-trip", "Mango juice at the airport")

                // The field shows the text as soon as the call returns; the search finishes on its own.
                val papaya = assertNotNull(controller.updateSearch(query = "papaya"))
                assertEquals("papaya", controller.ui.value.search.query)
                papaya.join()
                val hits = controller.ui.value.search.hits
                assertEquals(4, hits.size)
                assertEquals(setOf("Fruit plans", "Trip notes"), hits.map { it.chatTitle }.toSet(), "each hit carries its chat's title")

                // A newer query replaces one in flight: whichever finishes first, only mango's results are shown.
                val stale = controller.updateSearch(query = "papaya number")
                val latest = assertNotNull(controller.updateSearch(query = "mango"))
                stale?.join()
                latest.join()
                assertEquals("mango", controller.ui.value.search.query)
                assertEquals(listOf("Trip notes"), controller.ui.value.search.hits.map { it.chatTitle })
                assertTrue(controller.ui.value.search.hits.single().snippet.contains("ango", ignoreCase = true))

                // A filter change searches again with the filter; clearing the field clears the results at once.
                assertNotNull(controller.updateSearch(roleFilter = "assistant")).join()
                assertEquals(emptyList(), controller.ui.value.search.hits)
                assertNull(controller.updateSearch(query = ""))
                assertEquals(emptyList(), controller.ui.value.search.hits)
            }
        } finally {
            controller.shutdown()
            scope.cancel()
        }
    }
}
