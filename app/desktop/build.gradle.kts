import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    id("kira.jvm.app")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
}

dependencies {
    implementation(projects.app.shared)
    implementation(projects.core.database)
    implementation(libs.kira.security.secrets)
    implementation(projects.domain.mcp)
    implementation(projects.integrations.mcpClient)
    implementation(projects.platform.audio)
    implementation(projects.platform.background)
    implementation(projects.platform.calendar)
    implementation(libs.kira.security.keystore)
    implementation(projects.platform.notifications)
    implementation(libs.kira.security.oauth.redirect)
    implementation(projects.platform.shareIn)
    implementation(libs.koin.core)
    implementation(compose.desktop.currentOs)
}

compose.desktop {
    application {
        mainClass = "dev.kira.desktop.MainKt"
        if (System.getProperty("os.name").startsWith("Windows")) {
            // Windows screen readers read Compose only through the Java Access Bridge, which is off by default.
            // Turning it on for Kira's own JVM saves users a global `jabswitch -enable` step (Issue #36).
            jvmArgs("-Djavax.accessibility.assistive_technologies=com.sun.java.accessibility.AccessBridge")
        }
        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
            packageName = "Kira"
            packageVersion = "0.1.0"
            description = "Kira personal assistant"
            vendor = "Kira"
            // jlink keeps only the modules Kira needs, plus what the JNA keystore and JDBC store use.
            // jdk.accessibility is the Java Access Bridge, the only way Windows screen readers can read Compose
            // Desktop (Issue #36). The Windows build turns it on for Kira's JVM (jvmArgs above).
            modules("java.sql", "jdk.unsupported", "java.naming", "jdk.accessibility")
            // CI experiments only (Issue #36, Linux ATK Wrapper): extra jlink modules, comma-separated.
            providers.gradleProperty("kira.desktop.extraModules").orNull
                ?.split(',')?.map(String::trim)?.filter(String::isNotEmpty)
                ?.let { modules(*it.toTypedArray()) }
            macOS {
                iconFile.set(project.file("icons/Kira.icns"))
                // Placeholder identifier until the user confirms it (production-plan README, decision 7).
                bundleID = "dev.kira.app"
                minimumSystemVersion = "14.0"
                dockName = "Kira"
                // jpackage on macOS refuses a version whose first number is 0, so internal macOS builds use
                // 1.0.0 until the release pipeline (T-R1-CI-04) stamps real versions.
                packageVersion = "1.0.0"
            }
            windows {
                iconFile.set(project.file("icons/Kira.ico"))
                menuGroup = "Kira"
                perUserInstall = true
                upgradeUuid = "6f7c1b1e-3f0e-4f8e-9a51-1d2c7c0b9a11"
            }
            linux {
                iconFile.set(project.file("src/main/resources/dev/kira/desktop/kira.png"))
                packageName = "kira"
            }
        }
    }
}
