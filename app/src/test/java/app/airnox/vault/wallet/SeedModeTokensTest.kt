package app.airnox.vault.wallet

import app.airnox.vault.transport.ServedWallet
import app.airnox.vault.ui.onboarding.SeedMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SeedModeTokensTest {

    @Test
    fun `every mode onboarding can store has a wire token`() {
        // The map is a second spelling of SeedMode.storedSpelling. A mode added there and forgotten here would drop
        // its wallets from every session's registry, and a desktop would take them off as removed.
        for (mode in SeedMode.entries) {
            val token = SeedModeTokens.coreToken(mode.storedSpelling)
            assertEquals("${mode.name} has a token", true, token != null)
        }
        assertEquals("bip39", SeedModeTokens.coreToken(SeedMode.BIP39.storedSpelling))
        assertEquals("ton_mnemonic", SeedModeTokens.coreToken(SeedMode.TON_MNEMONIC.storedSpelling))
        assertEquals("raw_hd_seed", SeedModeTokens.coreToken(SeedMode.RAW_HD_SEED.storedSpelling))
    }

    @Test
    fun `the registry keeps every wallet in the wire spelling and leaves out an unreadable label`() {
        // Each wallet carries its name cleaned for the wire: the newline becomes a space and the bidi override goes;
        // the stored name is not touched.
        val served = SeedModeTokens.servedWallets(
            listOf(
                DeviceWallet("aaaa0000aaaa0001", "Cold\nstorage", "BIP-39"),
                DeviceWallet("aaaa0000aaaa0002", "Mystery", "not a label this build writes"),
                DeviceWallet("aaaa0000aaaa0003", "\u202ERaw", "Raw HD seed"),
            ),
        )
        assertEquals(
            listOf(
                ServedWallet("aaaa0000aaaa0001", "bip39", "Cold storage"),
                ServedWallet("aaaa0000aaaa0003", "raw_hd_seed", "Raw"),
            ),
            served,
        )
        assertNull(SeedModeTokens.coreToken("bip39")) // the WIRE spelling is not a stored label
    }
}
