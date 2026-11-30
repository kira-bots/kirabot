package dev.kira.platform.oauth

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LoopbackHttpTest {
    private val path = "/kira/t3/callback"

    @Test fun theRedirectQueryIsDecoded() {
        val head = "GET $path?code=a%2Fb%2Bc&state=s+1&error_description=%E2%9C%93 HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n"
        assertEquals(mapOf("code" to "a/b+c", "state" to "s 1", "error_description" to "✓"), LoopbackHttp.redirectQuery(head, path))
    }

    @Test fun otherRequestsAreNotTheRedirect() {
        assertNull(LoopbackHttp.redirectQuery("GET /favicon.ico HTTP/1.1\r\n\r\n", path), "another path")
        assertNull(LoopbackHttp.redirectQuery("POST $path?code=x HTTP/1.1\r\n\r\n", path), "not a GET")
        assertNull(LoopbackHttp.redirectQuery("GET $path/extra?code=x HTTP/1.1\r\n\r\n", path), "a longer path")
        assertNull(LoopbackHttp.redirectQuery("GET $path?code=x\r\n\r\n", path), "no HTTP version")
        assertNull(LoopbackHttp.redirectQuery("", path), "empty")
        assertEquals(emptyMap<String, String>(), LoopbackHttp.redirectQuery("GET $path HTTP/1.1\r\n\r\n", path), "no query at all")
    }

    @Test fun malformedEscapesStayAsWritten() {
        assertEquals("100%", LoopbackHttp.decode("100%"))
        assertEquals("%zz", LoopbackHttp.decode("%zz"))
        assertEquals("a%2", LoopbackHttp.decode("a%2"))
    }

    @Test fun theHeadIsCompleteAtTheBlankLine() {
        val bytes = "GET / HTTP/1.1\r\nHost: x\r\n\r\n".encodeToByteArray()
        assertTrue(LoopbackHttp.headComplete(bytes, bytes.size))
        assertFalse(LoopbackHttp.headComplete(bytes, bytes.size - 1))
        assertFalse(LoopbackHttp.headComplete(bytes, 3))
    }

    @Test fun theResponseIsPlainTextThatIsNeverCached() {
        val text = LoopbackHttp.response(200, "Kira is paired. ✓").decodeToString()
        val (head, body) = text.split("\r\n\r\n", limit = 2)
        assertTrue(head.startsWith("HTTP/1.1 200 OK\r\n"))
        assertTrue("Content-Type: text/plain; charset=utf-8" in head)
        assertTrue("Cache-Control: no-store" in head)
        assertTrue("Content-Length: ${body.encodeToByteArray().size}" in head)
        assertEquals("Kira is paired. ✓", body)
        assertTrue(LoopbackHttp.response(404, "").decodeToString().startsWith("HTTP/1.1 404 Not Found\r\n"))
    }
}
