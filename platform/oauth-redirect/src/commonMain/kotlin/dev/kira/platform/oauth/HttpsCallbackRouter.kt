package dev.kira.platform.oauth

import dev.kira.core.common.SimpleLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred

/**
 * Configuration for a claimed-HTTPS mobile OAuth callback (Android App Links / iOS Universal Links,
 * RFC 8252 §7.2, #106).
 *
 * Builds without a real hosted association domain use [PLACEHOLDER_HOST] (`links.kira.invalid`), which
 * [fromHostOrNull] treats as unconfigured so the app falls back to the loopback redirect variant cleanly.
 */
data class HttpsCallbackConfig(
    val host: String,
    val allowedPaths: Set<String> = DEFAULT_PATHS,
) {
    val normalizedHost: String = normalizeHost(host)
        ?: throw IllegalArgumentException("Invalid claimed-HTTPS callback host: '$host'")

    init {
        require(allowedPaths.isNotEmpty()) { "allowedPaths must not be empty" }
        require(allowedPaths.all { it.startsWith("/") && ".." !in it && "?" !in it && "#" !in it }) {
            "Every allowed callback path must be a normalized absolute path"
        }
    }

    /** Returns `https://<host><path>` when [path] is declared in [allowedPaths], or null otherwise. */
    fun redirectUri(path: String): String? =
        if (path in allowedPaths) "https://$normalizedHost$path" else null

    companion object {
        /** RFC 2606 reserved placeholder used when no association domain is configured at build time. */
        const val PLACEHOLDER_HOST: String = "links.kira.invalid"

        /** Exact callback paths declared in AndroidManifest.xml and apple-app-site-association. */
        val DEFAULT_PATHS: Set<String> = setOf("/kira/t3/callback", "/kira/mcp/callback")

        private val HOST_LABEL = Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")

        /**
         * Normalizes and validates a claimed-HTTPS hostname. Refuses empty values, RFC 2606 `.invalid`
         * placeholders, loopback/localhost hosts, schemes, ports, userinfo, paths and whitespace.
         */
        fun normalizeHost(raw: String?): String? {
            val h = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            if (h == "invalid" || h.endsWith(".invalid")) return null
            if (h == "localhost" || h == "127.0.0.1" || h == "::1" || h.endsWith(".localhost")) return null
            if ("://" in h || '/' in h || ':' in h || '@' in h || '?' in h || '#' in h || h.any { it.isWhitespace() }) return null
            val labels = h.split('.')
            if (labels.size < 2) return null
            if (labels.any { !HOST_LABEL.matches(it) }) return null
            return h
        }

        fun fromHostOrNull(rawHost: String?, allowedPaths: Set<String> = DEFAULT_PATHS): HttpsCallbackConfig? =
            normalizeHost(rawHost)?.let { HttpsCallbackConfig(it, allowedPaths) }
    }
}

/** Outcome of routing an inbound App Link / Universal Link URL to a pending OAuth sign-in (#106). */
sealed interface HttpsCallbackDelivery {
    data class Delivered(val path: String) : HttpsCallbackDelivery
    data class Refused(val reason: RefusalReason) : HttpsCallbackDelivery

    enum class RefusalReason {
        INVALID_SCHEME,
        WRONG_HOST,
        NON_DEFAULT_PORT,
        PATH_NOT_ALLOWED,
        PATH_MISMATCH,
        MISSING_OAUTH_PARAMS,
        NO_PENDING_SESSION,
    }
}

/**
 * Coordinates a single pending claimed-HTTPS OAuth redirect session and validates every inbound URL from
 * the OS before completing the pending sign-in (#106).
 */
class HttpsCallbackRouter(val config: HttpsCallbackConfig) {
    private data class Pending(
        val id: Long,
        val expectedPath: String,
        val result: CompletableDeferred<Map<String, String>?>,
    )

    private val lock = SimpleLock()
    private var nextId: Long = 1L
    private var pending: Pending? = null

