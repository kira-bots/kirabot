package dev.kira.core.net

import io.ktor.http.Url
import kotlinx.coroutines.withTimeout
import kotlinx.io.Buffer
import kotlinx.io.IOException
import kotlinx.io.readByteArray

/**
 * A byte stream to one address, for untrusted URL reads where the platform HTTP stack cannot be told which
 * address to use (#122). With [PinnedTransport.open]'s `tlsServerName` set, the stream is TLS and the server's
 * certificate is checked for that name, exactly as an ordinary HTTPS connection to the host would be.
 */
interface PinnedConnection {
    suspend fun write(bytes: ByteArray)

    /** Up to [max] bytes, or null at the end of the stream. */
    suspend fun read(max: Int): ByteArray?

    fun close()
}

/** Connect-phase failure on a [PinnedConnection], signalling [PinnedHttpFetcher] to try the next approved IP. */
class PinnedConnectException(message: String) : IOException(message)

fun interface PinnedTransport {
    /** Connects to [address] and [port] only: no name resolution happens here. */
    suspend fun open(address: IpAddress, port: Int, tlsServerName: String?): PinnedConnection
}

/** The platform's pinned transport where its HTTP stack cannot pin (Apple); null where it can (OkHttp). */
expect fun platformPinnedTransport(): PinnedTransport?

class PinnedResponse(
    val status: Int,
    /** Header names in lower case; the last value wins. */
    val headers: Map<String, String>,
    val body: ByteArray,
    val truncated: Boolean,
)

/**
 * A minimal HTTP/1.1 GET over a [PinnedTransport] (#122). It connects only to [addresses] approved by the SSRF
 * guard for this hop, trying them in order, and never resolves the host itself. One request per connection
 * (`Connection: close`), no compression, a header block of at most [maxHeaderBytes], and a body read up to
 * `maxBodyBytes` (the rest is dropped and reported as truncated). Chunked bodies are decoded.
 */
