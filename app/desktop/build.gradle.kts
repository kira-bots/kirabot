import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    id("kira.jvm.app")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
}

dependencies {
    implementation(projects.app.shared)
    implementation(compose.desktop.currentOs)
}

compose.desktop {
    application {
        mainClass = "dev.kira.desktop.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
            packageName = "Kira"
            packageVersion = "0.1.0"
        }
    }
}
