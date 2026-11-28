package dev.kira.platform.keystore

import dev.kira.core.secrets.SecretStore

class KeychainSecretStoreTest : SecretStoreContract() {
    override val store: SecretStore = KeychainSecretStore(service = "dev.kira.secrets.test")
}
