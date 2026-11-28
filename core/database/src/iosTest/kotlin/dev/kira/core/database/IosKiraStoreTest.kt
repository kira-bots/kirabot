package dev.kira.core.database

class IosKiraStoreTest : KiraStoreContract() {
    override val factory: EncryptedDriverFactory = NativeEncryptedDriverFactory()
}
