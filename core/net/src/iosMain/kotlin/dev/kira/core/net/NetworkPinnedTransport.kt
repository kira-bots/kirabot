package dev.kira.core.net

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.io.IOException
import platform.Network.nw_connection_cancel
import platform.Network.nw_connection_create
import platform.Network.nw_connection_receive
import platform.Network.nw_connection_send
import platform.Network.nw_connection_set_queue
import platform.Network.nw_connection_set_state_changed_handler
import platform.Network.nw_connection_start
import platform.Network.nw_connection_state_cancelled
import platform.Network.nw_connection_state_failed
import platform.Network.nw_connection_state_ready
import platform.Network.nw_connection_state_waiting
import platform.Network.nw_connection_t
import platform.Network.nw_content_context_create
import platform.Network.nw_endpoint_create_host
import platform.Network.nw_error_get_error_code
import platform.Network.nw_error_t
import platform.Network.nw_parameters_copy_default_protocol_stack
import platform.Network.nw_parameters_create
import platform.Network.nw_parameters_set_prefer_no_proxy
import platform.Network.nw_protocol_stack_prepend_application_protocol
import platform.Network.nw_protocol_stack_set_transport_protocol
import platform.Network.nw_tcp_create_options
import platform.Network.nw_tls_copy_sec_protocol_options
import platform.Network.nw_tls_create_options
import platform.Security.sec_protocol_options_set_tls_server_name
import platform.darwin.dispatch_data_apply
import platform.darwin.dispatch_data_create
import platform.darwin.dispatch_queue_create
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * A Network.framework connection to one IP address (#122). The endpoint is the address itself, so the system
 * never resolves a name for it, and proxies are refused. For HTTPS the TLS layer sends [open]'s server name
 * and checks the certificate against that name with the system trust store, as any HTTPS request to the host
 * would; nothing here relaxes certificate checks.
 */
@OptIn(ExperimentalForeignApi::class)
internal object NetworkPinnedTransport : PinnedTransport {
    private val queue = dispatch_queue_create("dev.kira.net.pinned", null)

    override suspend fun open(address: IpAddress, port: Int, tlsServerName: String?): PinnedConnection {
        val parameters = nw_parameters_create()
        val stack = nw_parameters_copy_default_protocol_stack(parameters)
        nw_protocol_stack_set_transport_protocol(stack, nw_tcp_create_options())
        if (tlsServerName != null) {
            val tls = nw_tls_create_options()
            sec_protocol_options_set_tls_server_name(nw_tls_copy_sec_protocol_options(tls), tlsServerName)
            nw_protocol_stack_prepend_application_protocol(stack, tls)
        }
        nw_parameters_set_prefer_no_proxy(parameters, true)
        val endpoint = nw_endpoint_create_host(address.toString(), port.toString())
        val connection = nw_connection_create(endpoint, parameters)
            ?: throw IOException("cannot create a connection")
        nw_connection_set_queue(connection, queue)
        try {
            suspendCancellableCoroutine<Unit> { cont ->
                val settleLock = dev.kira.core.common.SimpleLock()
                var settled = false
                fun trySettle(): Boolean = settleLock.withLock {
                    if (settled || !cont.isActive) false else { settled = true; true }
                }
                nw_connection_set_state_changed_handler(connection) { state, error ->
                    when (state) {
                        nw_connection_state_ready -> {
                            if (!trySettle()) return@nw_connection_set_state_changed_handler
                            nw_connection_set_state_changed_handler(connection, null)
                            cont.resume(Unit)
                        }
                        // Waiting means the path to the address is unusable now; fail rather than wait for it.
                        nw_connection_state_failed, nw_connection_state_waiting, nw_connection_state_cancelled -> {
                            if (!trySettle()) return@nw_connection_set_state_changed_handler
                            nw_connection_set_state_changed_handler(connection, null)
                            cont.resumeWithException(ioError(error, "connection failed"))
                        }
                        else -> Unit
                    }
                }
                cont.invokeOnCancellation {
                    settleLock.withLock { settled = true }
                    nw_connection_set_state_changed_handler(connection, null)
                    nw_connection_cancel(connection)
                }
                nw_connection_start(connection)
            }
        } catch (t: Throwable) {
            nw_connection_set_state_changed_handler(connection, null)
            nw_connection_cancel(connection)
            throw t
        }
        return Connection(connection)
    }

    private class Connection(private val connection: nw_connection_t) : PinnedConnection {
        private var ended = false

        override suspend fun write(bytes: ByteArray) {
            if (bytes.isEmpty()) return
            val data = bytes.usePinned { dispatch_data_create(it.addressOf(0), bytes.size.convert(), null, null) }
            suspendCancellableCoroutine<Unit> { cont ->
                val settleLock = dev.kira.core.common.SimpleLock()
                var settled = false
                cont.invokeOnCancellation {
                    settleLock.withLock { settled = true }
                    nw_connection_cancel(connection)
                }
                nw_connection_send(connection, data, nw_content_context_create("request"), true) { error ->
                    val claimed = settleLock.withLock {
                        if (settled || !cont.isActive) false else { settled = true; true }
                    }
                    if (!claimed) return@nw_connection_send
                    if (error == null) cont.resume(Unit) else cont.resumeWithException(ioError(error, "send failed"))
                }
            }
        }

        override suspend fun read(max: Int): ByteArray? {
            if (ended) return null
            return suspendCancellableCoroutine<ByteArray?> { cont ->
                val settleLock = dev.kira.core.common.SimpleLock()
                var settled = false
                cont.invokeOnCancellation {
                    settleLock.withLock { settled = true }
                    nw_connection_cancel(connection)
                }
                nw_connection_receive(connection, 1u, max.convert()) { content, _, isComplete, error ->
                    val claimed = settleLock.withLock {
                        if (settled || !cont.isActive) false else { settled = true; true }
                    }
                    if (!claimed) return@nw_connection_receive
                    val bytes = mutableListOf<ByteArray>()
                    if (content != null) {
                        dispatch_data_apply(content) { _, _, buffer, size ->
                            if (buffer != null && size > 0u) bytes += buffer.reinterpret<ByteVar>().readBytes(size.convert())
                            true
                        }
                    }
                    val all = bytes.fold(ByteArray(0)) { acc, b -> acc + b }
                    when {
                        error != null && all.isEmpty() -> cont.resumeWithException(ioError(error, "receive failed"))
                        else -> {
                            if (isComplete || error != null) ended = true
                            cont.resume(if (all.isEmpty() && ended) null else all)
                        }
                    }
                }
            }
        }

        override fun close() {
            nw_connection_set_state_changed_handler(connection, null)
            nw_connection_cancel(connection)
        }
    }

    private fun ioError(error: nw_error_t?, what: String): IOException =
        IOException(if (error == null) what else "$what (${nw_error_get_error_code(error)})")
}
