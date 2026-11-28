package dev.kira.platform.keystore

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import dev.kira.core.secrets.SecretRef
import dev.kira.core.secrets.SecretStore
import dev.kira.core.secrets.SecretStoreException
import dev.kira.core.secrets.SecretStoreException.Kind
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Base64

/**
 * Secrets in the freedesktop Secret Service (GNOME Keyring, KWallet) through libsecret. Values are stored
 * base64-encoded because the libsecret password API is string-based. Linux is a Tier B platform: this
 * implementation backs CI-only builds in R1 (architecture §5.2).
 */
class LinuxSecretServiceSecretStore(
    private val application: String = DEFAULT_APPLICATION,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : SecretStore {
    private val mutex = Mutex()

    override suspend fun put(ref: SecretRef, value: ByteArray) = locked {
        val encoded = Base64.getEncoder().encodeToString(value)
        withAttributes(ref) { attrs ->
            val error = PointerByReference()
            val ok = Lib.secret.secret_password_storev_sync(
                Lib.schema, attrs, null, "Kira secret ${ref.value}", encoded, null, error,
            )
            throwIfError(error, "store")
            if (!ok) throw SecretStoreException(Kind.PLATFORM, "secret service store failed")
        }
    }

    override suspend fun get(ref: SecretRef): ByteArray? = locked {
        withAttributes(ref) { attrs ->
            val error = PointerByReference()
            val result = Lib.secret.secret_password_lookupv_sync(Lib.schema, attrs, null, error)
            throwIfError(error, "lookup")
            result?.let { p ->
                try {
                    Base64.getDecoder().decode(p.getString(0))
                } catch (e: IllegalArgumentException) {
                    throw SecretStoreException(Kind.CORRUPTED, "stored secret is not valid base64", e)
                } finally {
                    Lib.secret.secret_password_free(p)
                }
            }
        }
    }

    override suspend fun delete(ref: SecretRef) = locked {
        withAttributes(ref) { attrs ->
            val error = PointerByReference()
            Lib.secret.secret_password_clearv_sync(Lib.schema, attrs, null, error)
            throwIfError(error, "clear")
        }
    }

    override suspend fun list(prefix: String): List<SecretRef> = locked {
        withAttributes(null) { attrs ->
            val error = PointerByReference()
            val list = Lib.secret.secret_password_searchv_sync(Lib.schema, attrs, SEARCH_ALL, null, error)
            throwIfError(error, "search")
            val refs = mutableListOf<String>()
            var node = list
            while (node != null) {
                val item = node.getPointer(0)
                val table = Lib.secret.secret_retrievable_get_attributes(item)
                if (table != null) {
                    Lib.glib.g_hash_table_lookup(table, Lib.cstr(ATTR_REF))?.let { refs += it.getString(0) }
                    Lib.glib.g_hash_table_unref(table)
                }
                node = node.getPointer(Native.POINTER_SIZE.toLong())
            }
            if (list != null) Lib.glib.g_list_free_full(list, Lib.gObjectUnref)
            refs.filter { it.startsWith(prefix) }.sorted().map(::SecretRef)
        }
    }

    private fun <T> withAttributes(ref: SecretRef?, block: (Pointer) -> T): T {
        val keep = mutableListOf<Memory>()
        fun c(s: String) = Lib.cstr(s).also { keep += it }
        val table = Lib.glib.g_hash_table_new(Lib.strHash, Lib.strEqual)
            ?: throw SecretStoreException(Kind.PLATFORM, "g_hash_table_new failed")
        try {
            Lib.glib.g_hash_table_insert(table, c(ATTR_APP), c(application))
            if (ref != null) Lib.glib.g_hash_table_insert(table, c(ATTR_REF), c(ref.value))
            return block(table)
        } finally {
            Lib.glib.g_hash_table_unref(table)
            keep.clear()
        }
    }

    private fun throwIfError(error: PointerByReference, op: String) {
        val e = error.value ?: return
        // GError { GQuark domain; gint code; gchar *message; }
        val message = e.getPointer(8)?.getString(0) ?: "unknown"
        Lib.glib.g_error_free(e)
        val kind = if (message.contains("not provided", true) || message.contains("org.freedesktop.secrets", true)) {
            Kind.UNAVAILABLE
        } else {
            Kind.PLATFORM
        }
        throw SecretStoreException(kind, "secret service $op failed: $message")
    }

    private suspend fun <T> locked(block: () -> T): T = withContext(io) {
        mutex.withLock {
            try {
                block()
            } catch (e: LinkageError) {
                // UnsatisfiedLinkError, or ExceptionInInitializerError/NoClassDefFoundError from the JNA bindings.
                throw SecretStoreException(Kind.UNAVAILABLE, "libsecret-1 is not available", e)
            }
        }
    }

    @Suppress("FunctionName")
    private interface LibSecret : Library {
        fun secret_password_storev_sync(
            schema: Pointer, attributes: Pointer, collection: String?, label: String, password: String,
            cancellable: Pointer?, error: PointerByReference,
        ): Boolean

        fun secret_password_lookupv_sync(schema: Pointer, attributes: Pointer, cancellable: Pointer?, error: PointerByReference): Pointer?
        fun secret_password_clearv_sync(schema: Pointer, attributes: Pointer, cancellable: Pointer?, error: PointerByReference): Boolean
        fun secret_password_searchv_sync(
            schema: Pointer, attributes: Pointer, flags: Int, cancellable: Pointer?, error: PointerByReference,
        ): Pointer?

        fun secret_retrievable_get_attributes(self: Pointer): Pointer?
        fun secret_password_free(password: Pointer)
    }

    @Suppress("FunctionName")
    private interface GLib : Library {
        fun g_hash_table_new(hash: Pointer, equal: Pointer): Pointer?
        fun g_hash_table_insert(table: Pointer, key: Pointer, value: Pointer): Boolean
        fun g_hash_table_lookup(table: Pointer, key: Pointer): Pointer?
        fun g_hash_table_unref(table: Pointer)
        fun g_list_free_full(list: Pointer, free: Pointer)
        fun g_error_free(error: Pointer)
    }

    private object Lib {
        val secret: LibSecret = Native.load("secret-1", LibSecret::class.java)
        val glib: GLib = Native.load("glib-2.0", GLib::class.java)
        private val glibNative = NativeLibrary.getInstance("glib-2.0")
        val strHash: Pointer = glibNative.getFunction("g_str_hash")
        val strEqual: Pointer = glibNative.getFunction("g_str_equal")
        val gObjectUnref: Pointer = NativeLibrary.getInstance("gobject-2.0").getFunction("g_object_unref")

        private val schemaStrings = listOf(cstr(SCHEMA_NAME), cstr(ATTR_APP), cstr(ATTR_REF))

        /**
         * `SecretSchema { const gchar *name; SecretSchemaFlags flags; SecretSchemaAttribute attributes[32];
         * gint reserved; gpointer reserved1..7; }` with `SecretSchemaAttribute { const gchar *name; int type; }`.
         */
        val schema: Pointer = run {
            val ptr = Native.POINTER_SIZE.toLong()
            val attrSize = ptr * 2 // pointer + int, padded to pointer alignment
            val size = ptr * 2 + attrSize * 32 + ptr + ptr * 7
            Memory(size).apply {
                clear()
                setPointer(0, schemaStrings[0])
                setInt(ptr, 0) // SECRET_SCHEMA_NONE
                setPointer(ptr * 2, schemaStrings[1])
                setInt(ptr * 2 + ptr, 0) // SECRET_SCHEMA_ATTRIBUTE_STRING
                setPointer(ptr * 2 + attrSize, schemaStrings[2])
                setInt(ptr * 2 + attrSize + ptr, 0)
            }
        }

        fun cstr(s: String): Memory {
            val bytes = s.encodeToByteArray()
            return Memory(bytes.size + 1L).apply {
                write(0, bytes, 0, bytes.size)
                setByte(bytes.size.toLong(), 0)
            }
        }
    }

    private companion object {
        const val DEFAULT_APPLICATION = "dev.kira"
        const val SCHEMA_NAME = "dev.kira.Secret"
        const val ATTR_APP = "app"
        const val ATTR_REF = "ref"
        const val SEARCH_ALL = 1 shl 1 // SECRET_SEARCH_ALL
    }
}
