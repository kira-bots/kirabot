plugins {
    id("kira.kmp.library")
}

kotlin {
    android {
        withDeviceTestBuilder { sourceSetTreeName = "test" }.configure {
            instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        }
    }
    sourceSets {
        commonMain.dependencies {
            api(projects.core.secrets)
            implementation(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
        }
        androidMain.dependencies {
            implementation(libs.androidx.biometric)
            api(libs.androidx.fragment)
        }
        getByName("androidDeviceTest").dependencies {
            implementation(libs.androidx.test.runner)
            implementation(libs.androidx.test.core)
            implementation(libs.kotlinx.coroutines.test)
            implementation(kotlin("test"))
        }
        getByName("desktopMain").dependencies {
            implementation(libs.jna)
            implementation(libs.jna.platform)
        }
    }
}

// The Kotlin/Native simulator test binary is not an app bundle, so the Keychain refuses it. Xcode embeds
// simulator entitlements in a __TEXT,__entitlements section; do the same for the test executable only.
kotlin.targets.withType<org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget>().matching {
    it.name == "iosSimulatorArm64"
}.configureEach {
    binaries.getTest("DEBUG").linkerOpts(
        "-sectcreate", "__TEXT", "__entitlements", file("simulator-test.entitlements").absolutePath,
    )
}

// `simctl spawn --standalone` (the default) gives the test process no keychain (errSecNotAvailable), so run
// the keychain tests inside a booted simulator. The task boots its device first.
tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeSimulatorTest>().configureEach {
    standalone.set(false)
    providers.gradleProperty("kira.simulator.device").orNull?.let { device.set(it) }
    val deviceId = device
    doFirst {
        val boot = ProcessBuilder("xcrun", "simctl", "boot", deviceId.get()).redirectErrorStream(true).start()
        val output = boot.inputStream.bufferedReader().readText()
        if (boot.waitFor() != 0 && !output.contains("current state: Booted")) {
            throw GradleException("could not boot simulator ${deviceId.get()}: $output")
        }
        ProcessBuilder("xcrun", "simctl", "bootstatus", deviceId.get()).inheritIO().start().waitFor()
    }
}

// commonTest holds only the abstract contract; concrete runs are per platform.
tasks.matching { it.name == "testAndroidHostTest" }.configureEach {
    (this as Test).failOnNoDiscoveredTests.set(false)
}

// CI sets -Pkira.keystore.required=true where a secret service is provisioned, so "unavailable" fails the run.
tasks.matching { it.name == "desktopTest" }.configureEach {
    (this as Test).systemProperty(
        "kira.keystore.required",
        providers.gradleProperty("kira.keystore.required").getOrElse("false"),
    )
}
