package dev.kira.platform.pdf

import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FlatePdfExtractorTest {
    @Test fun extractsFlateDecodeCompressedMultiPagePdf() {
        val page1 = deflate("BT (Quarterly Revenue Report 2026) Tj ET".encodeToByteArray())
        val page2 = deflate("BT [(Net Margin ) (42 percent)] TJ ET".encodeToByteArray())
        val out = ByteArrayOutputStream()
        out.write("%PDF-1.4\n1 0 obj << /Type /Page >> endobj\n2 0 obj << /Type /Page >> endobj\n".encodeToByteArray())
        out.write("3 0 obj << /Filter /FlateDecode /Length ${page1.size} >>\nstream\n".encodeToByteArray())
        out.write(page1)
        out.write("\nendstream\nendobj\n".encodeToByteArray())
        out.write("4 0 obj << /Filter /FlateDecode /Length ${page2.size} >>\nstream\n".encodeToByteArray())
        out.write(page2)
        out.write("\nendstream\nendobj\n%%EOF".encodeToByteArray())

        val result = PdfExtractor.extract(out.toByteArray())
        assertEquals(2, result.pageCount)
        assertTrue(result.extractionReliable)
        assertEquals(2, result.pages.size)
        assertTrue("Quarterly Revenue Report 2026" in result.pages[0].text)
        assertTrue("Net Margin 42 percent" in result.pages[1].text)
    }

    private fun deflate(input: ByteArray): ByteArray {
        val deflater = Deflater()
        deflater.setInput(input)
        deflater.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (!deflater.finished()) {
            val n = deflater.deflate(buf)
            out.write(buf, 0, n)
        }
        deflater.end()
        return out.toByteArray()
    }
}