class PinnedHttpFetcher(
    private val transport: PinnedTransport,
    private val connectTimeoutMillis: Long = 15_000,
    private val requestTimeoutMillis: Long = 60_000,
    private val maxHeaderBytes: Int = 64 * 1024,
) {
    suspend fun get(
        url: Url,
        addresses: List<IpAddress>,
        maxBodyBytes: Long,
        extraHeaders: Map<String, String> = emptyMap(),
    ): PinnedResponse = request("GET", url, addresses, maxBodyBytes, body = null, contentType = null, extraHeaders = extraHeaders)

    suspend fun post(
        url: Url,
        addresses: List<IpAddress>,
        maxBodyBytes: Long,
        body: ByteArray,
        contentType: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ): PinnedResponse = request("POST", url, addresses, maxBodyBytes, body = body, contentType = contentType, extraHeaders = extraHeaders)

    suspend fun send(
        method: String,
        url: Url,
        addresses: List<IpAddress>,
        maxBodyBytes: Long,
        body: ByteArray? = null,
        contentType: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
    ): PinnedResponse = request(method, url, addresses, maxBodyBytes, body = body, contentType = contentType, extraHeaders = extraHeaders)

    private suspend fun request(
        method: String,
        url: Url,
        addresses: List<IpAddress>,
        maxBodyBytes: Long,
        body: ByteArray?,
        contentType: String?,
        extraHeaders: Map<String, String>,
    ): PinnedResponse {
        val https = when (url.protocol.name) {
            "https" -> true
            "http" -> false
            else -> throw EgressDeniedException(DenialReason.UNSUPPORTED_SCHEME, url.protocol.name)
        }
        require(addresses.isNotEmpty()) { "no approved address" }
        val host = url.host
        var lastError: Throwable? = null
        for (address in addresses) {
            val connection = try {
                withTimeout(connectTimeoutMillis) { transport.open(address, url.port, if (https) host else null) }
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                lastError = IOException("connect timed out")
                continue
            } catch (e: IOException) {
                lastError = e
                continue
            }
            try {
                return withTimeout(requestTimeoutMillis) {
                    exchange(connection, method, url, maxBodyBytes, body, contentType, extraHeaders)
                }
            } catch (e: PinnedConnectException) {
                lastError = e
                continue
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                throw IOException("request timed out")
            } finally {
                connection.close()
            }
        }
        throw lastError ?: IOException("could not connect")
    }

    private suspend fun exchange(
        connection: PinnedConnection,
        method: String,
        url: Url,
        maxBodyBytes: Long,
        body: ByteArray?,
        contentType: String?,
        extraHeaders: Map<String, String>,
    ): PinnedResponse {
        val headerBytesOut = requestBytes(method, url, body, contentType, extraHeaders)
        val payload = if (body != null && body.isNotEmpty()) headerBytesOut + body else headerBytesOut
        connection.write(payload)
        val reader = Reader(connection)
        var statusLine: String
        var status: Int
        val headers = linkedMapOf<String, String>()
        var interimCount = 0
        while (true) {
            statusLine = reader.line(maxHeaderBytes) ?: throw IOException("no response")
            status = parseStatus(statusLine)
            headers.clear()
            var headerBytes = statusLine.length
            while (true) {
                val line = reader.line(maxHeaderBytes) ?: throw IOException("headers ended early")
                if (line.isEmpty()) break
                headerBytes += line.length
                if (headerBytes > maxHeaderBytes) throw IOException("response headers too large")
                val colon = line.indexOf(':')
                if (colon <= 0) throw IOException("malformed header")
                headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
            }
            if (status in 100..199 && status != 101 && interimCount < 8) {
                interimCount++
                continue
            }
            break
        }
        val out = Buffer()
        var truncated = false
        fun take(bytes: ByteArray): Boolean {
            val room = maxBodyBytes - out.size
            if (bytes.size > room) {
                out.write(bytes, 0, room.toInt())
                truncated = true
                return false
            }
            out.write(bytes)
            return true
        }
        val noBody = status in 100..199 || status == 204 || status == 304
        when {
            noBody -> Unit
            headers["transfer-encoding"]?.lowercase()?.contains("chunked") == true -> {
                while (true) {
                    val sizeLine = reader.line(1024) ?: throw IOException("chunked body ended early")
                    val size = sizeLine.substringBefore(';').trim().toLongOrNull(16)?.takeIf { it >= 0L }
                        ?: throw IOException("malformed chunk size")
                    if (size == 0L) break
                    var left = size
                    while (left > 0) {
                        val piece = reader.bytes(minOf(left, 8L * 1024).toInt()) ?: throw IOException("chunk ended early")
                        left -= piece.size
                        if (!take(piece)) break
                    }
                    if (truncated) break
                    val term = reader.line(2) ?: throw IOException("chunk terminator missing")
                    if (term.isNotEmpty()) throw IOException("malformed chunk terminator")
                }
            }
            headers["content-length"] != null -> {
                var left = headers["content-length"]!!.toLongOrNull()?.takeIf { it >= 0 }
                    ?: throw IOException("malformed content-length")
                while (left > 0) {
                    val piece = reader.bytes(minOf(left, 8L * 1024).toInt()) ?: throw IOException("body ended early")
                    left -= piece.size
                    if (!take(piece)) break
                }
            }
            else -> while (true) {
                val piece = reader.bytes(8 * 1024) ?: break
                if (!take(piece)) break
            }
        }
        return PinnedResponse(status, headers, out.readByteArray(), truncated)
    }

    private fun requestBytes(
        method: String,
        url: Url,
        body: ByteArray?,
        contentType: String?,
        extraHeaders: Map<String, String>,
    ): ByteArray {
        val target = url.encodedPath.ifEmpty { "/" } + url.encodedQuery.takeIf { it.isNotEmpty() }?.let { "?$it" }.orEmpty()
        if (!isRfc7230Token(method)) throw IOException("malformed HTTP method")
        if (target.any { it == '\r' || it == '\n' || it == ' ' }) throw IOException("malformed request target")
        val safeContentType = contentType?.takeIf { it.isNotBlank() }?.also { ct ->
            if (ct.any { it == '\r' || it == '\n' }) throw IOException("malformed content-type header")
        }
        val defaultPort = if (url.protocol.name == "https") 443 else 80
        val hostHeader = (if (':' in url.host) "[${url.host}]" else url.host) +
            if (url.port != defaultPort) ":${url.port}" else ""
        for ((k, v) in extraHeaders) {
            if (!isRfc7230Token(k)) throw IOException("malformed header name")
            if (v.any { it == '\r' || it == '\n' }) throw IOException("malformed header value")
        }
        val extraLowerKeys = extraHeaders.keys.mapTo(mutableSetOf()) { it.lowercase() }
        return buildString {
            append(method).append(' ').append(target).append(" HTTP/1.1\r\n")
            append("Host: ").append(hostHeader).append("\r\n")
            if ("user-agent" !in extraLowerKeys) append("User-Agent: Kira\r\n")
            if ("accept" !in extraLowerKeys) append("Accept: */*\r\n")
            append("Accept-Encoding: identity\r\n")
            if (body != null) {
                if (safeContentType != null && "content-type" !in extraLowerKeys) {
                    append("Content-Type: ").append(safeContentType).append("\r\n")
                }
                append("Content-Length: ").append(body.size).append("\r\n")
            }
            extraHeaders.forEach { (k, v) ->
                val low = k.lowercase()
                if (low !in BLOCKED_REQUEST_HEADERS) {
                    append(k).append(": ").append(v).append("\r\n")
                }
            }
            append("Connection: close\r\n\r\n")
        }.encodeToByteArray()
    }

    private fun isRfc7230Token(value: String): Boolean {
        if (value.isEmpty()) return false
        return value.all { ch ->
            ch in '0'..'9' ||
                ch in 'A'..'Z' ||
                ch in 'a'..'z' ||
                ch in "!#\$%&'*+-.^_`|~"
        }
    }

    private fun parseStatus(line: String): Int {
        val parts = line.split(' ', limit = 3)
        if (parts.size < 2 || !parts[0].startsWith("HTTP/1.")) throw IOException("not an HTTP/1.x response")
        return parts[1].toIntOrNull()?.takeIf { it in 100..599 } ?: throw IOException("malformed status")
    }

    /** Buffered reads over a [PinnedConnection]. */
    private class Reader(private val connection: PinnedConnection) {
        private var pending = ByteArray(0)
        private var offset = 0
        private var ended = false

        private suspend fun fill(): Boolean {
            if (ended) return false
            val next = connection.read(16 * 1024)
            if (next == null) {
                ended = true
                return false
            }
            pending = pending.copyOfRange(offset, pending.size) + next
            offset = 0
            return true
        }

        /** One line without its CRLF (or LF), at most [max] bytes; null when the stream ended first. */
        suspend fun line(max: Int): String? {
            while (true) {
                val lf = (offset until pending.size).firstOrNull { pending[it] == '\n'.code.toByte() }
                if (lf != null) {
                    val end = if (lf > offset && pending[lf - 1] == '\r'.code.toByte()) lf - 1 else lf
                    if (end - offset > max) throw IOException("line too long")
                    val text = pending.decodeToString(offset, end)
                    offset = lf + 1
                    return text
                }
                if (pending.size - offset > max) throw IOException("line too long")
                if (!fill()) return null
            }
        }

        /** Up to [max] bytes of what is next, or null at the end of the stream. */
        suspend fun bytes(max: Int): ByteArray? {
            if (offset >= pending.size && !fill()) return null
            val n = minOf(max, pending.size - offset)
            val out = pending.copyOfRange(offset, offset + n)
            offset += n
            return out
        }
    }

    private companion object {
        val BLOCKED_REQUEST_HEADERS = setOf("host", "connection", "accept-encoding", "content-length", "transfer-encoding")
    }
}
