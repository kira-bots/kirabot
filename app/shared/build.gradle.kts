plugins {
    id("kira.kmp.compose")
}

kotlin {
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "KiraShared"
            isStatic = true
        }
    }
    sourceSets {
        commonMain.dependencies {
            implementation(projects.ui.designsystem)
            implementation(projects.core.common)
            implementation(projects.core.database)
            implementation(projects.core.logging)
            implementation(projects.core.net)
            implementation(projects.core.secrets)
            implementation(projects.domain.providers)
            implementation(projects.domain.usage)
            implementation(projects.providers.openai)
            implementation(projects.providers.anthropic)
            implementation(projects.providers.gemini)
            implementation(projects.providers.openaiCompatible)
            implementation(libs.koin.core)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
            implementation(projects.core.testing)
        }
    }
}
