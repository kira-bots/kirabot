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

/**
 * Enforces architecture §2's interfaces-only boundary between sibling `domain/*` modules (Issue #109).
 *
 * A `domain/*` module may depend on another `domain/*` module's interfaces, value types (`data`/`enum`/`value`/
 * `sealed`/`annotation` classes), stateless `object` helpers, and top-level helpers, but never on a sibling
 * module's concrete service classes.
 */
object DomainBoundaryRule {
    data class ConcreteType(val packageName: String, val simpleName: String) {
        val fqName: String get() = if (packageName.isEmpty()) simpleName else "$packageName.$simpleName"
    }

    data class Violation(val line: Int, val concreteType: String)

    private val packageRegex = Regex("""^\s*package\s+([A-Za-z0-9_.]+)""")
    private val leadingAnnotationRegex = Regex("""^\s*@[A-Za-z_][A-Za-z0-9_.]*(?:\s*\([^)]*\))?\s*""")
    private val classDeclRegex = Regex(
        """^\s*((?:(?:public|internal|private|abstract|open|final|sealed|data|value|enum|inline|annotation|expect|actual)\s+)*)class\s+([A-Za-z_][A-Za-z0-9_]*)""",
    )
    private val importRegex = Regex("""^\s*import\s+([A-Za-z0-9_.]+)(?:\.(\*))?(?:\s+as\s+[A-Za-z0-9_]+)?\s*$""")
    private val allowedClassModifiers = setOf("private", "internal", "data", "enum", "value", "inline", "sealed", "annotation")

    /** Extracts top-level public concrete classes from a Kotlin production source file. */
    fun findConcreteClasses(source: String): Set<ConcreteType> {
        val code = stripCommentsAndStrings(source)
        val packageName = packageRegex.find(code)?.groupValues?.get(1).orEmpty()
        val found = linkedSetOf<ConcreteType>()
        var depth = 0
        for (line in code.lines()) {
            if (depth == 0) {
                var trimmed = line
                while (true) {
                    val next = leadingAnnotationRegex.replaceFirst(trimmed, "")
                    if (next == trimmed) break
                    trimmed = next
                }
                val match = classDeclRegex.find(trimmed)
                if (match != null) {
                    val modifiers = match.groupValues[1].split(Regex("""\s+""")).filter { it.isNotEmpty() }
                    val simpleName = match.groupValues[2]
                    if (modifiers.none { it in allowedClassModifiers }) {
                        found += ConcreteType(packageName, simpleName)
                    }
                }
            }
            for (ch in line) {
                when (ch) {
                    '{' -> depth++
                    '}' -> if (depth > 0) depth--
                }
            }
        }
        return found
    }

    /** Returns references in [source] to any concrete type declared in a sibling `domain/*` module. */
    fun findViolations(source: String, siblingConcreteTypes: Set<ConcreteType>): List<Violation> {
        if (siblingConcreteTypes.isEmpty()) return emptyList()
        val code = stripCommentsAndStrings(source)
        val fqRegexes = siblingConcreteTypes.associateWith { type ->
            Regex("""(?<![A-Za-z0-9_.])""" + Regex.escape(type.fqName) + """(?![A-Za-z0-9_])""")
        }
        val simpleRegexes = siblingConcreteTypes.associateWith { type ->
            Regex("""(?<![A-Za-z0-9_.])""" + Regex.escape(type.simpleName) + """(?![A-Za-z0-9_])""")
        }
        val starImportedPackages = mutableSetOf<String>()
        val violations = mutableListOf<Violation>()

        code.lines().forEachIndexed { index, line ->
            val lineNumber = index + 1
            val importMatch = importRegex.matchEntire(line)
            if (importMatch != null) {
                val target = importMatch.groupValues[1]
                if (importMatch.groupValues[2] == "*") {
                    starImportedPackages += target
                } else {
                    for (type in siblingConcreteTypes) {
                        if (target == type.fqName || target.startsWith("${type.fqName}.")) {
                            violations += Violation(lineNumber, type.fqName)
                        }
                    }
                }
                return@forEachIndexed
            }
            if (packageRegex.containsMatchIn(line)) return@forEachIndexed

            val seenOnLine = mutableSetOf<String>()
            for (type in siblingConcreteTypes) {
                val matchedFq = fqRegexes.getValue(type).containsMatchIn(line)
                val matchedStar = type.packageName in starImportedPackages &&
                    simpleRegexes.getValue(type).containsMatchIn(line)
                if ((matchedFq || matchedStar) && seenOnLine.add(type.fqName)) {
                    violations += Violation(lineNumber, type.fqName)
                }
            }
        }
        return violations
    }

    /** Replaces comments and string/char literals with spaces while preserving line numbers. */
    internal fun stripCommentsAndStrings(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        val n = source.length
        while (i < n) {
            val ch = source[i]
            when {
                ch == '/' && i + 1 < n && source[i + 1] == '/' -> {
                    while (i < n && source[i] != '\n') {
                        out.append(' ')
                        i++
                    }
                }
                ch == '/' && i + 1 < n && source[i + 1] == '*' -> {
                    var depth = 1
                    out.append("  ")
                    i += 2
                    while (i < n && depth > 0) {
                        if (source[i] == '/' && i + 1 < n && source[i + 1] == '*') {
                            depth++
                            out.append("  ")
                            i += 2
                        } else if (source[i] == '*' && i + 1 < n && source[i + 1] == '/') {
                            depth--
                            out.append("  ")
                            i += 2
                        } else {
                            out.append(if (source[i] == '\n') '\n' else ' ')
                            i++
                        }
                    }
                }
                ch == '"' && i + 2 < n && source[i + 1] == '"' && source[i + 2] == '"' -> {
                    out.append("   ")
                    i += 3
                    while (i < n) {
                        if (source[i] == '"' && i + 2 < n && source[i + 1] == '"' && source[i + 2] == '"') {
                            out.append("   ")
                            i += 3
                            break
                        }
                        out.append(if (source[i] == '\n') '\n' else ' ')
                        i++
                    }
                }
                ch == '"' -> {
                    out.append(' ')
                    i++
                    while (i < n && source[i] != '\n') {
                        if (source[i] == '\\' && i + 1 < n) {
                            out.append("  ")
                            i += 2
                        } else if (source[i] == '"') {
                            out.append(' ')
                            i++
                            break
                        } else {
                            out.append(' ')
                            i++
                        }
                    }
                }
                ch == '\'' -> {
                    out.append(' ')
                    i++
                    while (i < n && source[i] != '\n') {
                        if (source[i] == '\\' && i + 1 < n) {
                            out.append("  ")
                            i += 2
                        } else if (source[i] == '\'') {
                            out.append(' ')
                            i++
                            break
                        } else {
                            out.append(' ')
                            i++
                        }
                    }
                }
                else -> {
                    out.append(ch)
                    i++
                }
            }
        }
        return out.toString()
    }
}
