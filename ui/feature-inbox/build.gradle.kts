plugins {
    id("kira.kmp.compose")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(projects.ui.designsystem)
            implementation(libs.kotlinx.datetime)
        }
    }
}
