package dev.kira.core.database

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ProfileLockTest {
    /** #126: a second instance cannot take a data directory that is in use, and can once the first lets go. */
    @Test fun onlyOneHolderPerDataDirectory() {
        val dir = Files.createTempDirectory("kira-profile-lock").toFile()
        try {
            val first = assertNotNull(ProfileLock.tryAcquire(dir))
            assertNull(ProfileLock.tryAcquire(dir), "a second holder is refused while the first runs")
            assertNotNull(ProfileLock.tryAcquire(Files.createTempDirectory("kira-profile-other").toFile()), "other directories are unaffected").close()
            first.close()
            assertNotNull(ProfileLock.tryAcquire(dir), "the directory can be taken once the first holder is gone").close()
        } finally {
            dir.deleteRecursively()
        }
    }
}
