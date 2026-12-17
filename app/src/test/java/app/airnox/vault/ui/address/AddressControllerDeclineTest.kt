package app.airnox.vault.ui.address

import app.airnox.vault.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the tree does with the device's typed refusal. A refusal is an ANSWER — the core declines coordinates no
 * family defines, and families whose address needs an input this operation does not carry — so the screen owes the
 * user the reason rather than an empty branch that reads as a failure to derive. */
class AddressControllerDeclineTest {

    /** A service that answers each derive from a script, so a page and a refusal can follow one another. */
    private class ScriptedService(private val answers: MutableList<DerivedPage>) : AddressService {
        var derives = 0
            private set

        override fun isUnlocked() = true
        override fun tree() = WalletTree("W", "wid00000", "wid00000", DeviceChains.ROSTER, emptyList())
        override suspend fun derive(
            spec: ChainSpec,
            branch: AddressBranch,
            account: Int,
            start: Int,
            count: Int,
        ): DerivedPage {
            derives++
            return if (answers.size > 1) answers.removeAt(0) else answers.first()
        }

        override suspend fun verify(spec: ChainSpec, branch: AddressBranch, account: Int, index: Int): AddressEntry =
            error("verify unused in this test")

    }

    private class FakeCatalog(private val svc: AddressService) : WalletCatalog {
        override fun wallets() = listOf(WalletRef("wid00000", "W"))
        override fun service(walletId: String): AddressService = svc
    }

    private fun entry(index: Int) = AddressEntry(
        urn = "urn:mhda:nt:solana:ci:mainnet:dt:slip10:dp:m/44'/501'/$index'/0':wi:wid00000",
        encoded = "So1$index",
        path = "m/44'/501'/$index'/0'",
        index = index,
        pubkey = "pub$index",
        labelId = null,
        hidden = false,
        walletVersion = null,
        web3Used = false,
        cold = false,
    )

    private fun controller(vararg answers: DerivedPage): Pair<AddressController, ScriptedService> {
        val svc = ScriptedService(answers.toMutableList())
        // Unconfined so the derive launched by openChain has already settled when the call returns.
        return AddressController(FakeCatalog(svc), CoroutineScope(Dispatchers.Unconfined)) { true } to svc
    }

    private fun sol() = DeviceChains.ROSTER.first { it.ticker == "SOL" }
    private fun eth() = DeviceChains.ROSTER.first { it.ticker == "ETH" }

    // The refusal is a resource plus its subject, not a sentence: what these tests hold the controller to is WHICH
    // refusal reaches the screen, about WHICH chain.
    private fun declined(reason: Int, subject: String = "Solana") = DerivedPage.Declined(reason, subject)

    @Test
    fun aRefusalReachesTheScreenAsItsReason() {
        val (ctl, _) = controller(declined(R.string.address_declined_no_change))
        ctl.openChain(sol())
        assertEquals(declined(R.string.address_declined_no_change), ctl.state.value.declinedIn(sol(), AddressBranch.EXTERNAL))
        // And no page stands beside it: addresses under an explanation of why there are none is worse than
        // either alone.
        assertTrue(ctl.state.value.addressesFor(sol(), AddressBranch.EXTERNAL, showHidden = true).isEmpty())
    }

    @Test
    fun aPageSaysNothingAboutRefusals() {
        val (ctl, _) = controller(DerivedPage.Addresses(listOf(entry(0), entry(1))))
        ctl.openChain(sol())
        assertNull(ctl.state.value.declinedIn(sol(), AddressBranch.EXTERNAL))
        assertEquals(2, ctl.state.value.addressesFor(sol(), AddressBranch.EXTERNAL, showHidden = true).size)
    }

