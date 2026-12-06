package dev.kira.platform.oauth

/**
 * Sends the user through an OAuth authorization in the system browser and receives the redirect on a loopback port
 * (RFC 8252 §7.3). T3 Code accepts `http` redirects only on `127.0.0.1`, `localhost` or `[::1]`, and refuses custom
 * schemes, so this works on every platform without a hosted redirect page (#55).
 */
interface OAuthBrowser {
    /** Listens on 127.0.0.1 at a free port for [path]; null where the platform can't listen or open a browser. */
    suspend fun openLoopback(path: String): LoopbackRedirect?

    /**
     * Opens a claimed-HTTPS App Link / Universal Link redirect (`https://<host><path>`) when this host has
     * a configured association domain (#106); returns null to fall back to [openLoopback].
     */
    suspend fun openHttpsCallback(path: String): LoopbackRedirect? = null

    /** Opens the preferred redirect for [path]: claimed-HTTPS when configured on this host, else loopback. */
    suspend fun openRedirect(path: String): LoopbackRedirect? = openHttpsCallback(path) ?: openLoopback(path)

    /** Routes an inbound claimed-HTTPS App Link / Universal Link URL to a pending sign-in session. */
    fun handleHttpsCallback(url: String): Boolean = false

    object Unsupported : OAuthBrowser {
        override suspend fun openLoopback(path: String): LoopbackRedirect? = null
    }
}

/** One pending loopback redirect. Close it when done, whether or not a redirect arrived. */
interface LoopbackRedirect {
    /** `http://127.0.0.1:<port><path>`, registered with the authorization server before [authorize]. */
    val redirectUri: String

    /**
     * Opens [authorizationUrl] in the browser and waits for the first request to the redirect path. Returns its query
     * parameters, or null when the browser could not be opened or the wait was cancelled. The browser is shown
     * [donePage] (plain text) after the redirect.
     */
    suspend fun authorize(authorizationUrl: String, donePage: String): Map<String, String>?

    fun close()
}

/** The HTTP side of a loopback redirect, shared by the platform listeners. */
object LoopbackHttp {
    /** Longest request head read from the browser; anything longer is refused. */
    const val MAX_REQUEST_HEAD: Int = 16 * 1024

    /**
     * The query parameters of a request head whose request line is `GET <path>?...`, or null for any other request
     * (a favicon, another path, a malformed line), which the listener answers with 404 and keeps waiting.
     */
    fun redirectQuery(requestHead: String, path: String): Map<String, String>? {
        val line = requestHead.lineSequence().firstOrNull()?.trim() ?: return null
        val parts = line.split(' ')
        if (parts.size != 3 || parts[0] != "GET" || !parts[2].startsWith("HTTP/1.")) return null
        val target = parts[1]
        val query = target.substringAfter('?', "")
        if (target.substringBefore('?') != path) return null
        return query.split('&').filter { it.isNotEmpty() }.associate { pair ->
            decode(pair.substringBefore('=')) to decode(pair.substringAfter('=', ""))
        }
    }

    /** A minimal HTTP/1.1 response; the body is plain text so nothing on it can run. */
    fun response(status: Int, text: String): ByteArray {
        val body = text.encodeToByteArray()
        val reason = if (status == 200) "OK" else "Not Found"
        val head = "HTTP/1.1 $status $reason\r\n" +
            "Content-Type: text/plain; charset=utf-8\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Referrer-Policy: no-referrer\r\n" +
            "Connection: close\r\n\r\n"
        return head.encodeToByteArray() + body
    }

    /** Whether [bytes] hold a complete request head (ends with a blank line). */
    fun headComplete(bytes: ByteArray, length: Int): Boolean {
        if (length < 4) return false
        for (i in 3 until length) {
            if (bytes[i - 3] == '\r'.code.toByte() && bytes[i - 2] == '\n'.code.toByte() &&
                bytes[i - 1] == '\r'.code.toByte() && bytes[i] == '\n'.code.toByte()
            ) {
                return true
            }
        }
        return false
    }

    /** Percent-decoding for `application/x-www-form-urlencoded` query values; malformed escapes stay as written. */
    internal fun decode(value: String): String {
        val out = ArrayList<Byte>(value.length)
        var i = 0
        while (i < value.length) {
            val c = value[i]
            val hex = if (c == '%' && i + 2 <= value.lastIndex) {
                value.substring(i + 1, i + 3).toIntOrNull(16)
            } else {
                null
            }
            when {
                c == '+' -> out += ' '.code.toByte()
                hex != null -> {
                    out += hex.toByte()
                    i += 2
                }
                else -> c.toString().encodeToByteArray().forEach { out += it }
            }
            i++
        }
        return out.toByteArray().decodeToString()
    }
}
