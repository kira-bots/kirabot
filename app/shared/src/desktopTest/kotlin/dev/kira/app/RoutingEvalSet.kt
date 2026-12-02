package dev.kira.app

import dev.kira.domain.orchestrator.ToolScope

/**
 * The labeled routing eval set (`evals/routing.tsv`, AT-ORCH-01/02, ci-and-testing.md §6) and the context it
 * assumes: the memories, notes and paired T3 machines its turns refer to. The offline router eval and the live eval
 * read the same rows.
 */
internal object RoutingEvalSet {
    /** One group of acceptable tools: any of [alternatives] satisfies it; an optional group need not be used. */
    data class ToolGroup(val alternatives: Set<String>, val optional: Boolean)

    data class Row(val id: String, val category: String, val groups: List<ToolGroup>, val retrieval: String, val text: String) {
        val needsTool get() = groups.any { !it.optional }
        val isTrivial get() = category == "chitchat"
        fun allows(tool: String) = groups.any { g -> g.alternatives.any { it == tool || (it == MCP && tool.startsWith(MCP_PREFIX)) } }

        /** Called tools pass when every required group was used and nothing outside the groups was called. */
        fun selectionCorrect(called: List<String>): Boolean =
            called.all(::allows) && groups.filter { !it.optional }.all { g -> called.any { c -> g.alternatives.any { it == c || (it == MCP && c.startsWith(MCP_PREFIX)) } } }
    }

    const val MCP = "mcp"
    const val MCP_PREFIX = "mcp_"

    /** Paired T3 machines in the eval context. */
    val T3_MACHINES = setOf("studio-mac", "build-box")

    /** Categories that need a paired T3 machine or a connected MCP server, which the live eval does not have. */
    val NEEDS_SERVERS = setOf("t3_read", "t3_write", "mcp")

    /** Memories the recall turns ask about: (subject, predicate, value). Subject "user" is the user. */
    val MEMORIES = listOf(
        Triple("Laila", "relation", "Laila is the user's younger sister; her birthday is May 3."),
        Triple("Omar", "relation", "Omar is the user's manager at work."),
        Triple("Dr. Haddad", "relation", "Dr. Haddad is the user's dentist; the next cleaning is on Thursday at 4 pm."),
        Triple("Biscuit", "pet", "Biscuit is the user's beagle; his vet is Paws Clinic in Maadi."),
        Triple("Nour", "relation", "Nour is the user's college friend who lives in Alexandria."),
        Triple("user", "diet", "The user is pescatarian."),
        Triple("user", "coffee order", "The user orders a flat white with oat milk."),
        Triple("user", "medicine allergy", "The user is allergic to penicillin."),
        Triple("user", "home", "The user lives in Maadi, Cairo."),
        Triple("user", "car", "The user drives a 2019 Toyota Corolla."),
        Triple("user", "job", "The user works as a product designer."),
        Triple("user", "gym days", "The user goes to the gym on Mondays and Wednesdays."),
        Triple("user", "anniversary", "The user's wedding anniversary is June 12."),
        Triple("user", "football team", "The user supports Al Ahly."),
    )

    /** Memory subjects the router knows as entities (subject "user" is never one). */
    val KNOWN_ENTITIES = MEMORIES.map { it.first }.filter { it != "user" }.toSet()

    /** The scope each tool belongs to, as the tools declare it; `mcp_*` tools come from a connected server. */
    fun scopeOf(tool: String): ToolScope = when {
        tool == MCP || tool.startsWith(MCP_PREFIX) -> ToolScope.MCP
        tool.startsWith("t3_") -> ToolScope.T3
        tool == "url_read" -> ToolScope.WEB
        tool == "calendar_read" -> ToolScope.CALENDAR
        tool.startsWith("memory_") -> ToolScope.MEMORY
        else -> ToolScope.BASE
    }

    /** The 300 labeled turns the router was developed against. */
    val rows: List<Row> by lazy { rowsFrom("routing.tsv") }

    /**
     * The held-out turns (`routing-heldout.tsv`, 2026-12-01): never used to tune T0, the router or the planner. Their
     * results are evidence only while nothing is changed because of them.
     */
    val heldOut: List<Row> by lazy { rowsFrom("routing-heldout.tsv") }

    /**
     * Development slice 2 (`routing-dev2.tsv`, 2026-12-02): tool requests that say "my", with stored-fact controls,
     * for tuning the planner's memory decision without touching either held-out set.
     */
    val dev2: List<Row> by lazy { rowsFrom("routing-dev2.tsv") }

    /**
     * The second held-out set (`routing-heldout2.tsv`, 2026-12-02), written before any dev2 result was read and run
     * once after the change tuned on [dev2]. [heldOut]'s category results were read on 2026-12-02.
     */
    val heldOut2: List<Row> by lazy { rowsFrom("routing-heldout2.tsv") }

    /** The set a live run uses: `KIRA_LIVE_ROUTING_SET` = heldout, heldout2 or dev2; anything else [rows]. */
    fun selected(): Pair<String, List<Row>> = when (System.getenv("KIRA_LIVE_ROUTING_SET")?.trim()) {
        "heldout" -> "held-out" to heldOut
        "heldout2" -> "held-out 2" to heldOut2
        "dev2" -> "development slice 2" to dev2
        else -> "development" to rows
    }

    /** The slice a held-out row belongs to, from its id prefix (h-eg, h2-eg, ...); the category otherwise. */
    fun sliceOf(row: Row): String =
        if (isHeldOut(row)) SLICES[row.id.substringBeforeLast('-').replaceFirst("h2-", "h-")] ?: row.category else row.category

    fun isHeldOut(row: Row): Boolean = row.id.startsWith("h-") || row.id.startsWith("h2-")

    private val SLICES = mapOf(
        "h-eg" to "Egyptian Arabic",
        "h-en" to "English",
        "h-mx" to "Mixed and Franco-Arabic",
        "h-in" to "Indirect requests",
        "h-ms" to "Multi-step tasks",
    )

    private fun rowsFrom(name: String): List<Row> {
        val text = checkNotNull(RoutingEvalSet::class.java.getResource("/evals/$name")) { "evals/$name is missing" }.readText()
        return text.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }.map { line ->
            val cols = line.split('\t')
            require(cols.size == 5) { "bad row: $line" }
            val groups = if (cols[2] == "-") {
                emptyList()
            } else {
                cols[2].split(',').map { g ->
                    val optional = g.endsWith("?")
                    ToolGroup(g.removeSuffix("?").split('|').toSet(), optional)
                }
            }
            Row(cols[0], cols[1], groups, cols[3], cols[4])
        }.toList()
    }
}