    @Test
    fun aPageThatArrivesLaterClearsTheStandingRefusal() {
        // The two writers must agree. The refusal is filed by the expand; a later successful append must
        // take it away, or the reason card outlives the condition it describes.
        val (ctl, _) = controller(
            DerivedPage.Addresses(listOf(entry(0))),
            declined(R.string.address_declined_no_account),
            DerivedPage.Addresses(listOf(entry(1))),
        )
        ctl.openChain(sol())
        ctl.generateNextReceiving(sol())
        assertEquals(
            declined(R.string.address_declined_no_account),
            ctl.state.value.declinedIn(sol(), AddressBranch.EXTERNAL),
        )
        ctl.generateNextReceiving(sol())
        assertNull(ctl.state.value.declinedIn(sol(), AddressBranch.EXTERNAL))
        assertEquals(2, ctl.state.value.addressesFor(sol(), AddressBranch.EXTERNAL, showHidden = true).size)
    }

    @Test
    fun aChainThatDerivesAfterARefusalStopsExplainingItself() {
        // The reachable clearing path, and the one a page-only view of `record` misses: a refused open leaves NO
        // page, so leaving the chain and coming back derives again — and when that succeeds, the reason filed by the
        // first attempt has to go with it, or the screen explains an absence it is contradicting three rows below.
        val (ctl, svc) = controller(
            declined(R.string.address_declined_other),
            DerivedPage.Addresses(listOf(entry(0))),
        )
        ctl.openChain(sol())
        assertEquals(declined(R.string.address_declined_other), ctl.state.value.declinedIn(sol(), AddressBranch.EXTERNAL))
        ctl.back() // out to the chains list
        ctl.openChain(sol()) // in again — no page was kept, so this really re-derives
        assertEquals(2, svc.derives)
        assertNull(ctl.state.value.declinedIn(sol(), AddressBranch.EXTERNAL))
        assertEquals(1, ctl.state.value.addressesFor(sol(), AddressBranch.EXTERNAL, showHidden = true).size)
    }

    @Test
    fun aRefusedOpenLeavesNothingForTheAddButtonToExtend() {
        // The refusal removes the page, so "+ Account" has nothing to append to and must not run — the
        // screen hides it for the same reason.
        val (ctl, svc) = controller(declined(R.string.address_declined_other))
        ctl.openChain(sol())
        val after = svc.derives
        ctl.generateNextReceiving(sol())
        assertEquals(after, svc.derives)
    }

    @Test
    fun aNonDerivableChainIsNeverAskedAtAll() {
        // A pending family's own screen renders its reason without a round trip, so no refusal is filed. No family
        // of the roster is pending now, so TON stands in for the next one that is.
        val pending = DeviceChains.ROSTER.first { it.ticker == "TON" }.copy(derivable = false)
        val (ctl, svc) = controller(DerivedPage.Addresses(emptyList()))
        ctl.openChain(pending)
        assertEquals(0, svc.derives)
        assertNull(ctl.state.value.declinedIn(pending, AddressBranch.EXTERNAL))
    }

    @Test
    fun tonIsAskedForItsAccountsLikeItsSlip10Siblings() {
        val (ctl, svc) = controller(DerivedPage.Addresses(listOf(entry(0))))
        ctl.openChain(DeviceChains.ROSTER.first { it.ticker == "TON" })
        assertEquals("external only: TON declares no change branch", 1, svc.derives)
    }

    @Test
    fun aChangeBranchIsOnlyAskedForWhereTheFamilyHasOne() {
        // SOL/SUI declare no change branch, so the controller must not spend a refusal discovering it.
        val (ctl, svc) = controller(DerivedPage.Addresses(listOf(entry(0))))
        ctl.openChain(sol())
        assertEquals(1, svc.derives) // external only
        assertNull(ctl.state.value.declinedIn(sol(), AddressBranch.CHANGE))

        val (ethCtl, ethSvc) = controller(DerivedPage.Addresses(listOf(entry(0))))
        ethCtl.openChain(eth())
        assertEquals(1, ethSvc.derives) // EVM has no change branch either
    }
}
