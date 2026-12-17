package app.airnox.vault.ui.onboarding

import app.airnox.vault.crypto.Bip39Wordlist
import app.airnox.vault.crypto.SeedGenerator

/** The real [SeedVault], over the native [SeedGenerator]. It creates and imports BIP-39 phrases and imports raw HD
 * seeds; any other mode fails loud rather than falling back to something less secure. */
class NativeSeedVault : SeedVault {
    override val supportedModes: Set<SeedMode> = setOf(SeedMode.BIP39, SeedMode.RAW_HD_SEED)

    override fun entropySelfTest(): Boolean = SeedGenerator.rngSelfTest()

    override fun wordlist(): Bip39Wordlist = Bip39Wordlist.native

    override fun generateMnemonic(mode: SeedMode, strength: SeedGenerator.Bip39Strength): List<String> = when (mode) {
        SeedMode.BIP39 -> SeedGenerator.generateBip39(strength)
        // Raw seed and TON are not generated on this device (raw is import-only; TON is deferred).
        SeedMode.RAW_HD_SEED, SeedMode.TON_MNEMONIC ->
            throw UnsupportedOperationException("$mode has no device-generated phrase")
    }

    override fun isValidImport(mode: SeedMode, input: String): Boolean = when (mode) {
        SeedMode.BIP39 -> SeedGenerator.isValidBip39(input)
        SeedMode.RAW_HD_SEED -> SeedGenerator.isValidRawHdSeed(input)
        SeedMode.TON_MNEMONIC ->
            throw UnsupportedOperationException("native TON support lands in a later slice")
    }
}
