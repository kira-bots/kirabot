plugins {
    id("kira.kmp.library")
}

// Shared fakes for unit tests only. The module rules allow it only from test configurations.
kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(projects.core.database)
            implementation(libs.kira.security.secrets)
            implementation(libs.kotlinx.coroutines.core)
        }
    }
}
