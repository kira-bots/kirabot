package dev.kira.core.database

/**
 * The 256-bit store key (architecture §5.2). It is generated once, wrapped by the platform keystore
 * (T-R1-SEC-01) and passed to the cipher as a raw key, so no key derivation runs on each open.
 */
class StoreKey(bytes: ByteArray) {
    private val key = bytes.copyOf()

    init {
        require(key.size == SIZE) { "store keys are $SIZE bytes" }
    }

    /** SQLCipher raw-key form: `x'<64 hex digits>'`. */
    internal fun rawKeyLiteral(): String = "x'" + key.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') } + "'"

    internal fun bytes(): ByteArray = key.copyOf()

    /** Overwrites the key material. The object is unusable afterwards. */
    fun destroy() = key.fill(0)

    override fun toString(): String = "StoreKey(redacted)"

    companion object {
        const val SIZE = 32
    }
}
