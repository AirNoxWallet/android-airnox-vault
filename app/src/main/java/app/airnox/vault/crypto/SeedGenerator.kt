package app.airnox.vault.crypto

/** Kotlin binding to the native seed-phrase primitives. It holds no cryptographic logic, and the derived seed
 * never crosses this boundary: only the words do, because the user has to write them down. */
object SeedGenerator {
    init {
        System.loadLibrary("airnox_vault")
    }

    /** BIP-39 entropy sizes (bits) the core accepts, mapping to 12/15/18/21/24 words. */
    enum class Bip39Strength(val entropyBits: Int, val words: Int) {
        WORDS_12(128, 12),
        WORDS_15(160, 15),
        WORDS_18(192, 18),
        WORDS_21(224, 21),
        WORDS_24(256, 24),
    }

    /** Generates a fresh BIP-39 phrase from the device's CSPRNG. Throws [EntropyUnavailableException], and returns
     * nothing, if the CSPRNG fails its health check. */
    fun generateBip39(strength: Bip39Strength): List<String> =
        nativeGenerateBip39(strength.entropyBits).asList()

    /** Probe the CSPRNG the same way generation does, without generating. */
    fun rngSelfTest(): Boolean = nativeRngSelfTest()

    /** The canonical 2048-word English BIP-39 wordlist, in its defining order. */
    fun wordlist(): List<String> = nativeWordlist().asList()

    /** True iff [phrase] is a structurally valid, wordlist-correct, checksum-correct BIP-39 mnemonic. */
    fun isValidBip39(phrase: String): Boolean = nativeValidateBip39(phrase)

    /** True iff [hex] is a valid raw BIP-32 HD seed: optional 0x prefix, even-length hex, decoding to 16..64
     * bytes. Same acceptance rules as Desktop's raw-seed import. */
    fun isValidRawHdSeed(hex: String): Boolean = nativeValidateRawHdSeed(hex)

    private external fun nativeGenerateBip39(entropyBits: Int): Array<String>
    private external fun nativeRngSelfTest(): Boolean
    private external fun nativeWordlist(): Array<String>
    private external fun nativeValidateBip39(phrase: String): Boolean
    private external fun nativeValidateRawHdSeed(hex: String): Boolean
}
