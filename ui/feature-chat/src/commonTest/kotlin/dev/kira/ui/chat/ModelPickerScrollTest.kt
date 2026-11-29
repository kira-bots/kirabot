package dev.kira.ui.chat

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The picker opens scrolled to the manual choice; its lazy-list index must match the rows the sheet emits. */
class ModelPickerScrollTest {
    private fun model(id: String, selected: Boolean = false) = ModelOptionUi(id, id, id, accountLabel = null, selected = selected)

    @Test fun indexCountsHeadersEmptyLinesAndModels() {
        val sections = listOf(
            ModelSectionUi("openai", "OpenAI", configured = false, models = listOf(model("a"), model("b"))),
            ModelSectionUi("anthropic", "Anthropic", configured = false),
            ModelSectionUi("compatible", null, configured = true, models = listOf(model("alpha"), model("beta", selected = true))),
        )
        // openai header 0, a 1, b 2; anthropic header 3, empty line 4; compatible header 5, alpha 6, beta 7.
        assertEquals(7, selectedModelIndex(sections))
    }

    @Test fun autoOrNoVisibleSelectionGivesNoIndex() {
        assertNull(selectedModelIndex(listOf(ModelSectionUi("openai", "OpenAI", configured = true, models = listOf(model("a"))))))
        assertNull(selectedModelIndex(emptyList()))
    }
}
