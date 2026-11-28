package dev.kira.buildlogic

import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.plugins.ExtensionAware
import org.gradle.kotlin.dsl.configure
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmCompilerOptions
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension

/** Kotlin Multiplatform library for Android, iOS (device and Apple Silicon simulator) and the JVM desktop target. */
class KmpLibraryConventionPlugin : Plugin<Project> {
    override fun apply(target: Project): Unit = with(target) {
        pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        pluginManager.apply("com.android.kotlin.multiplatform.library")
        pluginManager.apply("kira.quality")

        val catalog = libs
        extensions.configure<KotlinMultiplatformExtension> {
            (this as ExtensionAware).extensions.configure<KotlinMultiplatformAndroidLibraryTarget>("android") {
                namespace = kiraNamespace
                compileSdk = catalog.version("android-compileSdk").toInt()
                minSdk = catalog.version("android-minSdk").toInt()
                // Run commonTest on the JVM against the Android actuals too.
                withHostTest {}
            }
            jvm("desktop")
            iosArm64()
            iosSimulatorArm64()

            targets.configureEach {
                compilations.configureEach {
                    compileTaskProvider.configure {
                        (compilerOptions as? KotlinJvmCompilerOptions)?.jvmTarget?.set(JvmTarget.fromTarget(JVM_TARGET))
                    }
                }
            }
            compilerOptions {
                freeCompilerArgs.add("-Xexpect-actual-classes")
            }
            sourceSets.getByName("commonTest").dependencies {
                implementation(kotlin("test"))
            }
        }
    }
}
