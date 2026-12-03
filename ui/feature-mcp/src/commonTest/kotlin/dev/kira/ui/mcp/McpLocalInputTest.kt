package dev.kira.ui.mcp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Parsing what the user types for a local MCP server (#99). */
class McpLocalInputTest {
    @Test fun argumentsSplitOnSpacesAndKeepQuotedText() {
        assertEquals(listOf("-y", "@scope/server", "/My Files", ""), McpLocalInput.splitArgs("""  -y  @scope/server "/My Files" "" """))
        assertEquals(emptyList(), McpLocalInput.splitArgs("   "))
    }

    @Test fun variablesAreNameValueLinesAndAnythingElseIsRefused() {
        assertEquals(mapOf("A" to "1", "TOKEN" to "x=y"), McpLocalInput("c", emptyList(), "/", "A=1\n\n TOKEN=x=y \n").parseVariables()?.mapValues { it.value.trim() })
        assertNull(McpLocalInput("c", emptyList(), "/", "just text").parseVariables())
        assertNull(McpLocalInput("c", emptyList(), "/", "=value").parseVariables())
    }
}
