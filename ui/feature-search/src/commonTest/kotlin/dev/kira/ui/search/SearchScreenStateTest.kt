package dev.kira.ui.search

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class SearchScreenStateTest {
    @Test fun searchStateTracksQueryFiltersAndHits() {
        val initial = SearchScreenState()
        assertEquals("", initial.query)
        assertNull(initial.roleFilter)
        assertFalse(initial.hasAttachmentOnly)

        val filtered = initial.copy(
            query = "القاهرة",
            roleFilter = "user",
            hasAttachmentOnly = true,
            hits = listOf(SearchHitUi("m1", "c1", "Travel", "user", "رحلة القاهرة")),
        )
        assertEquals(1, filtered.hits.size)
        assertEquals("user", filtered.roleFilter)
    }
}
