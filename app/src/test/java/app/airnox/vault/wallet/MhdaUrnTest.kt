package app.airnox.vault.wallet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Reading a labelled segment out of an mhda URN. */
class MhdaUrnTest {

    private val plain = "urn:mhda:nt:evm:ci:1:dt:bip44:dp:m/44'/60'/0'/0/0:wi:73c5da0a03d2d080"

    @Test
    fun `reads each segment of an ordinary urn`() {
        assertEquals("m/44'/60'/0'/0/0", MhdaUrn.path(plain))
        assertEquals("bip44", MhdaUrn.segment(plain, "dt"))
        assertEquals("evm", MhdaUrn.segment(plain, "nt"))
        assertEquals("73c5da0a03d2d080", MhdaUrn.segment(plain, "wi"))
    }

    @Test
    fun `an all-hardened path survives, quotes and all`() {
        val sol = "urn:mhda:nt:solana:ci:mainnet:dt:slip10:dp:m/44'/501'/3'/0':wi:73c5da0a03d2d080"
        assertEquals("m/44'/501'/3'/0'", MhdaUrn.path(sol))
    }

    @Test
    fun `an optional segment between dp and wi does not pollute the path`() {
        // What a slice from ":dp:" to ":wi:" would return: "m/44'/60'/0'/0/0:aa:ed25519".
        val withAlgo = "urn:mhda:nt:evm:ci:1:dt:bip44:dp:m/44'/60'/0'/0/0:aa:ed25519:wi:73c5da0a03d2d080"
        assertEquals("m/44'/60'/0'/0/0", MhdaUrn.path(withAlgo))
        assertEquals("ed25519", MhdaUrn.segment(withAlgo, "aa"))
    }

    @Test
    fun `a urn with no path says so instead of answering an empty one`() {
        val noPath = "urn:mhda:nt:ton:ci:mainnet:dt:root:wi:73c5da0a03d2d080"
        assertNull(MhdaUrn.path(noPath))
        assertNull(MhdaUrn.segment(noPath, "nope"))
    }

    @Test
    fun `a trailing label with no value is not a value`() {
        assertNull(MhdaUrn.segment("urn:mhda:nt:evm:ci:1:dp", "dp"))
    }
}
