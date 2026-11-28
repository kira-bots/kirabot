package dev.kira.integrations.mcp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StdioLauncherTest {
    @Test fun scrubsInheritedSecretsAndKeepsOnlySafePlusExplicitEnv() {
        val fakeParent = mapOf(
            "PATH" to "/usr/bin:/bin",
            "HOME" to "/Users/tester",
            "OPENAI_API_KEY" to "super-secret-should-not-leak",
            "AWS_SECRET_ACCESS_KEY" to "also-secret",
        )
        val env = StdioLauncher.buildScrubbedEnvironment(
            parentEnv = fakeParent,
            explicitEnv = mapOf("MCP_WORKSPACE" to "/tmp/work"),
        )
        assertEquals("/usr/bin:/bin", env["PATH"])
        assertEquals("/tmp/work", env["MCP_WORKSPACE"])
        assertFalse("OPENAI_API_KEY" in env)
        assertFalse("AWS_SECRET_ACCESS_KEY" in env)
        assertTrue("HOME" in env)
    }
}
