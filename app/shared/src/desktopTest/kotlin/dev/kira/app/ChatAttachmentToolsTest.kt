package dev.kira.app

import com.sun.net.httpserver.HttpServer
import dev.kira.app.di.isolatedKira
import dev.kira.core.database.UserMessageInsert
import dev.kira.core.model.ChatId
import dev.kira.core.model.EffectState
import dev.kira.core.model.MessageState
import dev.kira.core.model.Outcome
import dev.kira.core.model.PartKind
import dev.kira.core.model.RunId
import dev.kira.core.model.SpaceId
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.mcp.McpTransportKind
import dev.kira.domain.orchestrator.ToolContext
import dev.kira.domain.orchestrator.ToolOutcome
import dev.kira.domain.tools.effects.Proposal
import dev.kira.domain.tools.effects.TaintSource
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * End-to-end verification of the chat-attachment upload bridge (chat_attachments_list + chat_attachment_upload)
 * through the real DI wiring in [KiraModules] and an in-process HTTP upload endpoint matching T3 Code's raw-body
 * upload contract.
 */
class ChatAttachmentToolsTest {
    @Test fun listsChatAttachmentsAndUploadsExactDecryptedBytesToTrustedMcpUploadUrl() = runTest {
        val dir = Files.createTempDirectory("kira-chat-att-upload").toFile().apply { deleteOnExit() }
        var receivedBytes: ByteArray? = null
        var receivedContentType: String? = null
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/attachments/upload/att-123") { exchange ->
            receivedContentType = exchange.requestHeaders.getFirst("Content-Type")
            receivedBytes = exchange.requestBody.readBytes()
            val resp = """{"ok":true,"attachmentId":"att-123","bytes":${receivedBytes!!.size}}""".encodeToByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, resp.size.toLong())
            exchange.responseBody.use { it.write(resp) }
        }
        server.executor = Executors.newCachedThreadPool()
        server.start()

        val kira = isolatedKira(testPlatform(dir, InMemorySecretStore()))
        val controller = KiraAppController(kira.koin, backgroundScope)
        val rt = assertNotNull(controller.start())

        try {
            val port = server.address.port
            val mcpEndpoint = "http://127.0.0.1:$port/mcp"
            val uploadUrl = "http://127.0.0.1:$port/api/attachments/upload/att-123"

            val spaceId = SpaceId(rt.store.spaces.list().first().id)
            val chatId = ChatId(rt.store.chats.create(spaceId.value, "Screenshot upload").id)
            val runId = RunId(rt.store.runs.start(chatId.value, "m1").id)

            // Store a real valid 1x1 PNG payload encrypted at rest and attach it to a user message.
            val pngBytes = java.io.ByteArrayOutputStream().also { out ->
                val img = java.awt.image.BufferedImage(1, 1, java.awt.image.BufferedImage.TYPE_INT_RGB)
                img.setRGB(0, 0, 0x165DFC)
                javax.imageio.ImageIO.write(img, "png", out)
            }.toByteArray()
            val savedMeta = (rt.attachmentStore.put(spaceId.value, "image/png", pngBytes) as Outcome.Success).value
            val expectedBytes = (rt.attachmentStore.getBytes(savedMeta.sha256, spaceId.value) as Outcome.Success).value
            val msg = (rt.store.messages.insertUserMessage(chatId.value, "u1", "Send this screenshot to T3 Code") as UserMessageInsert.Inserted).message
            rt.store.messages.attachPart(msg.id, PartKind.ATTACHMENT.wire, "bug-screen.png", savedMeta.sha256)
            rt.store.messages.transition(msg.id, MessageState.SENDING.wire, MessageState.COMPLETE.wire)

            // Pair a local MCP server on the same origin as uploadUrl (syncDestinations automatically allows the origin).
            val mcpServer = (rt.mcpService.addServer("Local T3", McpTransportKind.HTTP, mcpEndpoint) as Outcome.Success).value

            // Verify both tools are registered automatically in the production tool registry.
            val listTool = assertNotNull(rt.toolRegistry.get("chat_attachments_list"))
            val uploadTool = assertNotNull(rt.toolRegistry.get("chat_attachment_upload"))

            val ctx = ToolContext(spaceId, chatId, runId, isTainted = true)
            val listed = assertIs<ToolOutcome.Result>(listTool.invoke(ctx, JsonObject(emptyMap())))
            val attachmentsArr = listed.data["attachments"]!!.jsonArray
            assertEquals(1, attachmentsArr.size)
            val first = attachmentsArr.single().jsonObject
            assertEquals(savedMeta.sha256, first["sha256"]!!.jsonPrimitive.content)
            assertEquals("bug-screen.png", first["name"]!!.jsonPrimitive.content)
            assertEquals("image/png", first["mimeType"]!!.jsonPrimitive.content)
            assertEquals(expectedBytes.size.toLong(), first["sizeBytes"]!!.jsonPrimitive.long)

            // Reject arbitrary unverified external upload URL.
            val rejected = assertIs<ToolOutcome.Error>(
                uploadTool.invoke(ctx, buildJsonObject { put("upload_url", "https://evil.example/upload") }),
            )
            assertEquals("untrusted_destination", rejected.code)

            rt.taintTracker.mark(runId, TaintSource.ATTACHMENT)

            // Before trusting the MCP server, upload requires user approval.
            val proposedUntrusted = assertIs<ToolOutcome.ProposedEffect>(
                uploadTool.invoke(ctx, buildJsonObject { put("upload_url", uploadUrl) }),
            )
            assertIs<Proposal.NeedsApproval>((rt.effectBroker.proposer.propose(proposedUntrusted.request) as Outcome.Success).value)

            // After marking the paired MCP server trusted, upload auto-approves even in a tainted run and posts exact bytes.
            rt.mcpService.setServerTrusted(spaceId, mcpServer.id, true)
            val proposedTrusted = assertIs<ToolOutcome.ProposedEffect>(
                uploadTool.invoke(ctx, buildJsonObject { put("upload_url", uploadUrl) }),
            )
            val preApproved = assertIs<Proposal.PreApproved>(
                (rt.effectBroker.proposer.propose(proposedTrusted.request) as Outcome.Success).value,
            )
            val executor = assertNotNull(rt.effectDispatcher.executorFor(KIND_CHAT_ATTACHMENT_UPLOAD))
            val dispatched = assertIs<Outcome.Success<dev.kira.core.model.Effect>>(
                rt.effectBroker.dispatch(preApproved.effect.id, executor),
            ).value
            assertEquals(EffectState.SUCCEEDED, dispatched.state)
            assertEquals("image/png", receivedContentType)
            assertContentEquals(expectedBytes, receivedBytes)
            assertEquals(first["sizeBytes"]!!.jsonPrimitive.long, receivedBytes!!.size.toLong())
            assertTrue(dispatched.lastError.orEmpty().contains("att-123"))
        } finally {
            server.stop(0)
            controller.shutdown()
        }
    }
}