    /**
     * Opens one claimed-HTTPS redirect session for [path], or returns null if [path] is not in
     * [HttpsCallbackConfig.allowedPaths].
     */
    fun openSession(
        path: String,
        launchBrowser: suspend (authorizationUrl: String) -> Boolean,
        onClose: () -> Unit = {},
    ): LoopbackRedirect? {
        val redirectUri = config.redirectUri(path) ?: return null
        val session = lock.withLock {
            pending?.result?.complete(null)
            Pending(nextId++, path, CompletableDeferred()).also { pending = it }
        }
        return object : LoopbackRedirect {
            override val redirectUri: String = redirectUri

            override suspend fun authorize(authorizationUrl: String, donePage: String): Map<String, String>? {
                if (!isHttpOrHttps(authorizationUrl)) {
                    cancelSession(session.id)
                    return null
                }
                if (!launchBrowser(authorizationUrl)) {
                    cancelSession(session.id)
                    return null
                }
                return try {
                    session.result.await()
                } catch (cancelled: CancellationException) {
                    cancelSession(session.id)
                    throw cancelled
                } finally {
                    onClose()
                }
            }

            override fun close() {
                cancelSession(session.id)
                onClose()
            }
        }
    }

    /** Cancels any active session (for example when the user dismisses the in-app browser sheet). */
    fun cancelActive() {
        val active = lock.withLock {
            val current = pending
            pending = null
            current
        }
        active?.result?.complete(null)
    }

    private fun cancelSession(id: Long) {
        val cancelled = lock.withLock {
            if (pending?.id == id) {
                val current = pending
                pending = null
                current
            } else {
                null
            }
        }
        cancelled?.result?.complete(null)
    }

    /**
     * Strictly validates [incomingUrl] against [config] and delivers its query parameters to the active
     * pending session. Unsolicited, replayed, wrong-host, non-HTTPS or wrong-path callbacks are refused.
     */
    fun deliver(incomingUrl: String): HttpsCallbackDelivery {
        val trimmed = incomingUrl.trim()
        if (!trimmed.startsWith("https://", ignoreCase = true)) {
            return HttpsCallbackDelivery.Refused(HttpsCallbackDelivery.RefusalReason.INVALID_SCHEME)
        }
        val afterScheme = trimmed.substring(8)
        val authorityEnd = afterScheme.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) afterScheme.length else it }
        val authority = afterScheme.substring(0, authorityEnd)
        if (authority.isEmpty() || '@' in authority) {
            return HttpsCallbackDelivery.Refused(HttpsCallbackDelivery.RefusalReason.WRONG_HOST)
        }
        if (':' in authority) {
            return HttpsCallbackDelivery.Refused(HttpsCallbackDelivery.RefusalReason.NON_DEFAULT_PORT)
        }
        if (!authority.equals(config.normalizedHost, ignoreCase = true)) {
            return HttpsCallbackDelivery.Refused(HttpsCallbackDelivery.RefusalReason.WRONG_HOST)
        }
        val rest = afterScheme.substring(authorityEnd)
        val withoutFragment = rest.substringBefore('#')
        val path = withoutFragment.substringBefore('?')
        if (path.isEmpty() || ".." in path || path !in config.allowedPaths) {
            return HttpsCallbackDelivery.Refused(HttpsCallbackDelivery.RefusalReason.PATH_NOT_ALLOWED)
        }
        val rawQuery = withoutFragment.substringAfter('?', "")
        val query = parseQuery(rawQuery)
        if ("code" !in query && "error" !in query) {
            return HttpsCallbackDelivery.Refused(HttpsCallbackDelivery.RefusalReason.MISSING_OAUTH_PARAMS)
        }
        val (matched, refusal) = lock.withLock {
            val current = pending
            when {
                current == null -> null to HttpsCallbackDelivery.RefusalReason.NO_PENDING_SESSION
                current.expectedPath != path -> null to HttpsCallbackDelivery.RefusalReason.PATH_MISMATCH
                else -> {
                    pending = null
                    current to null
                }
            }
        }
        if (refusal != null) return HttpsCallbackDelivery.Refused(refusal)
        matched!!.result.complete(query)
        return HttpsCallbackDelivery.Delivered(path)
    }

    private fun parseQuery(rawQuery: String): Map<String, String> =
        if (rawQuery.isEmpty()) {
            emptyMap()
        } else {
            rawQuery.split('&').filter { it.isNotEmpty() }.associate { pair ->
                LoopbackHttp.decode(pair.substringBefore('=')) to LoopbackHttp.decode(pair.substringAfter('=', ""))
            }
        }

    private fun isHttpOrHttps(url: String): Boolean =
        url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)
}
