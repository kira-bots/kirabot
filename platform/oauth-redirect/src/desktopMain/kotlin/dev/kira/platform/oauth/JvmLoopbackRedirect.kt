package dev.kira.platform.oauth

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException

/**
 * A loopback redirect on the JVM (desktop); the Android copy is identical. Binds 127.0.0.1 only, so nothing off this
 * device can reach it, and answers only requests that carry `code` or `error` on [path]; state and PKCE stop a local
 * process from injecting a code of its own.
 */
internal class JvmLoopbackRedirect(
    private val path: String,
    private val openUrl: (String) -> Boolean,
) : LoopbackRedirect {
    private val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).apply { soTimeout = ACCEPT_POLL_MS }

    override val redirectUri: String = "http://127.0.0.1:${server.localPort}$path"

    override suspend fun authorize(authorizationUrl: String, donePage: String): Map<String, String>? {
        if (!openUrl(authorizationUrl)) return null
        return withContext(Dispatchers.IO) {
            // accept() wakes every ACCEPT_POLL_MS, so cancelling the wait (the user pressed Cancel) ends it promptly.
            while (isActive) {
                val socket = try {
                    server.accept()
                } catch (_: SocketTimeoutException) {
                    continue
                } catch (_: IOException) {
                    return@withContext null
                }
                val query = socket.use { connection ->
                    connection.soTimeout = READ_TIMEOUT_MS
                    val head = try {
                        readHead(connection.getInputStream())
                    } catch (_: IOException) {
                        null
                    }
                    val query = head?.let { LoopbackHttp.redirectQuery(it, path) }
                        ?.takeIf { "code" in it || "error" in it }
                    runCatching {
                        connection.getOutputStream().apply {
                            write(if (query != null) LoopbackHttp.response(200, donePage) else LoopbackHttp.response(404, ""))
                            flush()
                        }
                    }
                    query
                }
                if (query != null) return@withContext query
            }
            null
        }
    }

    override fun close() {
        runCatching { server.close() }
    }

    private fun readHead(input: InputStream): String? {
        val buffer = ByteArray(LoopbackHttp.MAX_REQUEST_HEAD)
        var length = 0
        while (length < buffer.size) {
            val read = input.read(buffer, length, buffer.size - length)
            if (read < 0) return null
            length += read
            if (LoopbackHttp.headComplete(buffer, length)) return buffer.decodeToString(0, length)
        }
        return null
    }

    private companion object {
        const val READ_TIMEOUT_MS = 10_000
        const val ACCEPT_POLL_MS = 500
    }
}
