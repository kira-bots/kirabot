package dev.kira.domain.orchestrator

import dev.kira.core.common.SecureRandomSource
import kotlin.random.Random

/** Wraps untrusted tool output in a boundary that untrusted payloads cannot close. */
fun interface UntrustedDataSanitizer {
    fun wrap(toolName: String, rawContent: String): String

    companion object {
        fun default(): UntrustedDataSanitizer = UntrustedDataWrapper()
    }
}

/**
 * Wraps untrusted tool output in a per-run CSPRNG-tagged boundary and neutralizes embedded angle
 * brackets so untrusted payloads cannot close the wrapper early (Issue #5).
 */
class UntrustedDataWrapper(
    random: Random = SecureRandomSource.random,
) : UntrustedDataSanitizer {
    val boundary: String = buildString(16) {
        val bytes = random.nextBytes(8)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            append(HEX[v ushr 4])
            append(HEX[v and 0x0F])
        }
    }

    val openingTagPrefix: String get() = "<untrusted_tool_data_$boundary"
    val closingDelimiter: String get() = "</untrusted_tool_data_$boundary>"

    override fun wrap(toolName: String, rawContent: String): String {
        val safeTool = toolName.replace(Regex("[^A-Za-z0-9_.:-]"), "_")
        val neutralized = rawContent
            .replace("<", "&lt;")
            .replace(">", "&gt;")
        return "$openingTagPrefix tool=\"$safeTool\">\n$neutralized\n$closingDelimiter"
    }

    companion object {
        private const val HEX = "0123456789abcdef"
    }
}
