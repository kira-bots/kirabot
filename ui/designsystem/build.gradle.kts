plugins {
    id("kira.kmp.compose")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.core.model)
            api(libs.lifecycle.viewmodel)
            api(libs.kotlinx.coroutines.core)
            api(libs.compose.material3)
            // ADR-020: the only module that may depend on NativeCmpKit (checkModuleRules enforces it).
            implementation(libs.nativecmpkit.ui)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
        }
        getByName("desktopTest").dependencies {
            implementation(libs.compose.ui.test)
            implementation(compose.desktop.currentOs)
        }
    }
}
