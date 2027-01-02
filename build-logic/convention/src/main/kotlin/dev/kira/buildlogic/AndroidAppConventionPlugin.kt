package dev.kira.buildlogic

import com.android.build.api.dsl.ApplicationExtension
import org.gradle.api.JavaVersion
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.jetbrains.kotlin.compose.compiler.gradle.ComposeCompilerGradlePluginExtension

/** The Android application shell. AGP 9 compiles Kotlin itself, so no Kotlin Android plugin is applied. */
class AndroidAppConventionPlugin : Plugin<Project> {
    override fun apply(target: Project): Unit = with(target) {
        pluginManager.apply("com.android.application")
        pluginManager.apply("org.jetbrains.kotlin.plugin.compose")
        pluginManager.apply("kira.quality")

        extensions.configure<ComposeCompilerGradlePluginExtension> {
            stabilityConfigurationFiles.add(rootProject.layout.projectDirectory.file("compose_stability.conf"))
        }

        val catalog = libs
        extensions.configure<ApplicationExtension> {
            compileSdk = catalog.version("android-compileSdk").toInt()
            defaultConfig {
                minSdk = catalog.version("android-minSdk").toInt()
                targetSdk = catalog.version("android-targetSdk").toInt()
            }
            compileOptions {
                sourceCompatibility = JavaVersion.toVersion(JVM_TARGET)
                targetCompatibility = JavaVersion.toVersion(JVM_TARGET)
            }
            buildFeatures { compose = true }
        }
    }
}
