plugins {
    id("kira.kmp.library")
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.core.model)
            api(projects.core.common)
            api(projects.core.crypto)
            api(projects.core.logging)
            api(projects.core.net)
            api(projects.core.secrets)
            api(projects.core.database)
            api(projects.domain.providers)
            api(projects.domain.conversations)
            api(projects.domain.orchestrator)
            api(projects.domain.tools)
            api(projects.domain.memory)
            api(projects.domain.mcp)
            api(projects.domain.t3)
            api(projects.domain.voice)
            api(projects.domain.notifications)
            api(projects.domain.backup)
            api(projects.domain.usage)
            api(projects.platform.audio)
            api(projects.platform.pdf)
            api(libs.kotlinx.coroutines.core)
            api(libs.kotlinx.serialization.json)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
            implementation(projects.core.testing)
            implementation(projects.providers.openai)
            implementation(projects.providers.gemini)
            implementation(projects.providers.anthropic)
            implementation(projects.providers.openaiCompatible)
            implementation(projects.integrations.mcpClient)
            implementation(projects.integrations.t3code)
            implementation(projects.integrations.daemonClient)
            implementation(libs.ktor.client.mock)
        }
    }
}

// libsodium Android host exclusion (desktopTest + iosSimulatorArm64Test execute all suites)
tasks.matching { it.name == "testAndroidHostTest" }.configureEach {
    (this as Test).failOnNoDiscoveredTests.set(false)
}

// Forward native SSH bridge library path from Gradle CLI into the forked desktopTest JVM.
tasks.withType<Test>().matching { it.name == "desktopTest" }.configureEach {
    providers.systemProperty("kira.ssh.bridge.path").orNull
        ?.takeIf { it.isNotBlank() }
        ?.let { systemProperty("kira.ssh.bridge.path", it) }
}
