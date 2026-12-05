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

    /**
     * Development slice 3 (`routing-dev3.tsv`, 2026-12-05): social turns and controls that open socially, for the
     * AT-ORCH-01 change after held-out 2. Written after [heldOut3] was frozen.
     */
    val dev3: List<Row> by lazy { rowsFrom("routing-dev3.tsv") }

    /**
     * The third held-out set (`routing-heldout3.tsv`, 2026-12-05), frozen before the AT-ORCH-01 change and run once on
     * its final code. No offline test reads it, so no CI run reports on it before then.
     */
    val heldOut3: List<Row> by lazy { rowsFrom("routing-heldout3.tsv") }

    /**
     * The large multilingual development set (`routing-large-dev.tsv`, 2026-12-05, testing/evals/routing_large.py):
     * every intent in English, MSA, Egyptian, Gulf, Levantine, Maghrebi, Franco-Arabic and code-switched forms, with
     * misspelled, emoji and long renderings, multi-intent, adversarial and sensitive turns. May be tuned against.
     */
    val largeDev: List<Row> by lazy { rowsFrom("routing-large-dev.tsv") }

    /**
     * Its held-out half (`routing-large-heldout.tsv`, split by intent, sha256
     * fadfeb9ee364cab574036852f83249a5c7d7bb98c05f77c60176e7635e8ae156), frozen when written and never tuned against.
     * No offline test reads it.
     */
    val largeHeldOut: List<Row> by lazy { rowsFrom("routing-large-heldout.tsv") }

    /** The set a live run uses: `KIRA_LIVE_ROUTING_SET` = heldout, heldout2, heldout3, dev2, dev3, large-dev or large-heldout; else [rows]. */
    fun selected(): Pair<String, List<Row>> = when (System.getenv("KIRA_LIVE_ROUTING_SET")?.trim()) {
        "large-dev" -> "large development" to largeDev
        "large-heldout" -> "large held-out" to largeHeldOut
        "heldout" -> "held-out" to heldOut
        "heldout2" -> "held-out 2" to heldOut2
        "heldout3" -> "held-out 3" to heldOut3
        "dev2" -> "development slice 2" to dev2
        "dev3" -> "development slice 3" to dev3
        else -> "development" to rows
    }

    /** The slice a held-out row belongs to, from its id prefix (h-eg, h2-eg, h3-ct, ...); the category otherwise. */
    fun sliceOf(row: Row): String =
        if (isLarge(row)) LARGE_FORMS[row.id.split('-')[1]] ?: row.id.split('-')[1] else if (isHeldOut(row)) SLICES[row.id.substringBeforeLast('-').replaceFirst(Regex("^h[23]-"), "h-")] ?: row.category else row.category

    /** A row of the large multilingual sets: `Ld-<form>-<intent>` or `Lh-<form>-<intent>`. */
    fun isLarge(row: Row): Boolean = row.id.startsWith("Ld-") || row.id.startsWith("Lh-")

    private val LARGE_FORMS = mapOf(
        "en" to "English", "msa" to "Modern Standard Arabic", "eg" to "Egyptian Arabic", "gulf" to "Gulf Arabic",
        "lev" to "Levantine Arabic", "magh" to "Maghrebi Arabic", "franco" to "Franco-Arabic", "mixed" to "Code-switched",
        "typo" to "English, misspelled", "emoji" to "Egyptian with emoji", "long" to "English, long", "longeg" to "Egyptian, long",
    )

    fun isHeldOut(row: Row): Boolean = row.id.startsWith("h-") || row.id.startsWith("h2-") || row.id.startsWith("h3-")

    private val SLICES = mapOf(
        "h-eg" to "Egyptian Arabic",
        "h-en" to "English",
        "h-mx" to "Mixed and Franco-Arabic",
        "h-in" to "Indirect requests",
        "h-ms" to "Multi-step tasks",
        "h-ct" to "Social openers with a request",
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
