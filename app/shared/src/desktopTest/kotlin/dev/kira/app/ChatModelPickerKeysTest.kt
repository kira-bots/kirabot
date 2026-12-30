package dev.kira.app

import dev.kira.core.model.RouteId
import dev.kira.domain.providers.ModelAvailability
import dev.kira.domain.providers.ModelSource
import dev.kira.domain.providers.PickerModel
import dev.kira.domain.providers.PriceTier
import dev.kira.domain.providers.ProviderFamily
import kotlin.test.Test
import kotlin.test.assertEquals

class ChatModelPickerKeysTest {
    @Test
    fun duplicateRoutesAndKeysAreRemovedBeforeNumberingCollidingSuffixes() {
        val rows = listOf("#1", "#2", "#3", "#3").mapIndexed { index, suffix ->
            PickerModel(
                key = "k$index", family = ProviderFamily.GEMINI, modelId = "gemini-3.5-flash-lite",
                displayName = "Flash Lite", accountId = null, accountLabel = "Gemini $suffix",
                routeId = RouteId("r$index"), role = null, source = ModelSource.ROUTE,
                availability = ModelAvailability.READY, capabilities = null, pricing = null,
                priceTier = PriceTier.UNKNOWN, deprecatedAt = null,
            )
        }
        val duplicates = listOf(rows.first().copy(key = "alias"), rows.last().copy(routeId = null))
        val group = distinctModelGroups(rows + duplicates, rows.last().routeId).single()
        assertEquals(rows, group)
        val numbered = listOf("#1" to "k0", "#2" to "k1", "#3" to "k2", "#4" to "k3")
        assertEquals(numbered, alternateKeyLabels(group))
        assertEquals(numbered, alternateKeyLabels(group.take(3) + group.last().copy(accountLabel = null)))
        assertEquals(listOf("#2" to "k1", "#3" to "k2"), alternateKeyLabels(group.slice(1..2)))
    }
}
