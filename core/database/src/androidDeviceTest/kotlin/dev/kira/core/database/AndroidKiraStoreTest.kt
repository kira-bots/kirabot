package dev.kira.core.database

import androidx.test.core.app.ApplicationProvider

class AndroidKiraStoreTest : KiraStoreContract() {
    override val factory: EncryptedDriverFactory = AndroidEncryptedDriverFactory(ApplicationProvider.getApplicationContext())
}
