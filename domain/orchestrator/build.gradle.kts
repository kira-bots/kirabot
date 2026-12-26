plugins {
    id("kira.kmp.library")
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.core.model)
            api(projects.core.common)
            api(projects.domain.providers)
            api(projects.domain.tools)
            api(projects.domain.conversations)
            api(projects.domain.usage)
            api(projects.domain.memory)
            implementation(libs.kira.security.crypto)
            implementation(projects.core.database)
            implementation(projects.core.logging)
            implementation(projects.core.net)
            implementation(libs.kira.security.secrets)
            implementation(libs.kotlinx.datetime)
            api(libs.kotlinx.coroutines.core)
            api(libs.kotlinx.serialization.json)
            api(libs.kira.browser.core)
            api(libs.kira.browser.remote)
            api(libs.kira.agent.orchestrator)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.ktor.client.mock)
            implementation(projects.core.testing)
        }
    }
}
