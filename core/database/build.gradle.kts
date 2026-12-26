plugins {
    id("kira.kmp.library")
    alias(libs.plugins.sqldelight)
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
            implementation(libs.kira.security.crypto)
            api(libs.kira.security.secrets)
            api(libs.sqldelight.runtime)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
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

// The plain org.xerial:sqlite-jdbc is excluded from every module by the kira.quality convention.

// commonTest holds only the abstract contract; the Android host run has no concrete subclass (the real
// Android run is androidDeviceTest on an emulator), so an empty host run is expected here.
tasks.matching { it.name == "testAndroidHostTest" }.configureEach {
    (this as Test).failOnNoDiscoveredTests.set(false)
}

// The kill-loop durability test spawns child JVMs; iterations default to a quick run and CI raises them.
tasks.named<Test>("desktopTest") {
    systemProperty("kira.durability.iterations", providers.gradleProperty("kira.durability.iterations").getOrElse("25"))
    systemProperty(
        "kira.chat.durability.iterations",
        providers.gradleProperty("kira.chat.durability.iterations").getOrElse("20"),
    )
    // AT-CHAT-05 benchmark: a quick correctness run by default; integration.yml raises it to 100k messages.
    systemProperty("kira.search.bench.messages", providers.gradleProperty("kira.search.bench.messages").getOrElse("2000"))
    providers.gradleProperty("kira.search.bench.report").orNull?.let { systemProperty("kira.search.bench.report", it) }
}

// iOS: SQLite3MultipleCiphers is compiled from a pinned source archive and embedded through cinterop,
// replacing the system SQLite (which has no cipher). See native/build-sqlite3mc.sh.
val sqlite3mcDir = layout.buildDirectory.dir("sqlite3mc")
val buildSqlite3mc = tasks.register<Exec>("buildSqlite3mc") {
    description = "Builds the SQLite3MultipleCiphers static libraries for iOS."
    val xtoolTarget = providers.environmentVariable("XTOOL_KONAN_TARGET")
    val xtoolSdk = providers.environmentVariable("SDKROOT")
    inputs.property("xtoolTarget", xtoolTarget.orElse(""))
    inputs.property("xtoolSdk", xtoolSdk.orElse(""))
    inputs.property("xtoolIdentity", providers.environmentVariable("XTOOL_INPUT_DIGEST").orElse(""))
    onlyIf { System.getProperty("os.name").startsWith("Mac") || xtoolTarget.isPresent }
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

// Schema v1 (T-R1-DATA-02, architecture §5.3). No schema has shipped yet, so there is no snapshot to verify
// against. At the first release candidate, CI generates 1.db into src/commonMain/sqldelight/databases, it is
// committed, and verifyMigrations is switched on so every later .sqm is checked against it (AT-CI-04).
sqldelight {
    databases {
        create("KiraDatabase") {
            packageName.set("dev.kira.core.database.db")
            dialect(libs.sqldelight.dialect.sqlite338)
            schemaOutputDirectory.set(file("src/commonMain/sqldelight/databases"))
            verifyMigrations.set(false)
        }
    }
    // The iOS binaries link SQLite3MultipleCiphers through cinterop; SQLDelight must not add -lsqlite3.
    linkSqlite.set(false)
}
