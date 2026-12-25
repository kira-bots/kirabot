package dev.kira.domain.providers

/**
 * Single source of truth for separating the byte-stable, prompt-cacheable system prefix from per-turn
 * volatile sections (current time, retrieved memories, continuation/resume notes, etc.) across the
 * orchestrator and all four provider dialect adapters.
 */
object PromptPrefixSplitter {
    val VOLATILE_MARKERS: List<String> = listOf(
        "\n\n## Retrieved Memories",
        "\n\n## Relevant Past Excerpts",
        "\n\n## Memory Note",
        "\n\n## Routing Hint",
        "\n\n## Life Hub Context",
        "\n\n## Vision Extraction Hint",
        "\n\n## Current Time",
        "\n\n## Approved External Web Results",
        "\n\n## Approved Actions Already Executed",
        "\n\n## Step-Budget Continuation",
        "\n\n## Resuming Interrupted Run",
        "\n\n## Encrypted Browser Secret Saved",
    )

    /** Returns the earliest index of any volatile marker in [systemPrompt], or `null` if none match. */
    fun firstVolatileIndex(systemPrompt: String): Int? =
        VOLATILE_MARKERS.mapNotNull { marker ->
            systemPrompt.indexOf(marker).takeIf { it >= 0 }
        }.minOrNull()

    /**
     * Splits [systemPrompt] into `(stablePrefix, volatileSuffix)` at the earliest volatile marker.
     * Returns `(systemPrompt, null)` if no volatile marker is present, or `(null, null)` when blank.
     */
    fun splitVolatileSystemSuffix(systemPrompt: String?): Pair<String?, String?> {
        if (systemPrompt.isNullOrBlank()) return null to null
        val splitAt = firstVolatileIndex(systemPrompt) ?: return systemPrompt to null
        val stable = systemPrompt.substring(0, splitAt).trimEnd()
        val volatile = systemPrompt.substring(splitAt).trim()
        return stable.takeIf { it.isNotBlank() } to volatile.takeIf { it.isNotBlank() }
    }

    /**
     * Inserts [note] immediately before the earliest volatile section so [note] stays inside the stable
     * cacheable prefix without duplicating it when already present.
     */
    fun insertBeforeVolatileSections(systemPrompt: String?, note: String): String {
        val base = systemPrompt?.takeIf { it.isNotBlank() } ?: return note
        if (note in base) return base
        val splitAt = firstVolatileIndex(base)
        return if (splitAt == null) {
            "$base\n\n$note"
        } else {
            base.substring(0, splitAt) + "\n\n" + note + base.substring(splitAt)
        }
    }
}
