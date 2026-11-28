package dev.kira.domain.providers

import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.model.ProviderAccountId
import dev.kira.core.model.RouteId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class AttachmentMapperTest {
    private fun resolved(dialect: Dialect, baseUrl: String, caps: CapabilitySet): ResolvedRoute {
        val acc = ProviderAccount(ProviderAccountId("a1"), "Test", dialect, AuthKind.API_KEY, baseUrl, null)
        val route = ModelRoute(RouteId("r1"), acc.id, "m1", "Test Model", ModelRole.MAIN)
        return ResolvedRoute(route, acc, caps, null)
    }

    @Test fun mapsNativePdfAndImageAndBuildsRecipientPreview() {
        val route = resolved(
            Dialect.ANTHROPIC_MESSAGES,
            "https://api.anthropic.com/v1",
            CapabilitySet(vision = true, pdfInput = true),
        )
        val res = AttachmentMapper.mapForRoute(
            route,
            listOf(
                OutboundAttachment("h1", "photo.jpg", "image/jpeg", byteArrayOf(1, 2, 3)),
                OutboundAttachment("h2", "spec.pdf", "application/pdf", "%PDF-1.4".encodeToByteArray()),
            ),
        )
        val ok = assertIs<Outcome.Success<MappedAttachmentResult>>(res).value
        assertEquals("api.anthropic.com", ok.preview.destinationHost)
        assertEquals(DeliveryMode.NATIVE_IMAGE, ok.preview.deliveryModes["photo.jpg"])
        assertEquals(DeliveryMode.NATIVE_PDF, ok.preview.deliveryModes["spec.pdf"])
        assertEquals(2, ok.parts.filterIsInstance<InferencePart.Attachment>().size)
    }

    @Test fun fallsBackToExtractedTextWhenRouteLacksNativePdf() {
        val route = resolved(
            Dialect.OPENAI_CHAT_COMPAT,
            "http://127.0.0.1:11434/v1",
            CapabilitySet(vision = false, pdfInput = false),
        )
        val res = AttachmentMapper.mapForRoute(
            route,
            listOf(
                OutboundAttachment(
                    sha256 = "h3",
                    fileName = "invoice.pdf",
                    mimeType = "application/pdf",
                    bytes = "%PDF-1.4".encodeToByteArray(),
                    extractedText = "--- Page 1 ---\nTotal: 500 EGP",
                    pageCount = 1,
                ),
            ),
        )
        val ok = assertIs<Outcome.Success<MappedAttachmentResult>>(res).value
        assertEquals(DeliveryMode.EXTRACTED_TEXT_FALLBACK, ok.preview.deliveryModes["invoice.pdf"])
        val text = assertIs<InferencePart.Text>(ok.parts.single()).text
        assertTrue("Total: 500 EGP" in text)

        // Image rejected cleanly when model lacks vision
        val imgFail = AttachmentMapper.mapForRoute(
            route,
            listOf(OutboundAttachment("h4", "pic.png", "image/png", byteArrayOf(1))),
        )
        assertIs<KiraError.InvalidRequest>(assertIs<Outcome.Failure>(imgFail).error)
    }
}
