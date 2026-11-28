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
            api(projects.core.model)
            implementation(projects.core.common)
            api(libs.sqldelight.runtime)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
        }
        androidMain.dependencies {
            implementation(libs.sqldelight.android.driver)
            implementation(libs.sqlcipher.android)
            implementation(libs.androidx.sqlite)
        }
        getByName("androidDeviceTest").dependencies {
            implementation(libs.androidx.test.runner)
            implementation(libs.androidx.test.core)
            implementation(kotlin("test"))
        }
        getByName("desktopMain").dependencies {
            implementation(libs.sqldelight.sqlite.driver)
            implementation(libs.sqlite.jdbc.mc)
        }
        iosMain.dependencies {
            implementation(libs.sqldelight.native.driver)
        }
    }
}

// sqlite-driver brings org.xerial:sqlite-jdbc; the encrypting fork ships the same org.sqlite classes,
// so the plain one must never reach the desktop classpath.
configurations.matching { it.name.startsWith("desktop") }.configureEach {
    exclude(group = "org.xerial", module = "sqlite-jdbc")
}

// commonTest holds only the abstract contract; the Android host run has no concrete subclass (the real
// Android run is androidDeviceTest on an emulator), so an empty host run is expected here.
tasks.matching { it.name == "testAndroidHostTest" }.configureEach {
    (this as Test).failOnNoDiscoveredTests.set(false)
}

// The kill-loop durability test spawns child JVMs; iterations default to a quick run and CI raises them.
tasks.named<Test>("desktopTest") {
    systemProperty("kira.durability.iterations", providers.gradleProperty("kira.durability.iterations").getOrElse("25"))
}

// iOS: SQLiter needs an SQLite to link against. This is the system SQLite, which has no cipher, so
// NativeEncryptedDriverFactory refuses to open (fail closed). The DATA-01 iOS follow-up replaces this line
// with a SQLCipher or SQLite3MC static library.
kotlin {
    targets.withType<org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget>().configureEach {
        binaries.all { linkerOpts("-lsqlite3") }
    }
}
