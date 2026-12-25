package dev.kira.platform.keystore

import dev.kira.core.secrets.SecretRef
import dev.kira.core.secrets.SecretStore
import dev.kira.core.secrets.SecretStoreException
import dev.kira.core.secrets.SecretStoreException.Kind
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.toKString
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import platform.CoreFoundation.CFArrayGetCount
import platform.CoreFoundation.CFArrayGetValueAtIndex
import platform.CoreFoundation.CFArrayRef
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionaryGetValue
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFStringGetCString
import platform.CoreFoundation.CFStringGetLength
import platform.CoreFoundation.CFStringGetMaximumSizeForEncoding
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFTypeRef
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanFalse
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.SecItemUpdate
import platform.Security.errSecInteractionNotAllowed
import platform.Security.errSecItemNotFound
import platform.Security.errSecMissingEntitlement
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessGroup
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessGroup
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecAttrSynchronizable
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitAll
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecReturnAttributes
import platform.Security.kSecReturnData
import platform.Security.kSecValueData
import platform.posix.uint8_tVar

/**
 * Generic-password Keychain items, one per secret, with `kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`
 * and no iCloud synchronization (architecture §5.2). Items are excluded from device-to-device migration.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
class KeychainSecretStore(
    private val service: String = DEFAULT_SERVICE,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val accessGroup: String? = null,
) : SecretStore {
    private val mutex = Mutex()

    override suspend fun put(ref: SecretRef, value: ByteArray) = locked {
        val data = cfData(value)
        try {
            withQuery(ref) { query ->
                val update = dict(listOf(kSecValueData to data))
                var status = try {
                    SecItemUpdate(query, update)
                } finally {
                    CFRelease(update)
                }
                if (status == errSecItemNotFound) {
                    CFDictionaryAddValue(query, kSecValueData, data)
                    CFDictionaryAddValue(query, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
                    status = SecItemAdd(query, null)
                }
                check(status, "store")
            }
        } finally {
            CFRelease(data)
        }
    }

    override suspend fun get(ref: SecretRef): ByteArray? = locked {
        withQuery(ref, kSecReturnData to kCFBooleanTrue, kSecMatchLimit to kSecMatchLimitOne) { query ->
            memScoped {
                val out = alloc<CFTypeRefVar>()
                when (val status = SecItemCopyMatching(query, out.ptr)) {
                    errSecItemNotFound -> null
                    errSecSuccess -> {
                        val data: CFDataRef = out.value!!.reinterpret()
                        try {
                            val n = CFDataGetLength(data).toInt()
                            if (n == 0) ByteArray(0) else CFDataGetBytePtr(data)!!.reinterpret<ByteVar>().readBytes(n)
                        } finally {
                            CFRelease(data)
                        }
                    }
                    else -> fail(status, "read")
                }
            }
        }
    }

    override suspend fun delete(ref: SecretRef) = locked {
        withQuery(ref) { query ->
            val status = SecItemDelete(query)
            if (status != errSecItemNotFound) check(status, "delete")
        }
    }

    override suspend fun list(prefix: String): List<SecretRef> = locked {
        withQuery(null, kSecReturnAttributes to kCFBooleanTrue, kSecMatchLimit to kSecMatchLimitAll) { query ->
            memScoped {
                val out = alloc<CFTypeRefVar>()
                when (val status = SecItemCopyMatching(query, out.ptr)) {
                    errSecItemNotFound -> emptyList()
                    errSecSuccess -> {
                        val array: CFArrayRef = out.value!!.reinterpret()
                        try {
                            (0 until CFArrayGetCount(array).toInt()).mapNotNull { i ->
                                val item: CFDictionaryRef = CFArrayGetValueAtIndex(array, i.convert())!!.reinterpret()
                                CFDictionaryGetValue(item, kSecAttrAccount)?.let { kString(it.reinterpret()) }
                            }.filter { it.startsWith(prefix) }.sorted().map(::SecretRef)
                        } finally {
                            CFRelease(array)
                        }
                    }
                    else -> fail(status, "list")
                }
            }
        }
    }

    private fun <T> withQuery(ref: SecretRef?, vararg extra: Pair<CFStringRef?, CFTypeRef?>, block: (CFMutableDictionaryRef) -> T): T {
        val serviceRef = cfString(service)
        val accountRef = ref?.let { cfString(it.value) }
        val accessGroupRef = accessGroup?.trim()?.takeIf { it.isNotEmpty() }?.let(::cfString)
        val entries = buildList {
            add(kSecClass to kSecClassGenericPassword)
            add(kSecAttrService to serviceRef)
            add(kSecAttrSynchronizable to kCFBooleanFalse)
            if (accountRef != null) add(kSecAttrAccount to accountRef)
            if (accessGroupRef != null) add(kSecAttrAccessGroup to accessGroupRef)
            addAll(extra)
        }
        val query = dict(entries)
        try {
            return block(query)
        } finally {
            CFRelease(query)
            CFRelease(serviceRef)
            accountRef?.let(::CFRelease)
            accessGroupRef?.let(::CFRelease)
        }
    }

    private suspend fun <T> locked(block: () -> T): T = withContext(io) { mutex.withLock { block() } }

    private fun check(status: Int, op: String) {
        if (status != errSecSuccess) fail(status, op)
    }

    private fun fail(status: Int, op: String): Nothing {
        val kind = when (status) {
            errSecInteractionNotAllowed -> Kind.UNAVAILABLE // device locked before first unlock
            errSecMissingEntitlement -> Kind.UNAVAILABLE
            else -> Kind.PLATFORM
        }
        throw SecretStoreException(kind, "keychain $op failed with OSStatus $status")
    }

    private companion object {
        const val DEFAULT_SERVICE = "dev.kira.secrets"

        fun dict(entries: List<Pair<CFStringRef?, CFTypeRef?>>): CFMutableDictionaryRef {
            val d = CFDictionaryCreateMutable(null, entries.size.convert(), kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)!!
            entries.forEach { (k, v) -> CFDictionaryAddValue(d, k, v) }
            return d
        }

        fun cfString(s: String): CFStringRef = CFStringCreateWithCString(null, s, kCFStringEncodingUTF8)!!

        fun cfData(bytes: ByteArray): CFDataRef = if (bytes.isEmpty()) {
            CFDataCreate(null, null, 0)!!
        } else {
            bytes.usePinned { CFDataCreate(null, it.addressOf(0).reinterpret<uint8_tVar>(), bytes.size.convert())!! }
        }

        fun kString(s: CFStringRef): String = memScoped {
            val max = CFStringGetMaximumSizeForEncoding(CFStringGetLength(s), kCFStringEncodingUTF8) + 1
            val buf = allocArray<ByteVar>(max)
            if (!CFStringGetCString(s, buf, max, kCFStringEncodingUTF8)) error("unreadable keychain account")
            buf.toKString()
        }
    }
}
