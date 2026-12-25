package dev.kira.core.net

import dev.kira.core.common.SimpleLock
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.darwin.Darwin
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.value
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.io.IOException
import platform.CoreFoundation.CFArrayGetCount
import platform.CoreFoundation.CFArrayGetValueAtIndex
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFRelease
import platform.Foundation.NSURLAuthenticationMethodServerTrust
import platform.Foundation.NSURLCredential
import platform.Foundation.NSURLSessionAuthChallengeCancelAuthenticationChallenge
import platform.Foundation.NSURLSessionAuthChallengePerformDefaultHandling
import platform.Foundation.NSURLSessionAuthChallengeUseCredential
import platform.Foundation.credentialForTrust
import platform.Foundation.serverTrust
import platform.Security.SecCertificateCopyData
import platform.Security.SecCertificateRef
import platform.Security.SecTrustCopyCertificateChain
import platform.Security.SecTrustRef
import platform.posix.AF_INET
import platform.posix.AF_INET6
import platform.posix.AF_UNSPEC
import platform.posix.SOCK_STREAM
import platform.posix.addrinfo
import platform.posix.freeaddrinfo
import platform.posix.getaddrinfo
import platform.posix.sockaddr_in
import platform.posix.sockaddr_in6

/**
 * NSURLSession resolves names itself, so it cannot be held to guard-approved addresses. Untrusted URLs are
 * therefore never read through it: [EgressBroker] reads them over [platformPinnedTransport] (#122), and a
 * guarded engine is refused here so nothing can fall back to an unpinned fetch.
 */
