import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    `kotlin-dsl`
}

group = "dev.kira.buildlogic"

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget = JvmTarget.JVM_17 }
}

dependencies {
    compileOnly(libs.android.gradlePlugin)
    compileOnly(libs.kotlin.gradlePlugin)
    compileOnly(libs.compose.gradlePlugin)
    compileOnly(libs.composeCompiler.gradlePlugin)
    testImplementation(libs.junit)
    testImplementation(kotlin("test"))
}

tasks.withType<Test>().configureEach { useJUnit() }

gradlePlugin {
    plugins {
        register("kmpLibrary") {
            id = "kira.kmp.library"
            implementationClass = "dev.kira.buildlogic.KmpLibraryConventionPlugin"
        }
        register("kmpCompose") {
            id = "kira.kmp.compose"
            implementationClass = "dev.kira.buildlogic.KmpComposeConventionPlugin"
        }
        register("androidApp") {
            id = "kira.android.app"
            implementationClass = "dev.kira.buildlogic.AndroidAppConventionPlugin"
        }
        register("jvmApp") {
            id = "kira.jvm.app"
            implementationClass = "dev.kira.buildlogic.JvmAppConventionPlugin"
        }
        register("quality") {
            id = "kira.quality"
            implementationClass = "dev.kira.buildlogic.QualityConventionPlugin"
        }
    }
}
