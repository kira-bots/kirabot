import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    id("kira.jvm.app")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
}

dependencies {
    implementation(projects.app.shared)
    implementation(projects.core.database)
    implementation(projects.core.secrets)
    implementation(projects.platform.audio)
    implementation(projects.platform.background)
    implementation(projects.platform.calendar)
    implementation(projects.platform.keystore)
    implementation(projects.platform.notifications)
    implementation(projects.platform.shareIn)
    implementation(libs.koin.core)
    implementation(compose.desktop.currentOs)
}

compose.desktop {
    application {
        mainClass = "dev.kira.desktop.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
            packageName = "Kira"
            packageVersion = "0.1.0"
            description = "Kira personal assistant"
            vendor = "Kira"
            // jlink keeps only the modules Kira needs, plus what the JNA keystore and JDBC store use.
            // jdk.accessibility is the Java Access Bridge, the only way Windows screen readers can read Compose
            // Desktop (Issue #36). Users or installers still have to turn it on with `jabswitch -enable`.
            modules("java.sql", "jdk.unsupported", "java.naming", "jdk.accessibility")
            macOS {
                // Placeholder identifier until the user confirms it (production-plan README, decision 7).
                bundleID = "dev.kira.app"
                minimumSystemVersion = "14.0"
                dockName = "Kira"
                // jpackage on macOS refuses a version whose first number is 0, so internal macOS builds use
                // 1.0.0 until the release pipeline (T-R1-CI-04) stamps real versions.
                packageVersion = "1.0.0"
            }
            windows {
                menuGroup = "Kira"
                perUserInstall = true
                upgradeUuid = "6f7c1b1e-3f0e-4f8e-9a51-1d2c7c0b9a11"
            }
            linux {
                packageName = "kira"
            }
        }
    }
}
