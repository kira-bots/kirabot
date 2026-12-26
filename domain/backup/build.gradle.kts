plugins {
    id("kira.kmp.library")
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.core.model)
            api(projects.core.common)
            api(libs.kira.security.crypto)
            api(projects.core.logging)
            api(projects.core.net)
            api(libs.kira.security.secrets)
            api(projects.domain.tools)
            implementation(projects.core.database)
            implementation(libs.ktor.client.core)
            api(libs.kotlinx.coroutines.core)
            api(libs.kotlinx.serialization.json)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.ktor.client.mock)
            implementation(projects.core.testing)
        }
    }
}

// libsodium Android host exclusion (runs on desktopTest and iosSimulatorArm64Test)
tasks.matching { it.name == "testAndroidHostTest" }.configureEach {
    (this as Test).filter.excludeTestsMatching("dev.kira.domain.backup.BackupAndDiagnosticsTest")
}
