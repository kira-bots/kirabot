package dev.kira.buildlogic

import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalog
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.kotlin.dsl.getByType

internal val Project.libs: VersionCatalog
    get() = extensions.getByType<VersionCatalogsExtension>().named("libs")

internal fun VersionCatalog.version(alias: String): String = findVersion(alias).get().requiredVersion

internal fun VersionCatalog.library(alias: String) = findLibrary(alias).get()

/** `:ui:feature-chat` -> `dev.kira.ui.feature_chat`. Hyphens become underscores because `in` and similar are keywords. */
internal val Project.kiraNamespace: String
    get() = "dev.kira." + path.removePrefix(":").replace(':', '.').replace('-', '_')

internal const val JVM_TARGET = "17"
