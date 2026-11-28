package dev.kira.core.database

import androidx.test.core.app.ApplicationProvider
import android.content.Context

class AndroidEncryptedStoreTest : EncryptedStoreContract() {
    private val context: Context = ApplicationProvider.getApplicationContext()

    override val factory: EncryptedDriverFactory = AndroidEncryptedDriverFactory(context)

    override fun fileHeader(name: String): ByteArray = context.getDatabasePath(name).inputStream().use { input ->
        ByteArray(16).also { input.read(it) }
    }
}
