package dev.kira.platform.oauth

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.UIntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.posix.AF_INET
import platform.posix.POLLIN
import platform.posix.SOCK_STREAM
import platform.posix.SOL_SOCKET
import platform.posix.SO_NOSIGPIPE
import platform.posix.accept
import platform.posix.bind
import platform.posix.close
import platform.posix.getsockname
import platform.posix.listen
import platform.posix.poll
import platform.posix.pollfd
import platform.posix.recv
import platform.posix.send
import platform.posix.setsockopt
import platform.posix.sockaddr_in
import platform.posix.socket

/** A TCP listener on 127.0.0.1 at a free port, with poll-based waits so a cancelled wait ends promptly. */
@OptIn(ExperimentalForeignApi::class)
internal class PosixLoopbackListener private constructor(private val fd: Int, val port: Int) {
    private var closed = false

    /** The next connection, or null when none arrived within [timeoutMs] or the listener is closed. */
    fun accept(timeoutMs: Int): Connection? {
        if (closed || !readable(fd, timeoutMs)) return null
        val client = accept(fd, null, null)
        if (client < 0) return null
        noSigPipe(client)
        return Connection(client)
    }

    fun close() {
        if (closed) return
        closed = true
        close(fd)
    }

    class Connection(private val fd: Int) {
        /** The request head, or null when it is longer than [limit], ends early, or stalls past [timeoutMs]. */
        fun readHead(limit: Int, timeoutMs: Int): String? {
            val buffer = ByteArray(limit)
            var length = 0
            while (length < limit) {
                if (!readable(fd, timeoutMs)) return null
                val read = buffer.usePinned { pinned ->
                    recv(fd, pinned.addressOf(length), (limit - length).convert(), 0).toInt()
                }
                if (read <= 0) return null
                length += read
                if (LoopbackHttp.headComplete(buffer, length)) return buffer.decodeToString(0, length)
            }
            return null
        }

        fun write(bytes: ByteArray) {
            var sent = 0
            bytes.usePinned { pinned ->
                while (sent < bytes.size) {
                    val n = send(fd, pinned.addressOf(sent), (bytes.size - sent).convert(), 0).toInt()
                    if (n <= 0) return
                    sent += n
                }
            }
        }

        fun close() {
            close(fd)
        }
    }

    companion object {
        /** 127.0.0.1 in network byte order (iOS devices and simulators are little-endian). */
        private const val LOOPBACK_NETWORK_ORDER: UInt = 0x0100007Fu

        fun open(): PosixLoopbackListener? {
            val fd = socket(AF_INET, SOCK_STREAM, 0)
            if (fd < 0) return null
            val port = memScoped {
                val address = alloc<sockaddr_in>()
                address.sin_len = sizeOf<sockaddr_in>().convert()
                address.sin_family = AF_INET.convert()
                address.sin_port = 0u
                address.sin_addr.s_addr = LOOPBACK_NETWORK_ORDER
                if (bind(fd, address.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) != 0) return@memScoped -1
                if (listen(fd, 4) != 0) return@memScoped -1
                val length = alloc<UIntVar>()
                length.value = sizeOf<sockaddr_in>().convert()
                if (getsockname(fd, address.ptr.reinterpret(), length.ptr) != 0) return@memScoped -1
                val networkPort = address.sin_port.toInt()
                ((networkPort and 0xFF) shl 8) or ((networkPort shr 8) and 0xFF)
            }
            if (port <= 0) {
                close(fd)
                return null
            }
            return PosixLoopbackListener(fd, port)
        }

        private fun readable(fd: Int, timeoutMs: Int): Boolean = memScoped {
            val poller = alloc<pollfd>()
            poller.fd = fd
            poller.events = POLLIN.convert()
            poller.revents = 0
            poll(poller.ptr, 1u, timeoutMs) > 0 && (poller.revents.toInt() and POLLIN) != 0
        }

        /** A browser that closes early must not kill Kira with SIGPIPE when Kira answers. */
        private fun noSigPipe(fd: Int) = memScoped {
            val one = alloc<IntVar>()
            one.value = 1
            setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, one.ptr, sizeOf<IntVar>().convert())
        }
    }
}
