import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget

plugins {
    id("kira.kmp.compose")
}

kotlin {
    // Compose string resources (composeResources/values, values-ar) are packaged as Android resources too.
    (this as ExtensionAware).extensions.configure<KotlinMultiplatformAndroidLibraryTarget>("android") {
        androidResources.enable = true
    }
    sourceSets {
        commonMain.dependencies {
            api(projects.core.model)
            implementation(libs.kotlinx.serialization.json)
            api(libs.kira.markdown)
            api(libs.kira.ui.kit)
            api(libs.lifecycle.viewmodel)
            api(libs.kotlinx.coroutines.core)
            api(libs.compose.material3)
            // All user-facing English and Arabic text lives in composeResources (strings.xml per language).
            api(libs.compose.components.resources)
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

compose.resources {
    publicResClass = true
    packageOfResClass = "dev.kira.ui.designsystem.resources"
    generateResClass = always
}
