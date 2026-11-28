package dev.kira.core.common

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class UlidTest {
    @Test fun encodesTimeAndValidates() {
        val id = UlidFactory(nowMillis = { 1_469_918_176_385L }, random = Random(1)).next()
        assertEquals(UlidFactory.LENGTH, id.length)
        assertTrue(UlidFactory.isValid(id))
        assertEquals("01ARYZ6S41", id.take(10)) // the spec's example timestamp
        assertEquals(1_469_918_176_385L, UlidFactory.timestampOf(id))
    }

    @Test fun isMonotonicWithinOneMillisecondAndAcrossClockSkew() {
        var now = 1_700_000_000_000L
        val factory = UlidFactory(nowMillis = { now }, random = Random(7))
        val ids = buildList {
            repeat(1_000) { add(factory.next()) }
            now -= 5 // the wall clock moved backwards
            repeat(10) { add(factory.next()) }
            now += 10
            add(factory.next())
        }
        assertEquals(ids.sorted(), ids)
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test fun rejectsMalformedIds() {
        assertTrue(!UlidFactory.isValid("01ARYZ6S41TSV4RRFFQ69G5FAI")) // I is not in the alphabet
        assertTrue(!UlidFactory.isValid("81ARYZ6S41TSV4RRFFQ69G5FAV")) // time overflow
        assertTrue(!UlidFactory.isValid("short"))
    }
}
