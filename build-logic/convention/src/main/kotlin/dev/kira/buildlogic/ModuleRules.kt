package dev.kira.buildlogic

/**
 * The module dependency rules from architecture §2 (T-R1-PLAT-01).
 *
 * Pure functions so they can be unit-tested without Gradle. The Gradle wiring lives in
 * [QualityConventionPlugin].
 */
enum class Layer { CORE, DOMAIN, PROVIDERS, INTEGRATIONS, PLATFORM, UI, APP, TESTING, OTHER }

object ModuleRules {
    const val DESIGN_SYSTEM = ":ui:designsystem"
    const val NET = ":core:net"

    /** NativeCmpKit's Maven group. ADR-020: only [DESIGN_SYSTEM] wraps it, so feature code never imports it. */
    const val NATIVE_CMP_KIT_GROUP = "io.github.apdelrahman1911.nativecmpkit"

    /** Core modules that UI code may use directly: value types, utilities and logging only. */
    val uiAllowedCore = setOf(":core:model", ":core:common", ":core:logging")

    /** Ktor engine artifacts. Only [NET] may depend on them, so it stays the single egress choke point. */
    val ktorEngines = setOf(
        "ktor-client-okhttp", "ktor-client-darwin", "ktor-client-cio", "ktor-client-java",
        "ktor-client-apache", "ktor-client-apache5", "ktor-client-curl", "ktor-client-winhttp",
        "ktor-client-android", "ktor-client-js",
    )

    fun layerOf(path: String): Layer = when (path.removePrefix(":").substringBefore(':')) {
        "core" -> Layer.CORE
        "domain" -> Layer.DOMAIN
        "providers" -> Layer.PROVIDERS
        "integrations" -> Layer.INTEGRATIONS
        "platform" -> Layer.PLATFORM
        "ui" -> Layer.UI
        "app" -> Layer.APP
        "testing" -> Layer.TESTING
        else -> Layer.OTHER
    }

    fun isTestOnly(path: String): Boolean = path == ":core:testing" || layerOf(path) == Layer.TESTING

    fun isTestConfiguration(configuration: String): Boolean = configuration.contains("test", ignoreCase = true)

    /** Returns a violation message, or null when [from] may depend on project [to] in [configuration]. */
    fun checkProject(from: String, to: String, configuration: String): String? {
        if (from == to) return null
        val testConfig = isTestConfiguration(configuration)
        val fromLayer = layerOf(from)
        if (isTestOnly(to)) {
            return if (testConfig || fromLayer == Layer.TESTING) {
                null
            } else {
                "$from -> $to in '$configuration': test-only modules may be used only from test configurations"
            }
        }
        val toLayer = layerOf(to)
        val allowed = when (fromLayer) {
            Layer.CORE -> toLayer == Layer.CORE
            Layer.DOMAIN -> toLayer == Layer.CORE || toLayer == Layer.DOMAIN
            Layer.PROVIDERS, Layer.INTEGRATIONS, Layer.PLATFORM ->
                toLayer == Layer.CORE || toLayer == Layer.DOMAIN
            Layer.UI -> when (toLayer) {
                Layer.DOMAIN -> true
                Layer.UI -> to == DESIGN_SYSTEM
                Layer.CORE -> to in uiAllowedCore
                else -> false
            }
            Layer.APP -> true
            Layer.TESTING -> toLayer != Layer.APP
            Layer.OTHER -> true
        }
        return if (allowed) null else "$from -> $to in '$configuration': ${fromLayer.name.lowercase()} " +
            "modules may not depend on ${toLayer.name.lowercase()} module $to (architecture §2)"
    }

    /** Returns a violation message for an external module dependency, or null when allowed. */
    fun checkExternal(from: String, group: String, name: String, configuration: String): String? {
        if (group == NATIVE_CMP_KIT_GROUP) {
            return if (from == DESIGN_SYSTEM) null else "$from -> $group:$name in '$configuration': only " +
                "$DESIGN_SYSTEM may depend on NativeCmpKit; use the Kira components it exports (ADR-020)"
        }
        if (group != "io.ktor") return null
        if (from == NET) return null
        val base = name.removeSuffix("-jvm")
        return if (base in ktorEngines) {
            "$from -> $group:$name in '$configuration': only $NET may depend on Ktor engines"
        } else {
            null
        }
    }
}

/** Finds `HttpClient(...)` and `HttpClient { ... }` constructions outside [ModuleRules.NET]. */
object EgressRule {
    private val construction = Regex("""(?<![A-Za-z0-9_])HttpClient\s*(?:<[^>]*>)?\s*[({]""")
    private val blockComment = Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL)
    private val lineComment = Regex("""//[^\n]*""")
    private val stringLiteral = Regex(""""(?:\\.|[^"\\\n])*"""")

    /** Returns the 1-based line numbers of client constructions in Kotlin [source]. */
    fun findConstructions(source: String): List<Int> {
        // Blank out comments and strings but keep newlines so line numbers stay correct.
        val keepNewlines: (MatchResult) -> CharSequence = { m -> m.value.replace(Regex("[^\n]"), " ") }
        val code = source
            .replace(blockComment, keepNewlines)
            .replace(stringLiteral, keepNewlines)
            .replace(lineComment, keepNewlines)
        return construction.findAll(code)
            .filterNot { m -> code.substring(0, m.range.first).trimEnd().endsWith(":") } // a return or property type
            .map { m -> code.substring(0, m.range.first).count { it == '\n' } + 1 }
            .toList()
    }
}

/**
 * Rejects non-cryptographic `kotlin.random.Random.Default` and `Random.nextBytes(...)` in release sources
 * of security-sensitive modules (Issue #2).
 */
object CryptoRngRule {
    val guardedModules = setOf(":core:crypto", ":domain:backup", ":domain:providers")
    private val weakRng = Regex("""(?<![A-Za-z0-9_])Random\.(?:Default\b|next(?:Bytes|Int|Long|Double|Float|Bits)\s*\()""")
    private val blockComment = Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL)
    private val lineComment = Regex("""//[^\n]*""")
    private val stringLiteral = Regex(""""(?:\\.|[^"\\\n])*"""")

    fun findViolations(source: String): List<Int> {
        val keepNewlines: (MatchResult) -> CharSequence = { m -> m.value.replace(Regex("[^\n]"), " ") }
        val code = source
            .replace(blockComment, keepNewlines)
            .replace(stringLiteral, keepNewlines)
            .replace(lineComment, keepNewlines)
        return weakRng.findAll(code)
            .map { m -> code.substring(0, m.range.first).count { it == '\n' } + 1 }
            .toList()
    }
}
