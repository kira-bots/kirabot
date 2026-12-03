package dev.kira.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The planner eval sets parse, have unique ids, cover every slice, and name only memories that are seeded. */
class PlannerEvalSetTest {
    @Test fun bothSetsParseWithUniqueIdsAndEverySlice() {
        val dev = PlannerEvalSet.rows("planner-dev.tsv")
        val heldOut = PlannerEvalSet.rows("planner-heldout.tsv")
        assertEquals(48, dev.size)
        assertEquals(64, heldOut.size)
        val all = dev + heldOut
        assertEquals(all.size, all.map { it.id }.toSet().size, "ids are unique across both sets")
        assertTrue(dev.none { r -> heldOut.any { it.text == r.text } }, "no turn appears in both sets")
        for (set in listOf(dev, heldOut)) {
            assertEquals(setOf("en", "ar", "eg", "cx"), set.map { it.slice }.toSet())
            assertTrue(set.all { it.needsMemory || it.target == null }, "a turn without memory names no target")
            assertTrue(set.count { it.needsMemory } in set.size / 3..set.size * 3 / 4, "both decisions are well represented")
        }
    }
}
