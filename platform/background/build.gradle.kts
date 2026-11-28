plugins {
    id("kira.kmp.library")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.core.model)
            implementation(projects.core.common)
            api(projects.domain.notifications)
            implementation(libs.kotlinx.coroutines.core)
        }
    }
}
