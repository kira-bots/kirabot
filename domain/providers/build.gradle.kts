plugins {
    id("kira.kmp.library")
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.core.model)
            api(projects.core.common)
            api(libs.kira.security.secrets)
            api(projects.core.net)
            implementation(projects.core.database)
            implementation(libs.kira.security.crypto)
            implementation(projects.core.logging)
            api(libs.kotlinx.coroutines.core)
            api(libs.kotlinx.serialization.json)
            implementation(libs.ktor.client.core)
            api(libs.kira.llm.core)
            api(libs.kira.llm.openai)
            api(libs.kira.llm.anthropic)
            api(libs.kira.llm.gemini)
            api(libs.kira.llm.openai.compatible)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.ktor.client.mock)
            implementation(projects.core.testing)
        }
    }
}

// libsodium's Android artifact ships Android .so files, which a desktop JVM cannot load, so the Android host
// test run skips tests that verify Ed25519 signatures. They run on desktop JVM and the iOS simulator.
tasks.matching { it.name == "testAndroidHostTest" }.configureEach {
    (this as Test).filter.excludeTestsMatching("dev.kira.domain.providers.CatalogServiceTest")
}
