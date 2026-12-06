package dev.kira.core.database

import java.io.File
import java.nio.file.Files
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Power-loss simulation (architecture §5.1): a child JVM commits rows in a loop and prints an
 * acknowledgement after each commit; the parent kills it with SIGKILL at a random moment, then reopens
 * the store and checks integrity and that every acknowledged row is present.
 *
 * SIGKILL tests process death, not a kernel crash or power cut, so it proves Kira's commit protocol, not
 * the device's storage stack.
 */
class DurabilityTest {
    private val iterations = System.getProperty("kira.durability.iterations")?.toIntOrNull() ?: 25

    @Test fun everyAcknowledgedWriteSurvivesSigkill() {
        val directory = Files.createTempDirectory("kira-durability").toFile()
        val keyBytes = Random.Default.nextBytes(StoreKey.SIZE)
        val keyHex = keyBytes.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
        val factory = JvmEncryptedDriverFactory(directory)
        val name = "durability.db"
        factory.open(name, StoreKey(keyBytes), SpikeSchema).close()

        var maxAcked = 0L
        repeat(iterations) { iteration ->
            val killAfterAcks = Random.nextInt(1, 40)
            val acked = killAfterAcknowledgements(
                DurabilityChild::class.java, listOf(directory.path, name, keyHex, (maxAcked + 1).toString()), killAfterAcks,
                label = "iteration $iteration",
            )
            assertTrue(acked > maxAcked, "iteration $iteration: the child acknowledged no new commit")

            val driver = factory.open(name, StoreKey(keyBytes), SpikeSchema)
            try {
                assertEquals("ok", StoreVerifier.integrityCheck(driver), "iteration $iteration")
                val count = driver.queryString("SELECT count(*) FROM note WHERE id <= $acked")!!.toLong()
                assertEquals(acked, count, "iteration $iteration: acknowledged rows missing")
                val max = driver.queryString("SELECT coalesce(max(id), 0) FROM note")!!.toLong()
                assertTrue(max >= acked)
                maxAcked = max
            } finally {
                driver.close()
            }
        }
        println("[spike] durability: $iterations SIGKILL iterations, $maxAcked rows, integrity ok")
        directory.deleteRecursively()
    }

    /**
     * Issue #107: a child that exited before its first acknowledgement, or never printed one, used to count as a
     * killed iteration with nothing to check, so the loop could pass with no writes. Both now fail the iteration.
     */
    @Test fun aChildThatExitsBeforeAcknowledgingFailsTheIteration() {
        val error = assertFailsWith<AssertionError> {
            killAfterAcknowledgements(ExitingChild::class.java, emptyList(), killAfterAcks = 1, label = "exiting child")
        }
        assertTrue("exited with status 3" in error.message.orEmpty(), error.message)
    }

    @Test fun aSilentChildTimesOut() {
        val error = assertFailsWith<AssertionError> {
            killAfterAcknowledgements(SilentChild::class.java, emptyList(), killAfterAcks = 1, label = "silent child", ackTimeoutMillis = 3_000)
        }
        assertTrue("no acknowledgement within" in error.message.orEmpty(), error.message)
    }

    /**
     * Starts [child] and reads its `ACK <id>` lines until [killAfterAcks] arrived, each within [ackTimeoutMillis].
     * Fails if the child exits first or stays silent. Then kills the still-running child with SIGKILL, checks that
     * the kill ended it, and returns the last acknowledged id, including any printed before the kill landed.
     */
    private fun killAfterAcknowledgements(
        child: Class<*>,
        args: List<String>,
        killAfterAcks: Int,
        label: String,
        ackTimeoutMillis: Long = ACK_TIMEOUT_MILLIS,
    ): Long {
        val process = ProcessBuilder(
            listOf(File(System.getProperty("java.home"), "bin/java").path, "-cp", System.getProperty("java.class.path"), child.name) + args,
        ).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val lines = LinkedBlockingQueue<String>()
        val reader = thread(isDaemon = true, name = "durability-child-output") {
            try {
                process.inputStream.bufferedReader().forEachLine { lines.put(it) }
            } catch (_: java.io.IOException) {
            }
            lines.put(END_OF_OUTPUT)
        }
        try {
            var acked = 0L
            var seen = 0
            while (seen < killAfterAcks) {
                val line = lines.poll(ackTimeoutMillis, TimeUnit.MILLISECONDS)
                    ?: fail("$label: no acknowledgement within $ackTimeoutMillis ms (after $seen)")
                if (line === END_OF_OUTPUT) {
                    process.waitFor(10, TimeUnit.SECONDS)
                    val status = if (process.isAlive) "still running" else "exited with status ${process.exitValue()}"
                    fail("$label: the child $status before acknowledgement ${seen + 1}")
                }
                if (line.startsWith("ACK ")) {
                    acked = line.removePrefix("ACK ").toLong()
                    seen++
                }
            }
            assertTrue(process.isAlive, "$label: the child stopped on its own before the kill")
            process.destroyForcibly() // SIGKILL on Unix
            assertTrue(process.waitFor(10, TimeUnit.SECONDS), "$label: the child survived SIGKILL")
            // Acknowledgements printed before the kill landed are drained once the output closes.
            reader.join(10_000)
            lines.forEach { if (it !== END_OF_OUTPUT && it.startsWith("ACK ")) acked = it.removePrefix("ACK ").toLong() }
            return acked
        } finally {
            process.destroyForcibly()
        }
    }

    private companion object {
        /** The first acknowledgement includes a JVM start and opening the encrypted store. */
        const val ACK_TIMEOUT_MILLIS = 30_000L
        val END_OF_OUTPUT = String(charArrayOf('\u0000'))
    }
}

/** Child process for [DurabilityTest]. Commits one row per transaction and acknowledges after commit. */
object DurabilityChild {
    @JvmStatic
    fun main(args: Array<String>) {
        val (dir, name, keyHex, start) = args
        val key = StoreKey(keyHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
        val driver = JvmEncryptedDriverFactory(File(dir)).open(name, key, SpikeSchema)
        var id = start.toLong()
        while (true) {
            driver.inTransaction { driver.insertNote(id, "row $id " + "x".repeat(200)) }
            println("ACK $id")
            System.out.flush()
            id++
        }
    }
}

/** Regression fixture for [DurabilityTest]: fails at startup, as a broken child would, before any acknowledgement. */
object ExitingChild {
    @JvmStatic
    fun main(args: Array<String>) {
        kotlin.system.exitProcess(3)
    }
}

/** Regression fixture for [DurabilityTest]: runs but never acknowledges a commit. */
object SilentChild {
    @JvmStatic
    fun main(args: Array<String>) {
        Thread.sleep(Long.MAX_VALUE)
    }
}
