package app.airnox.vault.crypto

/** Kotlin binding to the native seed keystore (Argon2id, then AES-256-GCM). The seed never crosses this boundary:
 * it is sealed from native memory and opened only by [app.airnox.vault.wallet.WalletSession.openResult]. */
object SeedKeystore {
    init {
        System.loadLibrary("airnox_vault")
    }

    /** An Argon2id cost: passes and bytes of memory. */
    data class KdfCost(val opsLimit: Long, val memLimit: Long) {
        companion object {
            /** The core's Argon2id INTERACTIVE preset: the floor, and the light cost the tests seal at. */
            fun interactive(): KdfCost = costBounds().floor
        }
    }

    /** The cost bounds: a new seal lies within [floor] to [sealCeiling], an opened frame within [floor] to
     * [openCeiling]. */
    data class CostBounds(val floor: KdfCost, val sealCeiling: KdfCost, val openCeiling: KdfCost) {
        companion object {
            /** The bounds from the native guard's six values: floor, seal ceiling, open ceiling, each (ops, mem). */
            fun of(v: LongArray): CostBounds {
                require(v.size == 6) { "cost bounds: ${v.size} values, not 6" }
                return CostBounds(KdfCost(v[0], v[1]), KdfCost(v[2], v[3]), KdfCost(v[4], v[5]))
            }
        }
    }

    /** What opening a frame said; the native codes are the ordinals. Only [WRONG_PASSWORD] tested the password. */
    enum class UnsealResult {
        OPENED,

        /** The GCM tag did not verify: a wrong password (or a changed ciphertext, which it cannot tell apart). */
        WRONG_PASSWORD,

        /** Argon2id could not get the memory; the password was not tested. */
        OUT_OF_MEMORY,

        /** The frame records a cost outside [costBounds]; refused before any work. */
        COST_OUT_OF_BOUNDS,

        /** Not a well-formed frame, or its payload is not a seed. */
        MALFORMED,

        /** It opened, but holds another wallet's seed than the one named. */
        WRONG_WALLET,

        /** It opened, but a relock overtook it and the seed was dropped again (Kotlin's own; no native code). */
        OVERTAKEN,
        ;

        companion object {
            fun of(code: Int): UnsealResult = entries.getOrNull(code)?.takeIf { it != OVERTAKEN } ?: MALFORMED
        }
    }

    /** The bounds a frame's cost must lie in, from the native guard (one source for both sides). */
    fun costBounds(): CostBounds = CostBounds.of(nativeCostBounds())

    /** Milliseconds one Argon2id derivation at [cost] takes here, or null when it could not get the memory. Blocks
     * for that long; [cost] must lie within the seal bounds of [costBounds]. */
    fun probeMillis(cost: KdfCost): Long? {
        val start = System.nanoTime()
        return if (nativeProbe(cost.opsLimit, cost.memLimit)) (System.nanoTime() - start) / 1_000_000L else null
    }

    /** Seal the BIP-39 seed derived from [mnemonic] + [passphrase] under [password]; returns the SWKS frame.
     * [passphrase] crosses as Java modified UTF-8, which equals standard UTF-8 for ASCII: BIP-39 passphrases are
     * expected ASCII (as on Desktop). */
    fun sealBip39(password: CharArray, mnemonic: List<String>, passphrase: String, cost: KdfCost): ByteArray =
        nativeSealBip39(password, mnemonic.toTypedArray(), passphrase, cost.opsLimit, cost.memLimit)

    /** Seal a raw HD seed (hex) under [password]; returns the SWKS frame. Throws as [sealBip39]. */
    fun sealRawSeed(password: CharArray, seedHex: String, cost: KdfCost): ByteArray =
        nativeSealRawSeed(password, seedHex, cost.opsLimit, cost.memLimit)

    private external fun nativeSealBip39(
        password: CharArray,
        mnemonic: Array<String>,
        passphrase: String,
        opsLimit: Long,
        memLimit: Long,
    ): ByteArray

    private external fun nativeSealRawSeed(password: CharArray, seedHex: String, opsLimit: Long, memLimit: Long): ByteArray
    private external fun nativeCostBounds(): LongArray
    private external fun nativeProbe(opsLimit: Long, memLimit: Long): Boolean
}
