package dev.kira.ui.chat

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class ModelRowTagTest {
    private fun row(status: ModelStatusUi?) = ModelOptionUi(key = "k-$status", title = "gpt-4o-mini", modelId = "gpt-4o-mini", accountLabel = null, status = status)

    @Test fun aCatalogCardAndARouteForTheSameModelHaveDifferentTags() {
        val card = modelRowTag(row(ModelStatusUi.SET_UP))
        val route = modelRowTag(row(null))
        assertEquals("picker.catalog.gpt-4o-mini", card)
        assertEquals("picker.model.gpt-4o-mini", route)
        assertNotEquals(card, route)
    }

    @Test fun rowsThatAreRoutesOrListedModelsKeepTheModelTag() {
        for (status in ModelStatusUi.entries - ModelStatusUi.SET_UP) {
            assertEquals("picker.model.gpt-4o-mini", modelRowTag(row(status)), "status $status")
        }
    }
}
