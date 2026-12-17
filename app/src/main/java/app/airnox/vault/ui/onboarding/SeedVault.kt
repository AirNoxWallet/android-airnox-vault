package app.airnox.vault.ui.onboarding

import app.airnox.vault.crypto.Bip39Wordlist
import app.airnox.vault.crypto.SeedGenerator

/** Seed-phrase generation and validation behind an interface. [supportedModes] lists what the device can really
 * do, so an unsupported mode is never offered. */
interface SeedVault {
    val supportedModes: Set<SeedMode>

    /** Whether the device's random source passes its own health check. Part of this seam rather than read from
     * crypto directly, because the screen that asks is the one that must not touch crypto — and because a test
     * needs to be able to answer "no" without breaking a device's CSPRNG. */
    fun entropySelfTest(): Boolean

    /** Generates a fresh phrase at [strength]. Throws [app.airnox.vault.crypto.EntropyUnavailableException] if the
     * random source fails its health check: a refusal, never a weaker phrase. */
    fun generateMnemonic(mode: SeedMode, strength: SeedGenerator.Bip39Strength): List<String>

    /** The BIP-39 wordlist, for suggesting words as they are typed. On the seam for the same reason the entropy
     * probe is: the screens that need it are the screens that must not touch crypto, and a test needs to hand them
     * a small list without loading a native library. */
    fun wordlist(): Bip39Wordlist

    /** True iff [input] — the exact text the user entered — is a valid import for [mode]: a BIP-39 phrase
     * (structure + wordlist + checksum) or a raw HD seed (hex, 16..64 bytes). */
    fun isValidImport(mode: SeedMode, input: String): Boolean
}
