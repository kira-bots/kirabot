plugins {
    id("kira.android.app")
}

android {
    namespace = "dev.kira.app"
    defaultConfig {
        // Placeholder identifier until the user confirms it (production-plan README, decision 7).
        applicationId = "dev.kira.app"
        versionCode = 1
        versionName = "0.1.0"
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            isDebuggable = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
        // Driven by ui-test-actions in CI (T-R1-CI-02). Test-only entry points live in src/uiTest and are
        // compiled into this build type only, never into release.
        create("uiTest") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".uitest"
            versionNameSuffix = "-uitest"
            matchingFallbacks += listOf("debug")
        }
    }
}

dependencies {
    implementation(projects.app.shared)
    implementation(libs.androidx.activity.compose)
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
}
