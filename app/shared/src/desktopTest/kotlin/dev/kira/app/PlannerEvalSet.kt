package dev.kira.app

/**
 * The labeled turns for choosing and checking the T1 planner's Fast-route model (AT-ORCH-01/06): `planner-dev.tsv` to
 * choose and tune, `planner-heldout.tsv` only for the final evidence. The memories are the routing eval's plus nine
 * more, so a query has distractors to beat. Synthetic, no real personal data.
 */
internal object PlannerEvalSet {
    data class Row(
        val id: String,
        val needsMemory: Boolean,
        /** subject|predicate of the memory that answers, or null. */
        val target: String?,
        val t3: Boolean,
        val calendar: Boolean,
        val text: String,
    ) {
        val slice: String get() = id.split('-')[1]
    }

    val MEMORIES: List<Triple<String, String, String>> = RoutingEvalSet.MEMORIES + listOf(
        Triple("Youssef", "relation", "Youssef is the user's son; he is seven and loves dinosaurs."),
        Triple("Mona", "relation", "Mona is the user's mother; she lives in Heliopolis."),
        Triple("Sara", "relation", "Sara is the user's coworker on the design team."),
        Triple("user", "favorite cuisine", "The user's favorite cuisine is Lebanese."),
        Triple("user", "work hours", "The user works from 10 am to 6 pm, Sunday to Thursday."),
        Triple("user", "phone", "The user uses an iPhone 15."),
        Triple("user", "trip", "The user is planning a trip to Istanbul in March."),
        Triple("user", "hobby", "The user plays padel on weekends."),
        Triple("user", "languages", "The user speaks Arabic and English, and is learning French."),
    )

    val KNOWN_ENTITIES: Set<String> = MEMORIES.map { it.first }.filter { it != "user" }.toSet()

    fun key(subject: String, predicate: String) = "$subject|$predicate"

    /** `heldout` or `development` (the default), from `KIRA_LIVE_PLANNER_SET`. */
    fun selected(): Pair<String, List<Row>> =
        if (System.getenv("KIRA_LIVE_PLANNER_SET")?.trim() == "heldout") "held-out" to rows("planner-heldout.tsv") else "development" to rows("planner-dev.tsv")

    fun rows(name: String): List<Row> {
        val text = PlannerEvalSet::class.java.getResource("/evals/$name")?.readText() ?: error("missing eval set $name")
        val keys = MEMORIES.map { key(it.first, it.second) }.toSet()
        return text.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }.map { line ->
            val c = line.split('\t')
            require(c.size == 6) { "bad row in $name: $line" }
            val target = c[2].takeUnless { it == "-" }
            require(target == null || target in keys) { "unknown target memory $target in $name" }
            Row(c[0], c[1] == "Y", target, c[3] == "Y", c[4] == "Y", c[5])
        }.toList()
    }
}
