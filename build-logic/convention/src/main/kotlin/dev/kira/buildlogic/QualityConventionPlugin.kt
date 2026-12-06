package dev.kira.buildlogic

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.ExternalModuleDependency
import org.gradle.api.artifacts.ProjectDependency
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.plugins.BasePlugin
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.kotlin.dsl.register

/** Applies Kira's structural checks to a module and wires them into `check`. */
class QualityConventionPlugin : Plugin<Project> {
    override fun apply(target: Project): Unit = with(target) {
        pluginManager.apply(BasePlugin::class.java)
        // SQLDelight's sqlite-driver brings org.xerial:sqlite-jdbc, but the store uses the encrypting fork,
        // which ships the same org.sqlite classes. Keep the plain one off every classpath (T-R1-DATA-01).
        configurations.configureEach { exclude(mapOf("group" to "org.xerial", "module" to "sqlite-jdbc")) }
        // Captured here: inside a task's configure block, `path` would be the task's path.
        val modulePath = path
        val domainRoot = rootProject.layout.projectDirectory.dir("domain")

        val declared = provider {
            val suffixes = listOf("Api", "Implementation", "CompileOnly", "RuntimeOnly")
            val roots = setOf("api", "implementation", "compileOnly", "runtimeOnly")
            configurations
                .filter { c -> c.name in roots || suffixes.any { c.name.endsWith(it) } }
                .flatMap { c ->
                    c.dependencies.mapNotNull { d ->
                        when (d) {
                            is ProjectDependency -> "${c.name}|project|${d.path}"
                            is ExternalModuleDependency -> "${c.name}|module|${d.group}:${d.name}"
                            else -> null
                        }
                    }
                }
                .distinct()
                .sorted()
        }

        val moduleRules = tasks.register<CheckModuleRulesTask>("checkModuleRules") {
            group = "verification"
            description = "Fails when this module breaks the dependency rules in architecture §2."
            projectPath.set(modulePath)
            declaredDependencies.set(declared)
            report.set(layout.buildDirectory.file("reports/kira/module-rules.txt"))
        }

        val egress = tasks.register<CheckEgressChokePointTask>("checkEgressChokePoint") {
            group = "verification"
            description = "Fails when HttpClient is constructed outside :core:net."
            projectPath.set(modulePath)
            sources.from(fileTree("src") { include("**/*.kt") })
            report.set(layout.buildDirectory.file("reports/kira/egress-choke-point.txt"))
        }

        val cryptoRng = tasks.register<CheckCryptoRngTask>("checkCryptoRng") {
            group = "verification"
            description = "Fails when non-cryptographic Random.Default or Random.next* is used in security modules."
            projectPath.set(modulePath)
            sources.from(fileTree("src") { include("*Main/**/*.kt") })
            report.set(layout.buildDirectory.file("reports/kira/crypto-rng.txt"))
        }

        val domainBoundary = tasks.register<CheckDomainBoundaryTask>("checkDomainBoundary") {
            group = "verification"
            description = "Fails when a domain module depends on a sibling domain module's concrete class (architecture §2, Issue #109)."
            projectPath.set(modulePath)
            if (ModuleRules.layerOf(modulePath) == Layer.DOMAIN) {
                val ownDomainDir = modulePath.removePrefix(":domain:")
                sources.from(fileTree("src") { include("*Main/**/*.kt") })
                siblingDomainSources.from(
                    fileTree(domainRoot) {
                        include("*/src/*Main/**/*.kt")
                        exclude("$ownDomainDir/**")
                    },
                )
            }
            report.set(layout.buildDirectory.file("reports/kira/domain-boundary.txt"))
        }

        tasks.named("check") { dependsOn(moduleRules, egress, cryptoRng, domainBoundary) }
    }
}

@CacheableTask
abstract class CheckModuleRulesTask : DefaultTask() {
    @get:Input abstract val projectPath: Property<String>

    @get:Input abstract val declaredDependencies: ListProperty<String>

    @get:OutputFile abstract val report: RegularFileProperty

    @TaskAction
    fun run() {
        val from = projectPath.get()
        val violations = declaredDependencies.get().mapNotNull { entry ->
            val (configuration, kind, coordinate) = entry.split('|', limit = 3)
            when (kind) {
                "project" -> ModuleRules.checkProject(from, coordinate, configuration)
                else -> {
                    val (group, name) = coordinate.split(':', limit = 2)
                    ModuleRules.checkExternal(from, group, name, configuration)
                }
            }
        }
        report.get().asFile.writeText(violations.joinToString("\n", postfix = if (violations.isEmpty()) "" else "\n"))
        if (violations.isNotEmpty()) {
            throw GradleException("Module rule violations:\n" + violations.joinToString("\n") { "  - $it" })
        }
    }
}

@CacheableTask
abstract class CheckEgressChokePointTask : DefaultTask() {
    @get:Input abstract val projectPath: Property<String>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:OutputFile abstract val report: RegularFileProperty

    @TaskAction
    fun run() {
        val violations = if (projectPath.get() == ModuleRules.NET) {
            emptyList()
        } else {
            sources.files.sorted().flatMap { file ->
                EgressRule.findConstructions(file.readText()).map { line -> "${file.path}:$line" }
            }
        }
        report.get().asFile.writeText(violations.joinToString("\n"))
        if (violations.isNotEmpty()) {
            throw GradleException(
                "HttpClient may be constructed only in ${ModuleRules.NET} (the egress broker). Found:\n" +
                    violations.joinToString("\n") { "  - $it" },
            )
        }
    }
}

@CacheableTask
abstract class CheckCryptoRngTask : DefaultTask() {
    @get:Input abstract val projectPath: Property<String>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:OutputFile abstract val report: RegularFileProperty

    @TaskAction
    fun run() {
        val violations = if (projectPath.get() !in CryptoRngRule.guardedModules) {
            emptyList()
        } else {
            sources.files.sorted().flatMap { file ->
                CryptoRngRule.findViolations(file.readText()).map { line -> "${file.path}:$line" }
            }
        }
        report.get().asFile.writeText(violations.joinToString("\n"))
        if (violations.isNotEmpty()) {
            throw GradleException(
                "Non-cryptographic Random usage is forbidden in ${projectPath.get()}. Use SecureRandomSource.random instead:\n" +
                    violations.joinToString("\n") { "  - $it" },
            )
        }
    }
}

@CacheableTask
abstract class CheckDomainBoundaryTask : DefaultTask() {
    @get:Input abstract val projectPath: Property<String>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val siblingDomainSources: ConfigurableFileCollection

    @get:OutputFile abstract val report: RegularFileProperty

    @TaskAction
    fun run() {
        val violations = if (ModuleRules.layerOf(projectPath.get()) != Layer.DOMAIN) {
            emptyList()
        } else {
            val siblingConcreteTypes = siblingDomainSources.files.sorted()
                .flatMap { DomainBoundaryRule.findConcreteClasses(it.readText()) }
                .toSet()
            sources.files.sorted().flatMap { file ->
                DomainBoundaryRule.findViolations(file.readText(), siblingConcreteTypes)
                    .map { v -> "${file.path}:${v.line} references concrete sibling service ${v.concreteType}" }
            }
        }
        report.get().asFile.writeText(violations.joinToString("\n", postfix = if (violations.isEmpty()) "" else "\n"))
        if (violations.isNotEmpty()) {
            throw GradleException(
                "Domain boundary violations in ${projectPath.get()} (architecture §2: depend on sibling domain SPI interfaces, not concrete classes):\n" +
                    violations.joinToString("\n") { "  - $it" },
            )
        }
    }
}
