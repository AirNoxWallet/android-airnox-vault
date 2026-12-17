package app.airnox.vault.ui.address

import org.junit.Assert.assertEquals
import org.junit.Test

/** The display paths a chain's captions place whole: the account level a key would be quoted at, and each branch's
 * level under the first account. */
class ChainSpecPathTest {

    private val evm = DeviceChains.ROSTER.first { it.ticker == "ETH" }
    private val btc = DeviceChains.ROSTER.first { it.hasChange }

    @Test
    fun `the account path is the prefix's first hardened account`() {
        assertEquals("m/44'/60'/0'", evm.accountPath)
        assertEquals("${btc.pathPrefix}/0'", btc.accountPath)
    }

    @Test
    fun `a branch path ends in the branch's charge under the first account`() {
        assertEquals("m/44'/60'/0'/0", evm.branchPath(AddressBranch.EXTERNAL))
        assertEquals("${btc.pathPrefix}/0'/0", btc.branchPath(AddressBranch.EXTERNAL))
        assertEquals("${btc.pathPrefix}/0'/1", btc.branchPath(AddressBranch.CHANGE))
    }
}
