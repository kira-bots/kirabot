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
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
}

dependencies {
    implementation(projects.app.shared)
    implementation(libs.androidx.activity.compose)
}
