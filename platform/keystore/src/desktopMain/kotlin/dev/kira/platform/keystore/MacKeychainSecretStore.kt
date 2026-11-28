package dev.kira.platform.keystore

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.platform.mac.CoreFoundation
import com.sun.jna.platform.mac.CoreFoundation.CFArrayRef
import com.sun.jna.platform.mac.CoreFoundation.CFDataRef
import com.sun.jna.platform.mac.CoreFoundation.CFDictionaryRef
import com.sun.jna.platform.mac.CoreFoundation.CFIndex
import com.sun.jna.platform.mac.CoreFoundation.CFMutableDictionaryRef
import com.sun.jna.platform.mac.CoreFoundation.CFStringRef
import com.sun.jna.platform.mac.CoreFoundation.CFTypeRef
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

/**
 * Generic-password items in the macOS Keychain, one per secret, through Security.framework.
 *
 * Items use `kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly` and are never synchronized. With
 * [useDataProtectionKeychain] the items go to the data-protection keychain, which needs a signed app with a
 * keychain access group; unsigned development runs use the login keychain.
 */
class MacKeychainSecretStore(
    private val service: String = DEFAULT_SERVICE,
    private val useDataProtectionKeychain: Boolean = false,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : SecretStore {
    private val mutex = Mutex()

    override suspend fun put(ref: SecretRef, value: ByteArray) = locked {
        withDict(base(ref)) { query ->
            withCf(data(value)) { data ->
                withDict(mutableMapOf<CFTypeRef, CFTypeRef>(sec("kSecValueData") to data)) { update ->
                    var status = Sec.lib.SecItemUpdate(query, update)
                    if (status == ERR_ITEM_NOT_FOUND) {
                        query.setValue(sec("kSecValueData"), data)
                        query.setValue(sec("kSecAttrAccessible"), sec("kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly"))
                        status = Sec.lib.SecItemAdd(query, null)
                    }
                    check(status, "store")
                }
            }
        }
    }

    override suspend fun get(ref: SecretRef): ByteArray? = locked {
        val q = base(ref).apply {
            put(sec("kSecReturnData"), cfTrue)
            put(sec("kSecMatchLimit"), sec("kSecMatchLimitOne"))
        }
        withDict(q) { query ->
            val out = PointerByReference()
            when (val status = Sec.lib.SecItemCopyMatching(query, out)) {
                ERR_ITEM_NOT_FOUND -> null
                0 -> withCf(CFDataRef(out.value)) { d ->
                    val n = d.length
                    if (n == 0) ByteArray(0) else d.bytePtr.getByteArray(0, n)
                }
                else -> fail(status, "read")
            }
        }
    }

    override suspend fun delete(ref: SecretRef) = locked {
        withDict(base(ref)) { query ->
            val status = Sec.lib.SecItemDelete(query)
            if (status != ERR_ITEM_NOT_FOUND) check(status, "delete")
        }
    }

    override suspend fun list(prefix: String): List<SecretRef> = locked {
        val q = base(null).apply {
            put(sec("kSecReturnAttributes"), cfTrue)
            put(sec("kSecMatchLimit"), sec("kSecMatchLimitAll"))
        }
        withDict(q) { query ->
            val out = PointerByReference()
            when (val status = Sec.lib.SecItemCopyMatching(query, out)) {
                ERR_ITEM_NOT_FOUND -> emptyList()
                0 -> withCf(CFArrayRef(out.value)) { array ->
                    (0 until array.count).mapNotNull { i ->
                        val item = CFDictionaryRef(array.getValueAtIndex(i))
                        item.getValue(sec("kSecAttrAccount"))?.let { CFStringRef(it).stringValue() }
                    }.filter { it.startsWith(prefix) }.sorted().map(::SecretRef)
                }
                else -> fail(status, "list")
            }
        }
    }

    private fun base(ref: SecretRef?): MutableMap<CFTypeRef, CFTypeRef> {
        val m = mutableMapOf<CFTypeRef, CFTypeRef>(
            sec("kSecClass") to sec("kSecClassGenericPassword"),
            sec("kSecAttrService") to string(service),
            sec("kSecAttrSynchronizable") to cfFalse,
        )
        if (ref != null) m[sec("kSecAttrAccount")] = string(ref.value)
        if (useDataProtectionKeychain) m[sec("kSecUseDataProtectionKeychain")] = cfTrue
        return m
    }

    private suspend fun <T> locked(block: () -> T): T = withContext(io) {
        mutex.withLock {
            try {
                block()
            } catch (e: LinkageError) {
                throw SecretStoreException(Kind.UNAVAILABLE, "Security.framework is not available", e)
            }
        }
    }

    private fun check(status: Int, op: String) {
        if (status != 0) fail(status, op)
    }

    private fun fail(status: Int, op: String): Nothing {
        val kind = when (status) {
            ERR_INTERACTION_NOT_ALLOWED, ERR_NOT_AVAILABLE, ERR_NO_SUCH_KEYCHAIN -> Kind.UNAVAILABLE
            ERR_DECODE -> Kind.CORRUPTED
            else -> Kind.PLATFORM
        }
        throw SecretStoreException(kind, "keychain $op failed with OSStatus $status")
    }

    @Suppress("FunctionName")
    private interface Security : Library {
        fun SecItemAdd(attributes: CFDictionaryRef, result: PointerByReference?): Int
        fun SecItemUpdate(query: CFDictionaryRef, attributesToUpdate: CFDictionaryRef): Int
        fun SecItemCopyMatching(query: CFDictionaryRef, result: PointerByReference): Int
        fun SecItemDelete(query: CFDictionaryRef): Int
    }

    private object Sec {
        val lib: Security = Native.load("Security", Security::class.java)
        val native: NativeLibrary = NativeLibrary.getInstance("Security")
        val cf: NativeLibrary = NativeLibrary.getInstance("CoreFoundation")
        val constants = HashMap<String, CFTypeRef>()
    }

    private companion object {
        const val DEFAULT_SERVICE = "dev.kira.secrets"
        const val ERR_ITEM_NOT_FOUND = -25300
        const val ERR_INTERACTION_NOT_ALLOWED = -25308
        const val ERR_NOT_AVAILABLE = -25291
        const val ERR_NO_SUCH_KEYCHAIN = -25294
        const val ERR_DECODE = -26275

        val cfTrue: CFTypeRef by lazy { CFTypeRef(Sec.cf.getGlobalVariableAddress("kCFBooleanTrue").getPointer(0)) }
        val cfFalse: CFTypeRef by lazy { CFTypeRef(Sec.cf.getGlobalVariableAddress("kCFBooleanFalse").getPointer(0)) }

        /** A Security.framework constant such as `kSecClass`. Constants are never released. */
        fun sec(name: String): CFTypeRef = synchronized(Sec.constants) {
            Sec.constants.getOrPut(name) { CFTypeRef(Sec.native.getGlobalVariableAddress(name).getPointer(0)) }
        }

        fun string(s: String): CFTypeRef = CFStringRef.createCFString(s)

        fun data(bytes: ByteArray): CFDataRef {
            val mem = if (bytes.isEmpty()) null else Memory(bytes.size.toLong()).apply { write(0, bytes, 0, bytes.size) }
            try {
                return CoreFoundation.INSTANCE.CFDataCreate(null, mem, CFIndex(bytes.size.toLong()))
            } finally {
                mem?.clear()
                mem?.close()
            }
        }

        /** Builds a CF dictionary from [entries], runs [block], then releases the dictionary and owned values. */
        fun <T> withDict(entries: Map<CFTypeRef, CFTypeRef>, block: (CFMutableDictionaryRef) -> T): T {
            val dict = CoreFoundation.INSTANCE.CFDictionaryCreateMutable(
                null,
                CFIndex(entries.size.toLong()),
                Sec.cf.getGlobalVariableAddress("kCFTypeDictionaryKeyCallBacks"),
                Sec.cf.getGlobalVariableAddress("kCFTypeDictionaryValueCallBacks"),
            )
            entries.forEach { (k, v) -> dict.setValue(k, v) }
            try {
                return block(dict)
            } finally {
                dict.release()
                // Strings created for this call are owned here; the dictionary held its own retain.
                entries.values.filterIsInstance<CFStringRef>().forEach { it.release() }
            }
        }

        fun <R : CFTypeRef, T> withCf(ref: R, block: (R) -> T): T = try {
            block(ref)
        } finally {
            ref.release()
        }
    }
}
