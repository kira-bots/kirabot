plugins {
    id("kira.kmp.library")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(libs.kotlinx.serialization.json)
            implementation(projects.core.common)
            implementation(libs.libsodium.bindings)
            implementation(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

// libsodium's Android artifact ships Android .so files, which a desktop JVM cannot load, so the Android host
// run skips the Ed25519 suite. It runs on the JVM desktop and iOS simulator targets.
tasks.matching { it.name == "testAndroidHostTest" }.configureEach {
    (this as Test).filter.excludeTestsMatching("dev.kira.core.crypto.Ed25519Test")
    (this as Test).filter.excludeTestsMatching("dev.kira.core.crypto.SymmetricCryptoTest")
    (this as Test).filter.excludeTestsMatching("dev.kira.core.crypto.KiraLinkCryptoTest")
}
