package dev.kira.ui.mcp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class McpScreenStateTest {
    @Test fun mcpStateTracksQuarantineAndDigestDrift() {
        val tool = McpToolUi("s1", "delete_issue", "Delete an issue", policy = "ask", digestChanged = true)
        val server = McpServerUi("s1", "GitHub MCP", "http", "https://mcp.example.com", enabled = false, quarantined = true, tools = listOf(tool))
        val state = McpScreenState(servers = listOf(server), stdioSupported = false)
        assertTrue(state.servers.single().quarantined)
        assertTrue(state.servers.single().tools.single().digestChanged)
        assertEquals("ask", state.servers.single().tools.single().policy)
    }
}
