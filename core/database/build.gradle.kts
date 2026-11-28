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
            api(projects.core.secrets)
            api(libs.sqldelight.runtime)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
            implementation(projects.core.testing)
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

// iOS: SQLite3MultipleCiphers is compiled from a pinned source archive and embedded through cinterop,
// replacing the system SQLite (which has no cipher). See native/build-sqlite3mc.sh.
val sqlite3mcDir = layout.buildDirectory.dir("sqlite3mc")
val buildSqlite3mc = tasks.register<Exec>("buildSqlite3mc") {
    description = "Builds the SQLite3MultipleCiphers static libraries for iOS."
    onlyIf { System.getProperty("os.name").startsWith("Mac") }
    inputs.file("native/build-sqlite3mc.sh")
    outputs.dir(sqlite3mcDir)
    commandLine("bash", file("native/build-sqlite3mc.sh").path, sqlite3mcDir.get().asFile.path)
}

kotlin {
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.compilations.getByName("main").cinterops.create("sqlite3mc") {
            defFile(file("src/nativeInterop/cinterop/sqlite3mc.def"))
            includeDirs(file("native"))
            extraOpts("-libraryPath", sqlite3mcDir.get().dir(target.name).asFile.path)
        }
    }
}

tasks.matching { it.name.startsWith("cinteropSqlite3mc") }.configureEach { dependsOn(buildSqlite3mc) }
