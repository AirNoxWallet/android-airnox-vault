package app.airnox.vault.ui.address

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the address screen is rendered from: [AddressController.state], the active wallet's projection, published
 * after every change, and the decisions the composable made in its own state (the QR symbol's toggle). */
class AddressControllerStateTest {

    private val evm = DeviceChains.ROSTER.first { it.ticker == "ETH" }
    private val btc = DeviceChains.ROSTER.first { it.hasChange }

    /** A wallet's derivation: [open] says whether its seed is loaded; [hold] holds every derive until completed. */
    private class Service(val id: String, var open: Boolean = true, var hold: CompletableDeferred<Unit>? = null) : AddressService {
        override fun isUnlocked() = open
        override fun tree() = WalletTree("tree-$id", id, id.take(8), DeviceChains.ROSTER, emptyList())
        override suspend fun derive(spec: ChainSpec, branch: AddressBranch, account: Int, start: Int, count: Int): DerivedPage {
            hold?.await()
            return DerivedPage.Addresses((start until start + count).map { entry(spec, branch, it) })
        }

        override suspend fun verify(spec: ChainSpec, branch: AddressBranch, account: Int, index: Int) = entry(spec, branch, index)
    }

    /** A wallet's metadata: every chain counts [count]; [seeded] lists the chains a read seeded. */
    private class Meta(private val count: Int = 0) : AddressMetaStore {
        val seeded = mutableListOf<String>()
        override suspend fun recorded(chainKey: String, branch: AddressBranch) = emptyList<RecordedAddress>()
        override suspend fun countFor(chainKey: String) = count
        override suspend fun seedIfEmpty(chainKey: String, receiving: Int, change: Int): Int {
            seeded += chainKey
            return count
        }
        override suspend fun record(entries: List<RecordedAddress>) = Unit
        override suspend fun flagsFor(urns: List<String>) = emptyMap<String, AddressFlags>()
        override suspend fun labels() = emptyList<Label>()
        override suspend fun setLabel(urn: String, name: String?, color: String?) = Unit
        override suspend fun setHidden(urn: String, hidden: Boolean) = Unit
    }

    private class Catalog(vararg ids: String) : WalletCatalog {
        val names = ids.associateWith { "name-$it" }.toMutableMap()
        val services = ids.associateWith { Service(it) }
        val metas = ids.associateWith { Meta(count = 3) }
        override fun wallets() = names.map { (id, name) -> WalletRef(id, name) }
        override fun service(walletId: String): AddressService = services.getValue(walletId)
        override fun meta(walletId: String): AddressMetaStore = metas.getValue(walletId)
    }

    private val scope = CoroutineScope(Dispatchers.Unconfined)

    @Test
    fun `the state opens on the named wallet and reads no other wallet's store`() {
        val catalog = Catalog("aaaaaaaa00000000", "bbbbbbbb00000000")
        val ctl = AddressController(catalog, scope, walletId = "bbbbbbbb00000000") { true }
        assertEquals("bbbbbbbb00000000", ctl.activeWalletId)
        assertEquals("name-bbbbbbbb00000000", ctl.state.value.walletName)
        assertEquals("the counts are the named wallet's", 3, ctl.state.value.countFor(evm))
        assertTrue("the first wallet's store was never seeded", catalog.metas.getValue("aaaaaaaa00000000").seeded.isEmpty())
    }

    @Test
    fun `a wallet the device does not hold opens the first one`() {
        val ctl = AddressController(Catalog("aaaaaaaa00000000"), scope, walletId = "ffffffff00000000") { true }
        assertEquals("aaaaaaaa00000000", ctl.activeWalletId)
    }

    @Test
    fun `every step is published, and back publishes the step it returns to`() {
        val ctl = AddressController(Catalog("aaaaaaaa00000000"), scope) { true }
        assertEquals(AddressStep.Chains, ctl.state.value.step)
        ctl.openChain(evm)
        assertEquals(AddressStep.Addresses(evm), ctl.state.value.step)
        val first = ctl.state.value.addressesFor(evm, AddressBranch.EXTERNAL, showHidden = false).first()
        ctl.openDetail(evm, AddressBranch.EXTERNAL, first)
        assertEquals(AddressStep.Detail(evm, AddressBranch.EXTERNAL, first), ctl.state.value.step)
        ctl.verify(evm, AddressBranch.EXTERNAL, first)
        assertTrue(ctl.state.value.step is AddressStep.Verify)
        ctl.back()
        ctl.back()
        assertEquals(AddressStep.Addresses(evm), ctl.state.value.step)
        ctl.openMasterKey()
        assertEquals(AddressStep.MasterKey, ctl.state.value.step)
    }

    @Test
    fun `a derive in flight is published, and its page and count when it lands`() {
        val catalog = Catalog("aaaaaaaa00000000")
        val held = CompletableDeferred<Unit>()
        catalog.services.getValue("aaaaaaaa00000000").hold = held
        val ctl = AddressController(catalog, scope) { true }
        ctl.openChain(evm)
        assertTrue("deriving", ctl.state.value.isGenerating(evm))
        assertTrue(ctl.state.value.addressesFor(evm, AddressBranch.EXTERNAL, showHidden = true).isEmpty())
        held.complete(Unit)
        assertFalse(ctl.state.value.isGenerating(evm))
        assertEquals(3, ctl.state.value.addressesFor(evm, AddressBranch.EXTERNAL, showHidden = true).size)
        assertEquals(3, ctl.state.value.countFor(evm))
    }

    @Test
    fun `an unlock is published while it runs and the open seed after it`() {
        val catalog = Catalog("aaaaaaaa00000000")
        val service = catalog.services.getValue("aaaaaaaa00000000")
        service.open = false
        val answer = CompletableDeferred<Boolean>()
        val ctl = AddressController(catalog, scope) { answer.await().also { service.open = it } }
        assertFalse(ctl.state.value.unlocked)
        ctl.requestUnlockActive()
        assertTrue("unlocking", ctl.state.value.unlocking)
        answer.complete(true)
        assertFalse(ctl.state.value.unlocking)
        assertTrue(ctl.state.value.unlocked)
    }

    @Test
    fun `a change signal republishes the wallet's name and its seed`() {
        val catalog = Catalog("aaaaaaaa00000000")
        val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val ctl = AddressController(catalog, scope, changes = changes) { true }
        catalog.names["aaaaaaaa00000000"] = "renamed"
        catalog.services.getValue("aaaaaaaa00000000").open = false
        changes.tryEmit(Unit)
        assertEquals("renamed", ctl.state.value.walletName)
        assertFalse(ctl.state.value.unlocked)
    }

    @Test
    fun `the QR symbol toggles, stays through a label edit, and goes with any step change`() {
        val ctl = AddressController(Catalog("aaaaaaaa00000000"), scope) { true }
        ctl.openChain(btc)
        val entry = ctl.state.value.addressesFor(btc, AddressBranch.EXTERNAL, showHidden = true).first()
        ctl.openDetail(btc, AddressBranch.EXTERNAL, entry)
        assertFalse(ctl.state.value.qrShown)
        ctl.toggleQr()
        assertTrue(ctl.state.value.qrShown)
        ctl.setLabel(btc, AddressBranch.EXTERNAL, entry, "savings")
        assertTrue("the same detail, its entry relabelled", ctl.state.value.qrShown)
        assertEquals("savings", ctl.state.value.labelName((ctl.state.value.step as AddressStep.Detail).entry.labelId))
        ctl.toggleQr()
        assertFalse(ctl.state.value.qrShown)
        ctl.toggleQr()
        ctl.back()
        assertFalse("back put it away", ctl.state.value.qrShown)
        ctl.openDetail(btc, AddressBranch.EXTERNAL, entry)
        assertFalse("a detail opens without it", ctl.state.value.qrShown)
        ctl.toggleQr()
        ctl.hideQr()
        assertFalse(ctl.state.value.qrShown)
        ctl.toggleQr()
        ctl.verify(btc, AddressBranch.EXTERNAL, entry)
        assertFalse("verify put it away", ctl.state.value.qrShown)
    }

    @Test
    fun `a hidden address is published, and the filter is offered then`() {
        val ctl = AddressController(Catalog("aaaaaaaa00000000"), scope) { true }
        ctl.openChain(evm)
        assertFalse(ctl.state.value.hasHidden)
        val entry = ctl.state.value.addressesFor(evm, AddressBranch.EXTERNAL, showHidden = true).first()
        ctl.setHidden(evm, AddressBranch.EXTERNAL, entry, true)
        assertTrue(ctl.state.value.hasHidden)
        assertEquals(2, ctl.state.value.addressesFor(evm, AddressBranch.EXTERNAL, showHidden = false).size)
        assertNull(ctl.state.value.declinedIn(evm, AddressBranch.EXTERNAL))
    }

    private companion object {
        fun entry(spec: ChainSpec, branch: AddressBranch, index: Int) = AddressEntry(
            urn = "urn:${spec.key}:${branch.charge}:$index",
            encoded = "enc-${spec.key}-${branch.charge}-$index",
            path = "${spec.pathPrefix}/0'/${branch.charge}/$index",
            index = index,
            pubkey = null,
            labelId = null,
            hidden = false,
            walletVersion = null,
            web3Used = false,
            cold = false,
        )
    }
}
