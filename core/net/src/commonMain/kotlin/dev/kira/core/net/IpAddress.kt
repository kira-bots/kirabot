package dev.kira.core.net

/** An IPv4 (4 bytes) or IPv6 (16 bytes) address. */
class IpAddress(bytes: ByteArray) {
    private val octets: ByteArray = bytes.copyOf()

    init {
        require(octets.size == 4 || octets.size == 16) { "IP addresses are 4 or 16 bytes" }
    }

    val isV4: Boolean get() = octets.size == 4

    fun toByteArray(): ByteArray = octets.copyOf()

    internal fun u(i: Int): Int = octets[i].toInt() and 0xFF

    override fun equals(other: Any?): Boolean = other is IpAddress && octets.contentEquals(other.octets)

    override fun hashCode(): Int = octets.contentHashCode()

    override fun toString(): String = if (isV4) {
        (0 until 4).joinToString(".") { u(it).toString() }
    } else {
        (0 until 8).joinToString(":") { ((u(2 * it) shl 8) or u(2 * it + 1)).toString(16) }
    }

    companion object {
        /** Parses a strict dotted-quad IPv4 or an RFC 4291 IPv6 literal. Returns null for anything else. */
        fun parse(text: String): IpAddress? = parseV4(text) ?: parseV6(text)

        private fun parseV4(text: String): IpAddress? {
            val parts = text.split('.')
            if (parts.size != 4) return null
            val bytes = ByteArray(4)
            for ((i, p) in parts.withIndex()) {
                if (p.isEmpty() || p.length > 3 || !p.all { it in '0'..'9' }) return null
                if (p.length > 1 && p[0] == '0') return null // reject octal-looking forms
                val v = p.toInt()
                if (v > 255) return null
                bytes[i] = v.toByte()
            }
            return IpAddress(bytes)
        }

        private fun parseV6(input: String): IpAddress? {
            var text = input.removePrefix("[").removeSuffix("]")
            if (':' !in text) return null
            if ('%' in text) text = text.substringBefore('%') // zone index
            val doubleColon = text.indexOf("::")
            if (doubleColon != -1 && text.indexOf("::", doubleColon + 1) != -1) return null
            val head = if (doubleColon == -1) text else text.substring(0, doubleColon)
            val tail = if (doubleColon == -1) "" else text.substring(doubleColon + 2)
            val headWords = parseWords(head) ?: return null
            val tailWords = parseWords(tail) ?: return null
            val total = headWords.size + tailWords.size
            if (doubleColon == -1 && total != 8) return null
            if (doubleColon != -1 && total > 7) return null
            val words = headWords + List(8 - total) { 0 } + tailWords
            val bytes = ByteArray(16)
            for ((i, w) in words.withIndex()) {
                bytes[2 * i] = (w shr 8).toByte()
                bytes[2 * i + 1] = w.toByte()
            }
            return IpAddress(bytes)
        }

        /** Hex words, where the last group may be an embedded dotted-quad IPv4 address (two words). */
        private fun parseWords(part: String): List<Int>? {
            if (part.isEmpty()) return emptyList()
            val groups = part.split(':')
            val words = mutableListOf<Int>()
            for ((i, g) in groups.withIndex()) {
                if (i == groups.lastIndex && '.' in g) {
                    val v4 = parseV4(g) ?: return null
                    words += (v4.u(0) shl 8) or v4.u(1)
                    words += (v4.u(2) shl 8) or v4.u(3)
                } else {
                    if (g.isEmpty() || g.length > 4) return null
                    words += g.toIntOrNull(16) ?: return null
                }
            }
            return words
        }
    }
}

enum class AddressClass {
    PUBLIC,
    LOOPBACK,
    PRIVATE,
    LINK_LOCAL,
    SHARED_CGNAT,
    UNSPECIFIED,
    MULTICAST,
    BROADCAST,
    DOCUMENTATION,
    BENCHMARKING,
    UNIQUE_LOCAL,
    RESERVED,
}

