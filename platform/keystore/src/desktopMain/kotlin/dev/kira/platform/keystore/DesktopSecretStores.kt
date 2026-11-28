package dev.kira.platform.keystore

import dev.kira.core.secrets.SecretStore
import dev.kira.core.secrets.SecretStoreException
import java.nio.file.Path
import java.nio.file.Paths

/** Picks the platform secret service for the JVM desktop build (architecture §5.2). */
object DesktopSecretStores {
    fun forCurrentOs(appDataDir: Path = defaultAppDataDir()): SecretStore {
        val os = System.getProperty("os.name").lowercase()
        return when {
            os.contains("mac") -> MacKeychainSecretStore()
            os.contains("windows") -> WindowsDpapiSecretStore(appDataDir.resolve("secrets"))
            os.contains("linux") -> LinuxSecretServiceSecretStore()
            else -> throw SecretStoreException(SecretStoreException.Kind.UNAVAILABLE, "no secret service for $os")
        }
    }

    fun defaultAppDataDir(): Path {
        val os = System.getProperty("os.name").lowercase()
        val home = System.getProperty("user.home")
        return when {
            os.contains("mac") -> Paths.get(home, "Library", "Application Support", "Kira")
            os.contains("windows") -> Paths.get(System.getenv("LOCALAPPDATA") ?: "$home\\AppData\\Local", "Kira")
            else -> Paths.get(System.getenv("XDG_DATA_HOME") ?: "$home/.local/share", "kira")
        }
    }
}
