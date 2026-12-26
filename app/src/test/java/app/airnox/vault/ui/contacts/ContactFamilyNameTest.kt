package app.airnox.vault.ui.contacts

import app.airnox.vault.R
import app.airnox.vault.chain.Chain
import app.airnox.vault.chain.NetworkType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ContactFamilyNameTest {

    @Test
    fun everyNetworkOfTheAppHasItsOwnFamilyName() {
        val names = NetworkType.entries.map { contactFamilyName(Chain(it, "x").key()) }
        assertEquals("a name each, none shared", NetworkType.entries.size, names.filterNotNull().toSet().size)
        assertEquals(R.string.contacts_family_evm, contactFamilyName(Chain(NetworkType.EVM, "1").key()))
        assertEquals(R.string.contacts_family_bitcoin, contactFamilyName("nt:bitcoin:ci:bitcoin_testnet"))
        assertEquals(R.string.contacts_family_ton, contactFamilyName(Chain(NetworkType.TON, "mainnet").key()))
    }

    @Test
    fun aKeyOfNoNetworkHasNoName() {
        assertNull(contactFamilyName(""))
        assertNull(contactFamilyName("nt:cosmos:ci:hub"))
        assertNull(contactFamilyName("nt:evm:ci:"))
    }
}
