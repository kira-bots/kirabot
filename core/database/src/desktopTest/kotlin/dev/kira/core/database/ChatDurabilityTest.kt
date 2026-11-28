package dev.kira.core.database

import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * AT-CHAT-03, store part: a child JVM streams replies through the real repositories while the parent kills
 * it with SIGKILL at random points. After every kill the store must lose no acknowledged user message,
 * duplicate none, and leave every unfinished reply `interrupted` (retryable) after startup recovery.
 */
class ChatDurabilityTest {
    private val iterations = System.getProperty("kira.chat.durability.iterations")?.toIntOrNull() ?: 20

    @Test fun killsDuringStreamingLoseAndDuplicateNothing() {
        val directory = Files.createTempDirectory("kira-chat-durability").toFile()
        val key = Random.nextBytes(StoreKey.SIZE)
        val keyHex = key.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
        val acked = mutableSetOf<Int>()
        var interruptedSeen = 0
        var completedReplies = 0

        repeat(iterations) { iteration ->
            val process = ProcessBuilder(
                File(System.getProperty("java.home"), "bin/java").path,
                "-cp", System.getProperty("java.class.path"),
                ChatDurabilityChild::class.java.name, directory.path, keyHex,
            ).redirectError(ProcessBuilder.Redirect.INHERIT).start()
            val reader = process.inputStream.bufferedReader()
            val killAfter = Random.nextInt(1, 60)
            var lines = 0
            while (lines < killAfter) {
                val line = reader.readLine() ?: break
                if (line.startsWith("ACK ")) acked += line.removePrefix("ACK ").toInt()
                lines++
            }
            process.destroyForcibly()
            process.waitFor(10, TimeUnit.SECONDS)
            try {
                reader.lineSequence().forEach { if (it.startsWith("ACK ")) acked += it.removePrefix("ACK ").toInt() }
            } catch (_: java.io.IOException) {
            }

            val opened = assertIs<StoreOpenResult.Opened>(runBlocking { openChild(directory, key).open() }, "iteration $iteration")
            val store = opened.store
            try {
                assertEquals("ok", store.integrityCheck(), "iteration $iteration")
                val chat = store.chats.list(store.spaces.list().first().id).single()
                val messages = store.messages.list(chat.id)
                val users = messages.filter { it.role == "user" }
                val clientIds = users.map { it.client_msg_id }
                assertEquals(clientIds.size, clientIds.toSet().size, "iteration $iteration: duplicate user message")
                acked.forEach { i -> assertTrue("u-$i" in clientIds, "iteration $iteration: acknowledged message u-$i lost") }
                assertTrue(messages.none { it.state == "sending" || it.state == "streaming" }, "iteration $iteration: stale state")
                messages.filter { it.role == "assistant" }.forEach { reply ->
                    assertTrue(reply.state == "complete" || reply.state == "interrupted", "iteration $iteration: reply ${reply.state}")
                }
                interruptedSeen += opened.recovery.interruptedMessages.size
                completedReplies = messages.count { it.role == "assistant" && it.state == "complete" }
            } finally {
                store.close()
            }
        }
        println("[DATA-02] chat durability: $iterations SIGKILL iterations, ${acked.size} acknowledged user messages, " +
            "$completedReplies completed replies, $interruptedSeen messages recovered as interrupted")
        directory.deleteRecursively()
    }

    companion object {
        fun openChild(directory: File, key: ByteArray) = KiraStoreOpener(
            JvmEncryptedDriverFactory(directory),
            storeKeySource { StoreKeyResult.Ready(StoreKey(key), created = false) },
            appVersion = "durability",
        )
    }
}

/** Child for [ChatDurabilityTest]: sends user messages and streams replies, acknowledging each commit. */
object ChatDurabilityChild {
    @JvmStatic
    fun main(args: Array<String>) {
        val (dir, keyHex) = args
        val key = keyHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val opened = runBlocking { ChatDurabilityTest.openChild(File(dir), key).open() } as StoreOpenResult.Opened
        val store = opened.store
        val space = store.spaces.list().first()
        val chat = store.chats.list(space.id).firstOrNull() ?: store.chats.create(space.id)
        var i = store.messages.list(chat.id).count { it.role == "user" }
        while (true) {
            val user = store.messages.insertUserMessage(chat.id, "u-$i", "question $i").message
            println("ACK $i")
            System.out.flush()
            store.messages.transition(user.id, "sending", "complete")
            val reply = store.messages.startAssistant(chat.id, user.id, "route", "a-$i")
            val text = StringBuilder()
            repeat(Random.nextInt(3, 12)) { k ->
                text.append("token-$k ")
                store.messages.checkpoint(reply.id, 0, "text", text.toString())
                println("CP $i $k")
                System.out.flush()
            }
            store.messages.transition(reply.id, "streaming", "complete")
            println("DONE $i")
            System.out.flush()
            i++
        }
    }
}
