plugins {
    id("kira.kmp.library")
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.core.model)
            api(projects.core.common)
            api(libs.kira.security.crypto)
            api(libs.kira.security.secrets)
            api(projects.core.net)
            api(libs.kira.mcp.core)
            api(libs.kira.mcp.client)
            api(projects.domain.orchestrator)
            api(projects.domain.tools)
            implementation(projects.core.database)
            api(libs.kotlinx.coroutines.core)
            api(libs.kotlinx.serialization.json)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
            implementation(projects.core.testing)
        }
    }
}
