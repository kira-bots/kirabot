plugins {
    id("kira.kmp.library")
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.core.model)
            api(projects.core.common)
            implementation(projects.core.logging)
            api(projects.core.crypto)
            api(projects.core.database)
            api(projects.core.secrets)
            api(projects.core.net)
            api(projects.domain.tools)
            api(projects.domain.mcp)
            implementation(libs.ktor.client.core)
            api(libs.kotlinx.coroutines.core)
            api(libs.kotlinx.serialization.json)
        }
        desktopMain.dependencies {
            implementation(libs.jna)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.ktor.client.mock)
            implementation(projects.core.testing)
        }
    }
}

// iOS: Rust `kira-ssh-bridge` is compiled to `libkira_ssh_bridge.a` and embedded through cinterop,
// mirroring `core/database/build.gradle.kts` for both macOS and Linux DarwinKit builds.
val kiraSshDir = layout.buildDirectory.dir("kira-ssh")
val buildKiraSsh = tasks.register<Exec>("buildKiraSsh") {
    description = "Builds the Rust kira-ssh-bridge static libraries for iOS."
    val xtoolTarget = providers.environmentVariable("XTOOL_KONAN_TARGET")
    val xtoolSdk = providers.environmentVariable("SDKROOT")
    inputs.property("xtoolTarget", xtoolTarget.orElse(""))
    inputs.property("xtoolSdk", xtoolSdk.orElse(""))
    inputs.property("xtoolIdentity", providers.environmentVariable("XTOOL_INPUT_DIGEST").orElse(""))
    onlyIf { System.getProperty("os.name").startsWith("Mac") || xtoolTarget.isPresent }
    inputs.file("native/build-kira-ssh.sh")
    inputs.dir(rootProject.file("daemon/kira-ssh-bridge/src"))
    inputs.file(rootProject.file("daemon/kira-ssh-bridge/Cargo.toml"))
    inputs.file(rootProject.file("daemon/kira-ssh-bridge/include/kira_ssh.h"))
    outputs.dir(kiraSshDir)
    commandLine("bash", file("native/build-kira-ssh.sh").path, kiraSshDir.get().asFile.path)
}

kotlin {
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.compilations.getByName("main").cinterops.create("kiraSsh") {
            defFile(file("src/nativeInterop/cinterop/kira_ssh.def"))
            includeDirs(rootProject.file("daemon/kira-ssh-bridge/include"))
            extraOpts("-libraryPath", kiraSshDir.get().dir(target.name).asFile.path)
        }
    }
}

tasks.matching { it.name.startsWith("cinteropKiraSsh") }.configureEach { dependsOn(buildKiraSsh) }