actual object PlatformEngines : EngineFactory {
    actual override fun create(guard: SsrfGuard?): HttpClientEngine {
        check(guard == null) { "untrusted URLs are read over the pinned transport on iOS (#122)" }
        return Darwin.create {
            configureSession {
                timeoutIntervalForRequest = 60.0
                waitsForConnectivity = true
                HTTPMaximumConnectionsPerHost = 6
                HTTPShouldUsePipelining = false
                allowsCellularAccess = true
                allowsConstrainedNetworkAccess = true
                allowsExpensiveNetworkAccess = true
                URLCache = null
                HTTPCookieStorage = null
                URLCredentialStorage = null
            }
            configureRequest {
                // Prevent HTTP/3 QUIC MTU blackholing & ECONNRESET (-1005) storms on mobile 4G + Tailscale VPN.
                setAssumesHTTP3Capable(false)
            }
        }
    }

    @OptIn(ExperimentalForeignApi::class)
    actual override fun createSpkiPinned(expectedSpkiSha256: String, streaming: Boolean): HttpClientEngine {
        val normalizedPin = expectedSpkiSha256.trim().lowercase()
        require(isValidSpkiSha256Hex(normalizedPin)) { "expectedSpkiSha256 must be 64 hex chars" }
        return Darwin.create {
            configureSession {
                if (!streaming) {
                    timeoutIntervalForRequest = 20.0
                    timeoutIntervalForResource = 25.0
                }
                URLCache = null
                HTTPCookieStorage = null
                URLCredentialStorage = null
            }
            configureRequest {
                setAssumesHTTP3Capable(false)
            }
            handleChallenge { _, _, challenge, completionHandler ->
                if (challenge.protectionSpace.authenticationMethod != NSURLAuthenticationMethodServerTrust) {
                    completionHandler(NSURLSessionAuthChallengePerformDefaultHandling.convert(), null)
                    return@handleChallenge
                }
                val serverTrust = challenge.protectionSpace.serverTrust
                val actualHex = serverTrust?.let(::extractLeafSpkiSha256Hex)
                if (serverTrust != null && actualHex != null && matchesSpkiPin(actualHex, normalizedPin)) {
                    completionHandler(
                        NSURLSessionAuthChallengeUseCredential.convert(),
                        NSURLCredential.credentialForTrust(serverTrust),
                    )
                } else {
                    completionHandler(NSURLSessionAuthChallengeCancelAuthenticationChallenge.convert(), null)
                }
            }
        }
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun extractLeafSpkiSha256Hex(serverTrust: SecTrustRef): String? {
    val chain = SecTrustCopyCertificateChain(serverTrust) ?: return null
    return try {
        if (CFArrayGetCount(chain) <= 0L) return null
        val leafRaw = CFArrayGetValueAtIndex(chain, 0L) ?: return null
        val leafCert: SecCertificateRef = leafRaw.reinterpret()
        val certData = SecCertificateCopyData(leafCert) ?: return null
        try {
            val length = CFDataGetLength(certData).toInt()
            if (length <= 0) return null
            val bytesPtr = CFDataGetBytePtr(certData)?.reinterpret<ByteVar>() ?: return null
            val certDer = bytesPtr.readBytes(length)
            computeCertSpkiSha256Hex(certDer)
        } finally {
            CFRelease(certData)
        }
    } finally {
        CFRelease(chain)
    }
}

/**
 * Optional native Swift `NWConnection` transport registered by the iOS host at launch so Network.framework
 * callbacks never cross Kotlin/Native's `Kotlin_Interop_refFromObjC` bridge on iOS 27+.
 */
@kotlin.concurrent.Volatile
var iosPinnedTransportOverride: PinnedTransport? = null

actual fun platformPinnedTransport(): PinnedTransport? = iosPinnedTransportOverride ?: NetworkPinnedTransport

private val pinnedReqLock = SimpleLock()
private var pinnedReqSeq = 0L

/**
 * Installs a Swift-backed `NWConnection` pinned HTTP transport using only String/nullable-String parameters
 * across the ObjC/Swift boundary so `OS_nw_*` pointers never cross Kotlin/Native's ObjC ref bridge.
 */
@OptIn(ExperimentalEncodingApi::class)
fun installNativePinnedHttpTransport(
    start: (
        requestId: String,
        address: String,
        port: String,
        tlsServerName: String?,
        requestBase64: String,
        maxResponseBytes: String,
        timeoutMillis: String,
        onComplete: (String?, String?) -> Unit,
    ) -> Unit,
    cancel: (requestId: String) -> Unit,
) {
    iosPinnedTransportOverride = PinnedTransport { address, port, tlsServerName ->
        SwiftPinnedConnection(
            address = address.toString(),
            port = port,
            tlsServerName = tlsServerName,
            start = start,
            cancel = cancel,
        )
    }
}

@OptIn(ExperimentalEncodingApi::class)
private class SwiftPinnedConnection(
    private val address: String,
    private val port: Int,
    private val tlsServerName: String?,
    private val start: (
        requestId: String,
        address: String,
        port: String,
        tlsServerName: String?,
        requestBase64: String,
        maxResponseBytes: String,
        timeoutMillis: String,
        onComplete: (String?, String?) -> Unit,
    ) -> Unit,
    private val cancel: (requestId: String) -> Unit,
) : PinnedConnection {
    private var requestId: String? = null
    private var responseBytes: ByteArray = ByteArray(0)
    private var readOffset: Int = 0
    private var received: Boolean = false

    override suspend fun write(bytes: ByteArray) {
        val id = pinnedReqLock.withLock {
            pinnedReqSeq += 1L
            "pinned-$pinnedReqSeq"
        }
        requestId = id
        val requestB64 = Base64.encode(bytes)
        val rawResponseB64 = suspendCancellableCoroutine<String> { cont ->
            val doneLock = SimpleLock()
            var settled = false
            cont.invokeOnCancellation {
                val shouldCancel = doneLock.withLock {
                    if (settled) false else {
                        settled = true
                        true
                    }
                }
                if (shouldCancel) {
                    runCatching { cancel(id) }
                }
            }
            start(
                id,
                address,
                port.toString(),
                tlsServerName,
                requestB64,
                SWIFT_PINNED_MAX_RESPONSE_BYTES.toString(),
                SWIFT_PINNED_TIMEOUT_MILLIS.toString(),
            ) { respB64, err ->
                val shouldResume = doneLock.withLock {
                    if (settled) false else {
                        settled = true
                        true
                    }
                }
                if (!shouldResume || !cont.isActive) return@start
                if (err != null) {
                    val ex = if (err.startsWith("CONNECT:")) {
                        PinnedConnectException(err.removePrefix("CONNECT:").ifBlank { "connect failed" })
                    } else {
                        IOException(err.ifBlank { "pinned request failed" })
                    }
                    cont.resumeWithException(ex)
                } else {
                    cont.resume(respB64.orEmpty())
                }
            }
        }
        responseBytes = if (rawResponseB64.isEmpty()) ByteArray(0) else Base64.decode(rawResponseB64)
        readOffset = 0
        received = true
    }

    override suspend fun read(max: Int): ByteArray? {
        if (!received || readOffset >= responseBytes.size) return null
        val count = minOf(max.coerceAtLeast(1), responseBytes.size - readOffset)
        val chunk = responseBytes.copyOfRange(readOffset, readOffset + count)
        readOffset += count
        return chunk
    }

    override fun close() {
        val id = requestId ?: return
        requestId = null
        runCatching { cancel(id) }
    }

    private companion object {
        const val SWIFT_PINNED_MAX_RESPONSE_BYTES = 2_300_000
        const val SWIFT_PINNED_TIMEOUT_MILLIS = 30_000L
    }
}

@OptIn(ExperimentalForeignApi::class)
actual fun systemHostResolver(): HostResolver = HostResolver { host ->
    memScoped {
        val hints = alloc<addrinfo>().apply {
            ai_family = AF_UNSPEC
            ai_socktype = SOCK_STREAM
        }
        val result = alloc<CPointerVar<addrinfo>>()
        if (getaddrinfo(host, null, hints.ptr, result.ptr) != 0) {
            throw HostResolutionException("cannot resolve $host")
        }
        try {
            val out = mutableListOf<IpAddress>()
            var node = result.value
            while (node != null) {
                val info = node.pointed
                val address = info.ai_addr
                if (address != null) {
                    when (info.ai_family) {
                        AF_INET -> {
                            val sin = address.reinterpret<sockaddr_in>().pointed
                            out += IpAddress(sin.sin_addr.ptr.reinterpret<ByteVar>().readBytes(4))
                        }
                        AF_INET6 -> {
                            val sin6 = address.reinterpret<sockaddr_in6>().pointed
                            out += IpAddress(sin6.sin6_addr.ptr.reinterpret<ByteVar>().readBytes(16))
                        }
                    }
                }
                node = info.ai_next
            }
            out.distinct()
        } finally {
            freeaddrinfo(result.value)
        }
    }
}

