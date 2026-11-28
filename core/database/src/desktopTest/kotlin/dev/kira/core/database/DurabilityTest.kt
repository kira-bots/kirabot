package dev.kira.core.database

import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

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
            val process = ProcessBuilder(
                File(System.getProperty("java.home"), "bin/java").path,
                "-cp", System.getProperty("java.class.path"),
                DurabilityChild::class.java.name,
                directory.path, name, keyHex, (maxAcked + 1).toString(),
            ).redirectError(ProcessBuilder.Redirect.INHERIT).start()

            val reader = process.inputStream.bufferedReader()
            var acked = maxAcked
            val killAfterAcks = Random.nextInt(1, 40)
            var seen = 0
            while (seen < killAfterAcks) {
                val line = reader.readLine() ?: break
                if (line.startsWith("ACK ")) {
                    acked = line.removePrefix("ACK ").toLong()
                    seen++
                }
            }
            process.destroyForcibly() // SIGKILL on Unix
            process.waitFor(10, TimeUnit.SECONDS)
            // Drain acknowledgements printed before the kill landed. The pipe may already be closed, in which
            // case the last acknowledgement read above is the bound (a weaker but still valid check).
            try {
                reader.lineSequence().forEach { if (it.startsWith("ACK ")) acked = it.removePrefix("ACK ").toLong() }
            } catch (_: java.io.IOException) {
            }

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
