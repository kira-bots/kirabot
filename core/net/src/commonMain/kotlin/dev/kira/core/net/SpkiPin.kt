package dev.kira.core.net

import dev.kira.core.crypto.Sha256
import dev.kira.core.crypto.Sha256.toHex

private const val SPKI_SHA256_HEX_LENGTH = 64
private const val DER_TAG_INTEGER = 0x02
private const val DER_TAG_SEQUENCE = 0x30
private const val DER_TAG_CONTEXT_CONSTRUCTED_0 = 0xA0

private data class DerElement(
    val tag: Int,
    val start: Int,
    val valueStart: Int,
    val end: Int,
)

/**
 * Extracts the DER-encoded `SubjectPublicKeyInfo` TLV bytes from an X.509 DER certificate (RFC 5280 §4.1).
 *
 * Returns `null` if [certDer] is truncated, malformed, uses indefinite lengths, or does not match the
 * X.509 `Certificate -> TBSCertificate -> SubjectPublicKeyInfo` structure.
 */
fun extractSpkiDer(certDer: ByteArray): ByteArray? {
    val cert = readDerElement(certDer, 0, certDer.size) ?: return null
    if (cert.tag != DER_TAG_SEQUENCE || cert.end != certDer.size) return null

    val tbs = readDerElement(certDer, cert.valueStart, cert.end) ?: return null
    if (tbs.tag != DER_TAG_SEQUENCE) return null

    var cursor = tbs.valueStart
    val first = readDerElement(certDer, cursor, tbs.end) ?: return null
    val serial = if (first.tag == DER_TAG_CONTEXT_CONSTRUCTED_0) {
        cursor = first.end
        readDerElement(certDer, cursor, tbs.end) ?: return null
    } else {
        first
    }
    if (serial.tag != DER_TAG_INTEGER) return null
    cursor = serial.end

    // Skip signature (AlgorithmIdentifier), issuer (Name), validity (Validity), subject (Name).
    repeat(4) {
        val field = readDerElement(certDer, cursor, tbs.end) ?: return null
        if (field.tag != DER_TAG_SEQUENCE) return null
        cursor = field.end
    }

    val spki = readDerElement(certDer, cursor, tbs.end) ?: return null
    if (spki.tag != DER_TAG_SEQUENCE) return null
    return certDer.copyOfRange(spki.start, spki.end)
}

/** Computes lowercase 64-char SHA-256 hex of a DER-encoded `SubjectPublicKeyInfo`. */
fun computeSpkiSha256Hex(spkiDer: ByteArray): String = Sha256.digest(spkiDer).toHex()

/** Extracts `SubjectPublicKeyInfo` from an X.509 DER certificate and returns its lowercase SHA-256 hex digest. */
fun computeCertSpkiSha256Hex(certDer: ByteArray): String? {
    val spki = extractSpkiDer(certDer) ?: return null
    return computeSpkiSha256Hex(spki)
}

/** Returns true iff [hex] is a 64-character ASCII hex SHA-256 fingerprint. */
fun isValidSpkiSha256Hex(hex: String): Boolean {
    val clean = hex.trim().lowercase()
    if (clean.length != SPKI_SHA256_HEX_LENGTH) return false
    for (i in 0 until SPKI_SHA256_HEX_LENGTH) {
        if (!isLowerHex(clean[i].code)) return false
    }
    return true
}

/** Constant-time case-insensitive comparison of two 64-char hex SPKI SHA-256 fingerprints. */
fun matchesSpkiPin(actualHex: String, expectedHex: String): Boolean {
    val actual = actualHex.trim().lowercase()
    val expected = expectedHex.trim().lowercase()
    if (actual.length != SPKI_SHA256_HEX_LENGTH || expected.length != SPKI_SHA256_HEX_LENGTH) {
        return false
    }
    var diff = 0
    var invalid = 0
    for (i in 0 until SPKI_SHA256_HEX_LENGTH) {
        val a = actual[i].code
        val e = expected[i].code
        diff = diff or (a xor e)
        if (!isLowerHex(a) || !isLowerHex(e)) {
            invalid = 1
        }
    }
    return diff == 0 && invalid == 0
}

private fun isLowerHex(code: Int): Boolean =
    (code in '0'.code..'9'.code) || (code in 'a'.code..'f'.code)

private fun readDerElement(bytes: ByteArray, offset: Int, limit: Int): DerElement? {
    if (offset < 0 || offset >= limit || limit > bytes.size) return null
    var pos = offset
    val firstTag = bytes[pos++].toInt() and 0xFF
    val tag = if ((firstTag and 0x1F) == 0x1F) {
        // High-tag-number form: consume continuation octets cleanly.
        var count = 0
        while (true) {
            if (pos >= limit || count >= 4) return null
            val next = bytes[pos++].toInt() and 0xFF
            count++
            if ((next and 0x80) == 0) break
        }
        -1
    } else {
        firstTag
    }

    if (pos >= limit) return null
    val lenByte = bytes[pos++].toInt() and 0xFF
    val contentLen: Int = if ((lenByte and 0x80) == 0) {
        lenByte
    } else {
        val numLenBytes = lenByte and 0x7F
        if (numLenBytes == 0 || numLenBytes > 4 || pos + numLenBytes > limit) return null
        if (bytes[pos] == 0.toByte()) return null
        var acc = 0L
        repeat(numLenBytes) {
            acc = (acc shl 8) or (bytes[pos++].toInt() and 0xFF).toLong()
        }
        if (acc < 128L || acc > (limit - pos).toLong()) return null
        acc.toInt()
    }

    val valueStart = pos
    val end = valueStart + contentLen
    if (end < valueStart || end > limit) return null
    return DerElement(tag = tag, start = offset, valueStart = valueStart, end = end)
}
