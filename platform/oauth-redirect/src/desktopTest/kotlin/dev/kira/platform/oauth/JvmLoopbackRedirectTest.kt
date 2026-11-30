package dev.kira.platform.oauth

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The real desktop loopback listener on a real socket (#55). */
class JvmLoopbackRedirectTest {
    private val http = HttpClient.newHttpClient()
    private fun get(url: String): HttpResponse<String> = http.send(HttpRequest.newBuilder(URI(url)).GET().build(), HttpResponse.BodyHandlers.ofString())

    @Test fun theRedirectIsReceivedAndTheBrowserSeesTheDonePage() = runBlocking {
        val opened = CompletableDeferred<String>()
        val responses = java.util.Collections.synchronizedList(mutableListOf<HttpResponse<String>>())
        val browser = DesktopOAuthBrowser { url ->
            opened.complete(url)
            true
        }
        val loopback = assertNotNull(browser.openLoopback("/kira/t3/callback"))
        try {
            val uri = URI(loopback.redirectUri)
            assertEquals("127.0.0.1", uri.host, "listens on IPv4 loopback only")
            assertEquals("/kira/t3/callback", uri.path)
            val waiting = async(Dispatchers.Default) { loopback.authorize("https://t3.example/authorize?x=1", "Paired. You can close this page.") }
            assertEquals("https://t3.example/authorize?x=1", withTimeout(5_000) { opened.await() })
            thread {
                // A browser asks for the favicon first; that is answered 404 and the wait goes on.
                responses += get("http://127.0.0.1:${uri.port}/favicon.ico")
                responses += get("${loopback.redirectUri}?state=s1")
                responses += get("${loopback.redirectUri}?code=c%2B1&state=s1")
            }
            val query = withTimeout(10_000) { waiting.await() }
            assertEquals(mapOf("code" to "c+1", "state" to "s1"), query)
            withTimeout(5_000) { while (responses.size < 3) kotlinx.coroutines.delay(20) }
            assertEquals(listOf(404, 404, 200), responses.toList().map { it.statusCode() }, "only a request with code or error ends the wait")
            assertEquals("Paired. You can close this page.", responses.last().body())
            assertEquals("no-store", responses.last().headers().firstValue("cache-control").orElse(""))
        } finally {
            loopback.close()
        }
    }

    @Test fun anErrorRedirectAlsoEndsTheWait() = runBlocking {
        val loopback = assertNotNull(DesktopOAuthBrowser { true }.openLoopback("/cb"))
        try {
            val waiting = async(Dispatchers.Default) { loopback.authorize("https://x.example/a", "done") }
            thread { runCatching { Thread.sleep(200); get("${loopback.redirectUri}?error=access_denied") } }
            assertEquals(mapOf("error" to "access_denied"), withTimeout(10_000) { waiting.await() })
        } finally {
            loopback.close()
        }
    }

    @Test fun aBrowserThatCannotOpenEndsAtOnce() = runBlocking {
        val loopback = assertNotNull(DesktopOAuthBrowser { false }.openLoopback("/cb"))
        try {
            assertNull(withTimeout(2_000) { loopback.authorize("https://x.example/a", "done") })
        } finally {
            loopback.close()
        }
    }

    @Test fun cancellingTheWaitEndsItPromptlyAndFreesThePort() = runBlocking {
        val loopback = assertNotNull(DesktopOAuthBrowser { true }.openLoopback("/cb"))
        val port = URI(loopback.redirectUri).port
        val waiting = async(Dispatchers.Default) { loopback.authorize("https://x.example/a", "done") }
        kotlinx.coroutines.delay(300)
        val started = System.nanoTime()
        waiting.cancel()
        withTimeout(3_000) { waiting.join() }
        assertTrue((System.nanoTime() - started) / 1_000_000 < 2_000, "a cancelled wait stops within the accept poll")
        loopback.close()
        assertTrue(runCatching { java.net.ServerSocket(port, 1, java.net.InetAddress.getByName("127.0.0.1")).close() }.isSuccess, "port released")
    }

    @Test fun onlyHttpAndHttpsUrlsAreOpened() {
        assertEquals(false, DesktopOAuthBrowser.openInDefaultBrowser("file:///etc/passwd"))
        assertEquals(false, DesktopOAuthBrowser.openInDefaultBrowser("javascript:alert(1)"))
    }
}
