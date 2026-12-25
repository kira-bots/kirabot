package dev.kira.integrations.mcp

import java.io.File

/**
 * Desktop-only stdio MCP child process launcher with strict environment scrubbing (T-R1-MCP-01, AT-MCP-03).
 * Never compiled into Android or iOS. Only minimal OS variables (`PATH`, `HOME`, `LANG`, `TERM`) plus
 * user-explicitly-entered variables are passed — inherited shell secrets (`OPENAI_API_KEY`, etc.) are stripped.
 */
object StdioLauncher {
    private val SAFE_INHERITED_VARS = setOf("PATH", "HOME", "USER", "LANG", "LC_ALL", "TERM", "TMPDIR")
    private val BLOCKED_LINKER_PREFIXES = listOf("LD_", "DYLD_")

    fun buildScrubbedEnvironment(
        parentEnv: Map<String, String> = System.getenv(),
        explicitEnv: Map<String, String> = emptyMap(),
    ): Map<String, String> {
        val scrubbed = linkedMapOf<String, String>()
        for (key in SAFE_INHERITED_VARS) {
            parentEnv[key]?.let { scrubbed[key] = it }
        }
        for ((k, v) in explicitEnv) {
            val upper = k.uppercase()
            if (BLOCKED_LINKER_PREFIXES.none { upper.startsWith(it) }) {
                scrubbed[k] = v
            }
        }
        return scrubbed
    }

    fun prepareProcess(
        command: List<String>,
        workingDir: File,
        explicitEnv: Map<String, String> = emptyMap(),
    ): ProcessBuilder {
        require(command.isNotEmpty()) { "stdio command cannot be empty" }
        require(workingDir.exists() && workingDir.isDirectory) { "explicit working directory must exist: $workingDir" }
        return ProcessBuilder(command).apply {
            directory(workingDir)
            val env = environment()
            env.clear()
            env.putAll(buildScrubbedEnvironment(System.getenv(), explicitEnv))
        }
    }
}
