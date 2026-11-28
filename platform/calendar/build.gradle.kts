plugins {
    id("kira.kmp.library")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.core.model)
            api(projects.domain.notifications)
            implementation(libs.kotlinx.coroutines.core)
        }
    }
}
