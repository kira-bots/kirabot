package dev.kira.platform.pdf

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PdfExtractorTest {
    @Test fun extractsEnglishAndArabicUtf16BePdfText() {
        // Minimal valid PDF with English Tj + UTF-16BE Arabic ("مرحبا") hex Tj
        val arabicUtf16Be = "FEFF06450631062D06280627"
        val pdf = """
            %PDF-1.4
            1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj
            2 0 obj << /Type /Pages /Kids [3 0 R] /Count 1 >> endobj
            3 0 obj << /Type /Page /Parent 2 0 R /Contents 4 0 R >> endobj
            4 0 obj << /Length 64 >> stream
            BT (Hello Kira PDF) Tj <$arabicUtf16Be> Tj ET
            endstream endobj
            %%EOF
        """.trimIndent().encodeToByteArray()

        assertTrue(PdfExtractor.isPdf(pdf))
        val res = PdfExtractor.extract(pdf)
        assertEquals(1, res.pageCount)
        assertTrue(res.extractionReliable)
        assertTrue("Hello Kira PDF" in res.fullText)
        assertTrue("مرحبا" in res.fullText)
    }

    @Test fun rejectsNonPdfAndFlagsEmptyScannedPdfAsUnreliable() {
        assertFalse(PdfExtractor.isPdf("not a pdf".encodeToByteArray()))
        val scanned = "%PDF-1.4\n1 0 obj << /Type /Page >> endobj\n%%EOF".encodeToByteArray()
        val res = PdfExtractor.extract(scanned)
        assertEquals(1, res.pageCount)
        assertFalse(res.extractionReliable)
    }
}
