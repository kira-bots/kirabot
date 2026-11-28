package dev.kira.domain.tools

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NativeToolHelpersTest {
    @Test fun safeCalculatorEvaluatesArithmeticAndRejectsInjection() {
        assertEquals(22.0, SafeCalculator.evaluate("2 + 4 * 5").getOrThrow())
        assertEquals(30.0, SafeCalculator.evaluate("(2 + 4) * 5").getOrThrow())
        assertEquals(8.0, SafeCalculator.evaluate("2 ^ 3").getOrThrow())
        assertEquals(-7.5, SafeCalculator.evaluate("-15 / 2").getOrThrow())
        assertTrue(SafeCalculator.evaluate("1 / 0").isFailure)
        assertTrue(SafeCalculator.evaluate("Runtime.getRuntime().exec('ls')").isFailure)
    }

    @Test fun htmlReadabilityStripsScriptsStylesAndExtractsTitleAndText() {
        val html = """
            <html><head><title>Kira &amp; Docs</title><style>body{color:red}</style></head>
            <body><script>alert('xss')</script><h1>Welcome</h1><p>Hello <b>world</b>!</p></body></html>
        """.trimIndent()
        val page = HtmlReadability.extract(html)
        assertEquals("Kira & Docs", page.title)
        assertTrue("Welcome" in page.text)
        assertTrue("Hello world !" in page.text || "Hello world!" in page.text)
        assertTrue("alert" !in page.text)
        assertTrue("color:red" !in page.text)
    }
}