/** IANA special-purpose registry classification. Anything not provably global unicast is non-public. */
object AddressClassifier {
    fun classify(ip: IpAddress): AddressClass = if (ip.isV4) classifyV4(ip.toByteArray()) else classifyV6(ip)

    private fun classifyV4(b: ByteArray): AddressClass {
        val a = b[0].toInt() and 0xFF
        val c = b[1].toInt() and 0xFF
        val d = b[2].toInt() and 0xFF
        return when {
            a == 0 -> AddressClass.UNSPECIFIED
            a == 10 -> AddressClass.PRIVATE
            a == 100 && c in 64..127 -> AddressClass.SHARED_CGNAT
            a == 127 -> AddressClass.LOOPBACK
            a == 169 && c == 254 -> AddressClass.LINK_LOCAL // includes cloud metadata at 169.254.169.254
            a == 172 && c in 16..31 -> AddressClass.PRIVATE
            a == 192 && c == 0 && d == 0 -> AddressClass.RESERVED
            a == 192 && c == 0 && d == 2 -> AddressClass.DOCUMENTATION
            a == 192 && c == 88 && d == 99 -> AddressClass.RESERVED
            a == 192 && c == 168 -> AddressClass.PRIVATE
            a == 198 && (c == 18 || c == 19) -> AddressClass.BENCHMARKING
            a == 198 && c == 51 && d == 100 -> AddressClass.DOCUMENTATION
            a == 203 && c == 0 && d == 113 -> AddressClass.DOCUMENTATION
            a in 224..239 -> AddressClass.MULTICAST
            b.all { it == 0xFF.toByte() } -> AddressClass.BROADCAST
            a >= 240 -> AddressClass.RESERVED
            else -> AddressClass.PUBLIC
        }
    }

    private fun classifyV6(ip: IpAddress): AddressClass {
        val b = ip.toByteArray()
        fun word(i: Int) = ((b[2 * i].toInt() and 0xFF) shl 8) or (b[2 * i + 1].toInt() and 0xFF)
        fun embeddedV4(from: Int) = classifyV4(b.copyOfRange(from, from + 4))
        val firstFiveZero = (0 until 5).all { word(it) == 0 }
        return when {
            b.all { it == 0.toByte() } -> AddressClass.UNSPECIFIED
            (0 until 7).all { word(it) == 0 } && word(7) == 1 -> AddressClass.LOOPBACK
            firstFiveZero && word(5) == 0xFFFF -> embeddedV4(12) // IPv4-mapped
            firstFiveZero && word(5) == 0 -> AddressClass.RESERVED // deprecated IPv4-compatible
            word(0) == 0x64 && word(1) == 0xff9b && (2 until 6).all { word(it) == 0 } -> embeddedV4(12) // NAT64
            word(0) == 0x64 && word(1) == 0xff9b && word(2) == 1 -> AddressClass.PRIVATE // local-use NAT64
            word(0) == 0x2001 && word(1) == 0x0db8 -> AddressClass.DOCUMENTATION
            word(0) == 0x2001 && word(1) < 0x0200 -> AddressClass.RESERVED // IETF protocol assignments, Teredo
            word(0) == 0x2002 -> embeddedV4(2) // 6to4
            (word(0) and 0xFE00) == 0xFC00 -> AddressClass.UNIQUE_LOCAL
            (word(0) and 0xFFC0) == 0xFE80 -> AddressClass.LINK_LOCAL
            (word(0) and 0xFFC0) == 0xFEC0 -> AddressClass.PRIVATE // deprecated site-local
            (word(0) and 0xFF00) == 0xFF00 -> AddressClass.MULTICAST
            (word(0) and 0xE000) == 0x2000 -> AddressClass.PUBLIC // 2000::/3 global unicast
            else -> AddressClass.RESERVED
        }
    }
}
