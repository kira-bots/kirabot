// Plugins are declared here (not applied) so build-logic's compileOnly plugin classes share one classloader.
plugins {
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.compose.multiplatform) apply false
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.kmp.library) apply false
    alias(libs.plugins.sqldelight) apply false
}

val fastCompileTaskNames = setOf(
    "compileKotlinDesktop",
    "compileTestKotlinDesktop",
    "compileAndroidMain",
    "compileAndroidHostTest",
    "compileDebugKotlin",
    "compileUiTestKotlin",
    "compileKotlin",
    "compileTestKotlin",
    "checkModuleRules",
    "checkDomainBoundary",
    "checkEgressChokePoint",
    "checkCryptoRng",
)

tasks.register("compileCheck") {
    group = "verification"
    description = "Fast compilation and structural rule check for JVM/Desktop and Android targets."
    dependsOn(gradle.includedBuild("build-logic").task(":convention:test"))
    subprojects.filter { it.buildFile.exists() }.forEach { sub ->
        dependsOn(sub.tasks.matching { it.name in fastCompileTaskNames })
    }
}

tasks.register("checkAll") {
    group = "verification"
    description = "Runs the build-logic unit tests and every module's check task."
    dependsOn(gradle.includedBuild("build-logic").task(":convention:test"))
    dependsOn(subprojects.filter { it.buildFile.exists() }.map { "${it.path}:check" })
}
