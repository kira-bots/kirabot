plugins {
    id("kira.kmp.compose")
    alias(libs.plugins.kotlin.serialization)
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
            implementation(libs.navigationevent.compose)
            implementation(projects.ui.designsystem)
            implementation(projects.ui.featureChat)
            implementation(projects.ui.featureSearch)
            implementation(projects.ui.featureMemory)
            implementation(projects.ui.featureMachines)
            implementation(projects.ui.featureVoice)
            implementation(projects.ui.featureMcp)
            implementation(projects.ui.featureInbox)
            implementation(projects.ui.featureOnboarding)
            implementation(projects.ui.featureSettings)
            implementation(projects.core.common)
            implementation(projects.core.crypto)
            implementation(projects.core.database)
            implementation(projects.core.logging)
            implementation(projects.core.model)
            implementation(projects.core.net)
            implementation(projects.core.secrets)
            implementation(projects.domain.backup)
            implementation(projects.domain.conversations)
            implementation(projects.domain.mcp)
            implementation(projects.domain.memory)
            implementation(projects.domain.notifications)
            implementation(projects.domain.orchestrator)
            implementation(projects.domain.providers)
            implementation(projects.domain.t3)
            implementation(projects.domain.tools)
            implementation(projects.domain.usage)
            implementation(projects.domain.voice)
            implementation(projects.integrations.mcpClient)
            implementation(projects.integrations.t3code)
            implementation(projects.integrations.daemonClient)
            implementation(projects.platform.audio)
            implementation(projects.platform.background)
            implementation(projects.platform.browser)
            implementation(projects.platform.calendar)
            implementation(projects.platform.keystore)
            implementation(projects.platform.notifications)
            implementation(projects.platform.oauthRedirect)
            implementation(projects.platform.pdf)
            implementation(projects.platform.shareIn)
            implementation(projects.providers.openai)
            implementation(projects.providers.anthropic)
            implementation(projects.providers.gemini)
            implementation(projects.providers.openaiCompatible)
            implementation(libs.koin.core)
            implementation(libs.kotlinx.datetime)
            implementation(libs.kotlinx.serialization.json)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
            implementation(projects.core.testing)
        }
        getByName("desktopTest").dependencies {
            // Compose UI tests of the real app shell (Issue #37).
            implementation(libs.compose.ui.test)
            implementation(compose.desktop.currentOs)
        }
    }
}

// `:core:database` builds its iOS cinterop (`sqlite3mc`) and iosMain metadata on macOS hosts only;
// skip compiling `:app:shared`'s iOS metadata on non-macOS hosts (full iOS compilation, simulator
// tests, and `KiraShared` framework linking are verified on macOS in `pr.yml`).
tasks.matching { it.name == "compileIosMainKotlinMetadata" }.configureEach {
    onlyIf { System.getProperty("os.name").startsWith("Mac") }
}

// AT-ORCH-06's latency gate times Kira's own work in milliseconds. `build` runs many test workers at once, so the gate
// runs only as its own pr.yml step on an otherwise idle runner, with -Pkira.latencyGate; there it is the only test.
val latencyGate = providers.gradleProperty("kira.latencyGate").isPresent
tasks.withType<Test>().matching { it.name == "desktopTest" }.configureEach {
    // The tests' loopback providers are JDK HttpServers, which leave Nagle's algorithm on, so a streamed reply's
    // small writes could wait for the client's delayed ACK. Streaming providers send with it off; so do these.
    // Kira's own client turns it off in core/net (NoDelaySocketFactory).
    systemProperty("sun.net.httpserver.nodelay", "true")
    filter {
        if (latencyGate) {
            includeTestsMatching("dev.kira.app.OrchestrationOverheadTest")
        } else {
            excludeTestsMatching("dev.kira.app.OrchestrationOverheadTest")
        }
    }
    if (latencyGate) {
        // The step's log carries the measured numbers and, on failure, the whole assertion message.
        testLogging {
            showStandardStreams = true
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
            events("passed", "failed")
        }
    }
}
