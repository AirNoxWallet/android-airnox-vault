package app.airnox.vault.wallet

import app.airnox.vault.crypto.HardwareEnvelopeLockedException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The wallet list as a flow: what the host's provisioning gate reads. It must move with every mutation, in step
 * with the snapshot list the composables read, or the gate and the screens disagree on whether the device holds a
 * wallet. */
class WalletStoreTest {

    private val ids = listOf("cccc0000cccc0001", "cccc0000cccc0002")

    @After
    fun cleanup() = ids.forEach { WalletStore.remove(it) }

    @Test
    fun `the flow follows every add, rename and remove`() {
        WalletStore.add(ids[0], "One", "BIP-39", ByteArray(0), imported = false)
        assertEquals(WalletStore.wallets.toList(), WalletStore.walletsState.value)
        WalletStore.add(ids[1], "Two", "BIP-39", ByteArray(0), imported = false)
        assertEquals(WalletStore.wallets.toList(), WalletStore.walletsState.value)
        WalletStore.rename(ids[0], "Renamed")
        assertEquals("Renamed", WalletStore.walletsState.value.first { it.id == ids[0] }.name)
        WalletStore.remove(ids[1])
        assertEquals(WalletStore.wallets.toList(), WalletStore.walletsState.value)
        assertEquals(listOf(ids[0]), WalletStore.walletsState.value.map { it.id }.filter { it in ids })
    }

    @Test
    fun `re-adding a wallet replaces it in the flow too`() {
        WalletStore.add(ids[0], "One", "BIP-39", ByteArray(0), imported = false)
        WalletStore.add(ids[0], "Again", "BIP-39", ByteArray(0), imported = false)
        assertEquals(listOf("Again"), WalletStore.walletsState.value.filter { it.id == ids[0] }.map { it.name })
    }

    @Test
    fun `a wallet added cold stays cold through a rename, and a mark changes it in place`() {
        WalletStore.add(ids[0], "One", "BIP-39", ByteArray(0), imported = false, cold = true)
        WalletStore.add(ids[1], "Two", "BIP-39", ByteArray(0), imported = false)
        assertEquals(listOf(true, false), WalletStore.walletsState.value.filter { it.id in ids }.map { it.cold })
        assertTrue(WalletStore.rename(ids[0], "Renamed"))
        assertEquals(true, WalletStore.wallets.first { it.id == ids[0] }.cold)
        assertTrue(WalletStore.setCold(ids[1], true))
        assertTrue(WalletStore.setCold(ids[0], false))
        assertEquals(listOf(ids[0] to false, ids[1] to true), WalletStore.walletsState.value.filter { it.id in ids }.map { it.id to it.cold })
        assertEquals(WalletStore.wallets.toList(), WalletStore.walletsState.value)
        assertFalse(WalletStore.setCold("cccc0000cccc0009", true))
    }

    @Test
    fun `only a seed sealed under the windowed key counts as held, a cold one too`() {
        val seeds = mutableMapOf<String, ByteArray>()
        WalletStore.attach(object : WalletVault {
            override fun entries(): List<VaultEntry> = emptyList()
            override fun add(id: String, name: String, seedModeLabel: String, sealedSeed: ByteArray, cold: Boolean) =
                VaultEntry(id, name, seedModeLabel, cold).also { seeds[id] = sealedSeed }
            override fun setCold(id: String, cold: Boolean): VaultEntry? = null
            override fun rename(id: String, name: String): VaultEntry? = null
            override fun remove(id: String) { seeds.remove(id) }
            override fun sealedSeed(id: String): ByteArray? = seeds[id]
        })
        try {
            assertFalse(WalletStore.holdsWindowedSeal())
            WalletStore.add(ids[0], "Old", "BIP-39", byteArrayOf(2) + ByteArray(40), imported = false)
            assertFalse(WalletStore.holdsWindowedSeal())
            WalletStore.add(ids[1], "Cold", "BIP-39", byteArrayOf(3) + ByteArray(40), imported = false, cold = true)
            assertTrue(WalletStore.holdsWindowedSeal())
        } finally {
            ids.forEach { WalletStore.remove(it) }
            WalletStore.detachForTest()
        }
    }

    @Test
    fun `a record key the keystore cannot give refuses a rename and a mark, and the list keeps the wallet as it was`() {
        WalletStore.attach(object : WalletVault {
            override fun entries(): List<VaultEntry> = emptyList()
            override fun add(id: String, name: String, seedModeLabel: String, sealedSeed: ByteArray, cold: Boolean) =
                VaultEntry(id, name, seedModeLabel, cold)
            override fun setCold(id: String, cold: Boolean): VaultEntry? = throw HardwareEnvelopeLockedException("locked")
            override fun rename(id: String, name: String): VaultEntry? = throw HardwareEnvelopeLockedException("locked")
            override fun remove(id: String) = Unit
            override fun sealedSeed(id: String): ByteArray? = null
        })
        try {
            WalletStore.add(ids[0], "Kept", "BIP-39", byteArrayOf(3) + ByteArray(40), imported = false)
            assertFalse(WalletStore.rename(ids[0], "New"))
            assertFalse(WalletStore.setCold(ids[0], true))
            val held = WalletStore.wallets.single { it.id == ids[0] }
            assertEquals("Kept", held.name)
            assertFalse(held.cold)
        } finally {
            ids.forEach { WalletStore.remove(it) }
            WalletStore.detachForTest()
        }
    }
}
