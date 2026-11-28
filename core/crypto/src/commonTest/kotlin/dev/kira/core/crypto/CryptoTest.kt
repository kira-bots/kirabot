package dev.kira.core.crypto

import dev.kira.core.crypto.Sha256.toHex
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class Sha256Test {
    // FIPS 180-4 example vectors.
    @Test fun knownVectors() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", Sha256.hex(""))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Sha256.hex("abc"))
        assertEquals(
            "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1",
            Sha256.hex("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq"),
        )
        assertEquals(
            "cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0",
            Sha256.digest(ByteArray(1_000_000) { 'a'.code.toByte() }).toHex(),
        )
    }

    /** Lengths around the 55/56/64-byte padding boundaries hash to distinct 32-byte digests. */
    @Test fun paddingBoundaries() {
        val digests = (50..130).map { Sha256.digest(ByteArray(it) { 'x'.code.toByte() }).toHex() }
        assertEquals(digests.size, digests.toSet().size)
        digests.forEach { assertEquals(64, it.length) }
    }
}

class CanonicalJsonTest {
    private fun canon(json: String) = CanonicalJson.canonicalize(Json.parseToJsonElement(json))

    /** RFC 8785 §3.2.3 sorting example: UTF-16 code-unit order, including a surrogate pair. */
    @Test fun sortsByUtf16CodeUnits() {
        // Written with JSON escapes so no editor can normalize the characters.
        val input = """{"\u20ac":"Euro Sign","\r":"Carriage Return","\ufb33":"Hebrew Letter Dalet With Dagesh",""" +
            """"1":"One","\ud83d\ude00":"Emoji: Grinning Face","\u0080":"Control","\u00f6":"Latin Small Letter O With Diaeresis"}"""
        val keys = (Json.parseToJsonElement(canon(input)) as JsonObject).keys.toList()
        assertEquals(listOf("\r", "1", "\u0080", "\u00f6", "\u20ac", "\uD83D\uDE00", "\uFB33"), keys)
        val expected = "{\"\\r\":\"Carriage Return\",\"1\":\"One\",\"\u0080\":\"Control\"," +
            "\"\u00f6\":\"Latin Small Letter O With Diaeresis\",\"\u20ac\":\"Euro Sign\"," +
            "\"\uD83D\uDE00\":\"Emoji: Grinning Face\",\"\uFB33\":\"Hebrew Letter Dalet With Dagesh\"}"
        assertEquals(expected, canon(input))
    }

    @Test fun escapesLikeEcmaScript() {
        val value = JsonPrimitive("q\"b\\s/\b\u000C\n\r\t\u0001\u001f é")
        assertEquals("\"q\\\"b\\\\s/\\b\\f\\n\\r\\t\\u0001\\u001f é\"", CanonicalJson.canonicalize(value))
    }

    @Test fun removesWhitespaceAndKeepsArrayOrder() {
        assertEquals("""{"a":[3,1,2],"b":{"x":null,"y":true},"c":false}""", canon(""" { "c" : false , "b" : { "y" : true , "x" : null } , "a" : [ 3 , 1 , 2 ] } """))
    }

    @Test fun integersOnly() {
        assertEquals("[0,-5,9007199254740991]", canon("[0, -5, 9007199254740991]"))
        assertFailsWith<CanonicalJsonException> { canon("[1.5]") }
        assertFailsWith<CanonicalJsonException> { canon("[1e3]") }
        assertFailsWith<CanonicalJsonException> { canon("[9007199254740992]") }
    }

    @Test fun rejectsUnpairedSurrogates() {
        assertFailsWith<CanonicalJsonException> { CanonicalJson.canonicalize(JsonPrimitive("a\uD800b")) }
        assertFailsWith<CanonicalJsonException> { CanonicalJson.canonicalize(JsonPrimitive("\uDC00")) }
    }

    /** Property: canonical output re-parses to an equal value and is a fixed point. */
    @Test fun canonicalFormIsAFixedPoint() {
        val random = Random(8785)
        repeat(300) {
            val value = randomValue(random, depth = 0)
            val once = CanonicalJson.canonicalize(value)
            assertEquals(value, Json.parseToJsonElement(once))
            assertEquals(once, canon(once))
        }
    }

    /** Property: member order in the input never changes the canonical form. */
    @Test fun memberOrderDoesNotMatter() {
        val random = Random(17)
        repeat(200) {
            val members = (0 until random.nextInt(1, 8)).associate { randomString(random) to randomValue(random, 2) }
            val shuffled = JsonObject(members.entries.shuffled(random).associate { it.key to it.value })
            assertEquals(CanonicalJson.canonicalize(JsonObject(members)), CanonicalJson.canonicalize(shuffled))
        }
    }

    private fun randomValue(random: Random, depth: Int): JsonElement = when (if (depth > 2) random.nextInt(4) else random.nextInt(6)) {
        0 -> JsonNull
        1 -> JsonPrimitive(random.nextBoolean())
        2 -> JsonPrimitive(random.nextLong(-CanonicalJson.MAX_SAFE_INTEGER, CanonicalJson.MAX_SAFE_INTEGER))
        3 -> JsonPrimitive(randomString(random))
        4 -> JsonArray(List(random.nextInt(4)) { randomValue(random, depth + 1) })
        else -> JsonObject((0 until random.nextInt(4)).associate { randomString(random) to randomValue(random, depth + 1) })
    }

    private val alphabet = listOf("a", "Z", "0", " ", "\"", "\\", "\n", "\u0007", "é", "€", "ع", "😀", " ")

    private fun randomString(random: Random): String = buildString {
        repeat(random.nextInt(6)) { append(alphabet[random.nextInt(alphabet.size)]) }
    }
}
