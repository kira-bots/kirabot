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
        val acc = ProviderAccount(
            id = ProviderAccountId("a1"),
            label = "Test",
            dialect = dialect,
            authKind = AuthKind.API_KEY,
            baseUrl = baseUrl,
            allowCleartext = baseUrl.startsWith("http://"),
            secretRef = null,
            extraHeaders = emptyMap(),
            enabled = true,
            validatedAt = null,
            createdAt = 0L,
            updatedAt = 0L,
        )
        val route = ProviderRoute(
            id = RouteId("r1"),
            accountId = acc.id,
            modelId = "m1",
            displayName = "Test Model",
            role = ModelRole.MAIN,
            priority = 0,
            enabled = true,
            createdAt = 0L,
            updatedAt = 0L,
        )
        return ResolvedRoute(route, acc, caps, null)
    }

    @Test fun mapsNativePdfAndImageAndBuildsRecipientPreview() {
        val route = resolved(
            Dialect.ANTHROPIC_MESSAGES,
            "https://api.anthropic.com/v1",
            CapabilitySet(vision = true, pdf = true),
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
            CapabilitySet(vision = false, pdf = false),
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

    // Live OpenAI qualification 2026-12-05: a 160k-character report was cut at a fixed 120k characters with a bare
    // "[...truncated]", and the model invented the closing password. The budget follows the context window, and a
    // file that is still cut says so in words the model passes on.
    @Test fun aTextFileFitsTheModelsWindowAndACutFileSaysTheRestWasNotRead() {
        val report = "Access code: MAGNOLIA-3.\n" + "x".repeat(160_000) + "\nClosing password: QUARTZ-88."
        fun send(window: Int): String {
            val route = resolved(Dialect.OPENAI_RESPONSES, "https://api.openai.com/v1", CapabilitySet(contextWindow = window))
            val res = AttachmentMapper.mapForRoute(route, listOf(OutboundAttachment("h1", "report.txt", "text/plain", report.encodeToByteArray())))
            return assertIs<Outcome.Success<MappedAttachmentResult>>(res).value.parts.filterIsInstance<InferencePart.Text>().single().text
        }
        val whole = send(128_000)
        assertTrue("QUARTZ-88" in whole, "a 128k-token model gets the whole file")
        assertTrue("[Kira:" !in whole)

        val cut = send(32_768)
        assertTrue("QUARTZ-88" !in cut)
        assertTrue("only the first 65536 of ${report.length} characters" in cut, cut.takeLast(200))
        assertTrue("tell the user so" in cut)
    }

    @Test fun historicalBinaryAttachmentUsesPeekMimeTypeWithoutDecryptingBlob() = kotlinx.coroutines.test.runTest {
        val route = resolved(
            Dialect.GEMINI,
            "https://generativelanguage.googleapis.com",
            CapabilitySet(vision = true, pdf = true),
        )
        val spaceId = dev.kira.core.model.SpaceId("sp1")
        val chatId = dev.kira.core.model.ChatId("c1")
        val olderMsg = dev.kira.core.model.Message(
            id = dev.kira.core.model.MessageId("m-old"),
            spaceId = spaceId,
            chatId = chatId,
            parentId = null,
            branchRootId = null,
            versionOf = null,
            role = dev.kira.core.model.MessageRole.USER,
            state = dev.kira.core.model.MessageState.COMPLETE,
            routeId = null,
            clientMessageId = dev.kira.core.model.ClientMessageId("cm-old"),
            errorCode = null,
            parts = listOf(
                dev.kira.core.model.MessagePart(0, dev.kira.core.model.PartKind.TEXT, "See screenshot", null),
                dev.kira.core.model.MessagePart(2, dev.kira.core.model.PartKind.ATTACHMENT, "shot.png", "sha256-old-img"),
            ),
            createdAt = 1L,
            updatedAt = 1L,
        )
        val currentMsg = olderMsg.copy(
            id = dev.kira.core.model.MessageId("m-cur"),
            clientMessageId = dev.kira.core.model.ClientMessageId("cm-cur"),
            parts = listOf(dev.kira.core.model.MessagePart(0, dev.kira.core.model.PartKind.TEXT, "Follow up", null)),
        )
        var loadCalls = 0
        var peekCalls = 0
        val source = object : AttachmentSource {
            override suspend fun peekMimeType(spaceId: dev.kira.core.model.SpaceId, sha256: String): String {
                peekCalls++
                return "image/png"
            }

            override suspend fun load(spaceId: dev.kira.core.model.SpaceId, sha256: String): Outcome<StoredAttachment> {
                loadCalls++
                return Outcome.Success(StoredAttachment("image/png", byteArrayOf(1, 2, 3)))
            }
        }
        val built = assertIs<Outcome.Success<List<InferenceMessage>>>(
            InferenceHistory.build(listOf(olderMsg, currentMsg), route, source, current = currentMsg.id),
        ).value
        assertEquals(1, peekCalls, "historical binary attachment should inspect metadata-only MIME")
        assertEquals(0, loadCalls, "historical binary attachment must NOT decrypt blob from disk")
        val oldText = built.first().parts.filterIsInstance<InferencePart.Text>().joinToString("\n") { it.text }
        assertTrue("Earlier attachment: shot.png (image/png" in oldText, oldText)
    }
}
