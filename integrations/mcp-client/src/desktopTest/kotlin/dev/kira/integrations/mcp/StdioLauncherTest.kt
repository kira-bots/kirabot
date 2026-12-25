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
            explicitEnv = mapOf(
                "MCP_WORKSPACE" to "/tmp/work",
                "LD_PRELOAD" to "/tmp/evil.so",
                "LD_DEBUG_OUTPUT" to "/tmp/debug.log",
                "ld_origin_path" to "/tmp/evil",
                "DYLD_INSERT_LIBRARIES" to "/tmp/evil.dylib",
                "DYLD_FALLBACK_LIBRARY_PATH" to "/tmp/libs",
                "dyld_print_to_file" to "/tmp/out",
            ),
        )
        assertEquals("/usr/bin:/bin", env["PATH"])
        assertEquals("/tmp/work", env["MCP_WORKSPACE"])
        assertFalse("OPENAI_API_KEY" in env)
        assertFalse("AWS_SECRET_ACCESS_KEY" in env)
        assertFalse("LD_PRELOAD" in env)
        assertFalse("LD_DEBUG_OUTPUT" in env)
        assertFalse("ld_origin_path" in env)
        assertFalse("DYLD_INSERT_LIBRARIES" in env)
        assertFalse("DYLD_FALLBACK_LIBRARY_PATH" in env)
        assertFalse("dyld_print_to_file" in env)
        assertTrue("HOME" in env)
    }
}
