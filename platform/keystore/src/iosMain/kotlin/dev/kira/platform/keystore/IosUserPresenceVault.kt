package dev.kira.platform.keystore

import dev.kira.core.secrets.SecretRef
import dev.kira.core.secrets.UserAuthAvailability
import dev.kira.core.secrets.UserAuthResult
import dev.kira.core.secrets.UserPresenceVault
import dev.kira.core.secrets.notSuccess
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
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
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFTypeRef
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanFalse
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSError
import platform.LocalAuthentication.LAContext
import platform.LocalAuthentication.LAErrorAppCancel
import platform.LocalAuthentication.LAErrorPasscodeNotSet
import platform.LocalAuthentication.LAErrorSystemCancel
import platform.LocalAuthentication.LAErrorUserCancel
import platform.LocalAuthentication.LAPolicyDeviceOwnerAuthentication
import platform.Security.SecAccessControlCreateWithFlags
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.errSecAuthFailed
import platform.Security.errSecInteractionNotAllowed
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.errSecUserCanceled
import platform.Security.kSecAccessControlUserPresence
import platform.Security.kSecAttrAccessControl
import platform.Security.kSecAttrAccessibleWhenPasscodeSetThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecAttrSynchronizable
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecReturnAttributes
import platform.Security.kSecReturnData
import platform.Security.kSecUseAuthenticationContext
import platform.Security.kSecValueData
import platform.posix.uint8_tVar
import kotlin.coroutines.resume

