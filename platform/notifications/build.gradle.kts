import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget

plugins {
    id("kira.kmp.library")
}

kotlin {
    (this as ExtensionAware).extensions.configure<KotlinMultiplatformAndroidLibraryTarget>("android") {
        androidResources.enable = true
    }
    sourceSets {
        commonMain.dependencies {
            api(projects.core.model)
            implementation(projects.core.common)
            api(projects.domain.notifications)
            implementation(libs.kotlinx.coroutines.core)
        }
    }
}
