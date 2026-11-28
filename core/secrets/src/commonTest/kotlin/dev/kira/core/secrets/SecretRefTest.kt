package dev.kira.core.secrets

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SecretRefTest {
    @Test fun acceptsTheDocumentedShapes() {
        assertEquals("provider/01J0ABC", SecretRef.provider("01J0ABC").value)
        assertEquals("t3/m1", SecretRef.t3Machine("m1").value)
        assertEquals("mcp/s-1", SecretRef.mcpServer("s-1").value)
        assertEquals("store/key-v1", SecretRef.STORE_KEY.value)
    }

    @Test fun rejectsPathTricksAndOddCharacters() {
        listOf("", "/abs", "a//b", "a/../b", "has space", "quote'", "x".repeat(201)).forEach { bad ->
            assertFailsWith<IllegalArgumentException>(bad) { SecretRef(bad) }
        }
    }
}