/**
 * iOS [UserPresenceVault] (T-R1-SEC-02, AT-SEC-18).
 *
 * Each value is a generic-password Keychain item whose `SecAccessControl` requires user presence (Face ID, Touch ID
 * or the device passcode) and whose accessibility is `WhenPasscodeSetThisDeviceOnly`: the Keychain releases it only
 * to an `LAContext` the user just authenticated, and iOS deletes it if the passcode is removed. Items never sync to
 * iCloud and never migrate to another device.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
class IosUserPresenceVault(
    private val service: String = DEFAULT_SERVICE,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : UserPresenceVault {
    private val mutex = Mutex()
    private val contextMutex = Mutex()

    /** The context the user last authenticated, reused for a few seconds so one action shows one prompt. */
    private var lastContext: LAContext? = null
    private var lastAuthenticatedMark: TimeMark? = null

    override suspend fun availability(): UserAuthAvailability = memScoped {
        val error = alloc<ObjCObjectVar<NSError?>>()
        when {
            LAContext().canEvaluatePolicy(LAPolicyDeviceOwnerAuthentication, error.ptr) -> UserAuthAvailability.AVAILABLE
            error.value?.code == LAErrorPasscodeNotSet -> UserAuthAvailability.NO_DEVICE_CREDENTIAL
            else -> UserAuthAvailability.UNSUPPORTED
        }
    }

    override suspend fun authenticate(reason: String): UserAuthResult<Unit> {
        val context = LAContext()
        val result = evaluate(context, reason)
        if (result is UserAuthResult.Success) {
            contextMutex.withLock {
                lastContext = context
                lastAuthenticatedMark = TimeSource.Monotonic.markNow()
            }
        }
        return result
    }

    override suspend fun seal(ref: SecretRef, value: ByteArray, reason: String): UserAuthResult<Unit> {
        if (availability() != UserAuthAvailability.AVAILABLE) return UserAuthResult.Failed("no passcode is set on this device")
        return onIo {
            val access = SecAccessControlCreateWithFlags(
                null,
                kSecAttrAccessibleWhenPasscodeSetThisDeviceOnly,
                kSecAccessControlUserPresence,
                null,
            ) ?: return@onIo UserAuthResult.Failed("could not create the access control")
            val data = cfData(value)
            try {
                deleteItem(ref)
                val status = withQuery(ref, kSecValueData to data, kSecAttrAccessControl to access) { SecItemAdd(it, null) }
                if (status == errSecSuccess) UserAuthResult.Success(Unit) else UserAuthResult.Failed("keychain add failed with OSStatus $status")
            } finally {
                CFRelease(data)
                CFRelease(access)
            }
        }
    }

    override suspend fun unseal(ref: SecretRef, reason: String): UserAuthResult<ByteArray?> {
        if (!contains(ref)) return UserAuthResult.Success(null)
        val context = freshContext() ?: LAContext().also { fresh ->
            val auth = evaluate(fresh, reason)
            if (auth !is UserAuthResult.Success) return auth.notSuccess()
            contextMutex.withLock {
                lastContext = fresh
                lastAuthenticatedMark = TimeSource.Monotonic.markNow()
            }
        }
        return onIo {
            val bridged = CFBridgingRetain(context)
            try {
                memScoped {
                    val out = alloc<CFTypeRefVar>()
                    val status = withQuery(
                        ref,
                        kSecReturnData to kCFBooleanTrue,
                        kSecMatchLimit to kSecMatchLimitOne,
                        kSecUseAuthenticationContext to bridged,
                    ) { SecItemCopyMatching(it, out.ptr) }
                    when (status) {
                        errSecSuccess -> {
                            val data: CFDataRef = out.value!!.reinterpret()
                            try {
                                val n = CFDataGetLength(data).toInt()
                                UserAuthResult.Success(if (n == 0) ByteArray(0) else CFDataGetBytePtr(data)!!.reinterpret<ByteVar>().readBytes(n))
                            } finally {
                                CFRelease(data)
                            }
                        }
                        // The passcode was removed: iOS deleted the item between contains() and this read.
                        errSecItemNotFound -> UserAuthResult.Invalidated
                        errSecUserCanceled -> UserAuthResult.Cancelled
                        errSecAuthFailed -> UserAuthResult.Failed("the user could not be verified")
                        else -> UserAuthResult.Failed("keychain read failed with OSStatus $status")
                    }
                }
            } finally {
                bridged?.let(::CFRelease)
            }
        }
    }

    /** Asks the Keychain whether the item exists without letting it show a prompt. */
    override suspend fun contains(ref: SecretRef): Boolean = onIo {
        val silent = LAContext().apply { interactionNotAllowed = true }
        val bridged = CFBridgingRetain(silent)
        try {
            memScoped {
                val out = alloc<CFTypeRefVar>()
                val status = withQuery(
                    ref,
                    kSecReturnAttributes to kCFBooleanTrue,
                    kSecMatchLimit to kSecMatchLimitOne,
                    kSecUseAuthenticationContext to bridged,
                ) { SecItemCopyMatching(it, out.ptr) }
                out.value?.let(::CFRelease)
                status == errSecSuccess || status == errSecInteractionNotAllowed
            }
        } finally {
            bridged?.let(::CFRelease)
        }
    }

    override suspend fun delete(ref: SecretRef) {
        onIo { deleteItem(ref) }
    }

    private fun deleteItem(ref: SecretRef) {
        withQuery(ref) { SecItemDelete(it) }
    }

    private suspend fun freshContext(): LAContext? = contextMutex.withLock {
        val mark = lastAuthenticatedMark ?: return@withLock null
        if (mark.elapsedNow() < REUSE_WINDOW) lastContext else null
    }

    private suspend fun evaluate(context: LAContext, reason: String): UserAuthResult<Unit> =
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { context.invalidate() }
            context.evaluatePolicy(LAPolicyDeviceOwnerAuthentication, reason) { success, error ->
                val outcome: UserAuthResult<Unit> = when {
                    success -> UserAuthResult.Success(Unit)
                    error?.code in CANCEL_CODES -> UserAuthResult.Cancelled
                    else -> UserAuthResult.Failed("authentication error ${error?.code}")
                }
                if (continuation.isActive) continuation.resume(outcome)
            }
        }

    private fun <T> withQuery(ref: SecretRef, vararg extra: Pair<CFStringRef?, CFTypeRef?>, block: (CFMutableDictionaryRef) -> T): T {
        val serviceRef = cfString(service)
        val accountRef = cfString(ref.value)
        val entries = buildList {
            add(kSecClass to kSecClassGenericPassword)
            add(kSecAttrService to serviceRef)
            add(kSecAttrAccount to accountRef)
            add(kSecAttrSynchronizable to kCFBooleanFalse)
            addAll(extra)
        }
        val query = CFDictionaryCreateMutable(null, entries.size.convert(), kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)!!
        entries.forEach { (k, v) -> CFDictionaryAddValue(query, k, v) }
        try {
            return block(query)
        } finally {
            CFRelease(query)
            CFRelease(serviceRef)
            CFRelease(accountRef)
        }
    }

    private suspend fun <T> onIo(block: () -> T): T = withContext(io) { mutex.withLock { block() } }

    private companion object {
        const val DEFAULT_SERVICE = "dev.kira.locked"
        val REUSE_WINDOW = 10.seconds
        val CANCEL_CODES = setOf(LAErrorUserCancel, LAErrorAppCancel, LAErrorSystemCancel)

        fun cfString(s: String): CFStringRef = CFStringCreateWithCString(null, s, kCFStringEncodingUTF8)!!

        fun cfData(bytes: ByteArray): CFDataRef = if (bytes.isEmpty()) {
            CFDataCreate(null, null, 0)!!
        } else {
            bytes.usePinned { CFDataCreate(null, it.addressOf(0).reinterpret<uint8_tVar>(), bytes.size.convert())!! }
        }
    }
}
