package app.airnox.vault.ui.address

import app.airnox.vault.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a chain's address tree lists, and in what order ([addressItems]). Each case builds the state it reads, so
 * the tree is the only thing under test. */
class AddressTreeTest {

    private val evm = DeviceChains.ROSTER.first { it.ticker == "ETH" }
    private val btc = DeviceChains.ROSTER.first { it.hasChange }
    private val sol = DeviceChains.ROSTER.first { it.ticker == "SOL" }
    private val tree = WalletTree("W", "73c5da0a03d2d080", "73c5da0a", DeviceChains.ROSTER, emptyList())

    private fun entry(spec: ChainSpec, branch: AddressBranch, index: Int, hidden: Boolean = false, labelId: String? = null) =
        AddressEntry(
            urn = "urn:${spec.key}:${branch.charge}:$index", encoded = "enc$index", path = "p$index", index = index,
            pubkey = null, labelId = labelId, hidden = hidden, walletVersion = null, web3Used = false, cold = false,
        )

    private fun state(
        pages: Map<String, List<AddressEntry>> = emptyMap(),
        declined: Map<String, DerivedPage.Declined> = emptyMap(),
        generating: Set<String> = emptySet(),
        labels: Map<String, Label> = emptyMap(),
    ) = AddressState(tree = tree, unlocked = true, pages = pages, declined = declined, generating = generating, labels = labels)

    private fun key(spec: ChainSpec, branch: AddressBranch) = AddressState.pageKey(spec, branch)

    private fun kinds(items: List<AddressItem>) = items.map { it::class.simpleName }

    @Test
    fun `a family this device cannot derive is its reason alone`() {
        val pending = evm.copy(derivable = false)
        assertEquals(listOf(AddressItem.NotDerivable(pending)), addressItems(state(), pending, showHidden = false))
    }

    @Test
    fun `a page lists its caption, its rows, the control that derives another, then the footer`() {
        val rows = (0..1).map { entry(evm, AddressBranch.EXTERNAL, it, labelId = "lbl_$it") }
        val items = addressItems(
            state(
                pages = mapOf(key(evm, AddressBranch.EXTERNAL) to rows),
                labels = mapOf("lbl_0" to Label("lbl_0", "savings", "#123456")),
            ),
            evm,
            showHidden = false,
        )
        assertEquals(listOf("Caption", "Row", "Row", "AddMore", "Footer"), kinds(items))
        val first = items[1] as AddressItem.Row
        assertEquals("savings", first.labelName)
        assertEquals("#123456", first.labelColor)
        assertEquals("a label the registry lacks shows none", null, (items[2] as AddressItem.Row).labelName)
        assertFalse((items[3] as AddressItem.AddMore).generating)
    }

    @Test
    fun `only a family with a change branch lists one, and the control stays under the receiving branch`() {
        val items = addressItems(
            state(
                pages = mapOf(
                    key(btc, AddressBranch.EXTERNAL) to listOf(entry(btc, AddressBranch.EXTERNAL, 0)),
                    key(btc, AddressBranch.CHANGE) to listOf(entry(btc, AddressBranch.CHANGE, 0)),
                ),
            ),
            btc,
            showHidden = false,
        )
        assertEquals(listOf("Caption", "Row", "AddMore", "Caption", "Row", "Footer"), kinds(items))
        assertEquals(AddressBranch.CHANGE, (items[3] as AddressItem.Caption).branch)
        assertEquals(listOf("Caption", "Footer"), kinds(addressItems(state(), evm, showHidden = false)))
    }

    @Test
    fun `no page to extend offers no control, and a refusal stands beside its rows`() {
        val declined = DerivedPage.Declined(R.string.address_declined_no_account, "Solana")
        val empty = addressItems(state(declined = mapOf(key(sol, AddressBranch.EXTERNAL) to declined)), sol, showHidden = false)
        assertEquals(listOf("Caption", "Declined", "Footer"), kinds(empty))
        val kept = addressItems(
            state(
                pages = mapOf(key(sol, AddressBranch.EXTERNAL) to listOf(entry(sol, AddressBranch.EXTERNAL, 0))),
                declined = mapOf(key(sol, AddressBranch.EXTERNAL) to declined),
            ),
            sol,
            showHidden = false,
        )
        assertEquals(listOf("Caption", "Row", "Declined", "AddMore", "Footer"), kinds(kept))
        assertEquals(declined, (kept[2] as AddressItem.Declined).declined)
    }

    @Test
    fun `a branch whose every row is filtered out says so, naming accounts on SLIP-10`() {
        val hidden = listOf(entry(sol, AddressBranch.EXTERNAL, 0, hidden = true))
        val pages = mapOf(key(sol, AddressBranch.EXTERNAL) to hidden)
        val filtered = addressItems(state(pages = pages), sol, showHidden = false)
        assertEquals(listOf("Caption", "AllHidden", "Footer"), kinds(filtered))
        assertTrue((filtered[1] as AddressItem.AllHidden).accounts)
        val shown = addressItems(state(pages = pages), sol, showHidden = true)
        assertEquals(listOf("Caption", "Row", "AddMore", "Footer"), kinds(shown))
        val evmHidden = addressItems(
            state(pages = mapOf(key(evm, AddressBranch.EXTERNAL) to listOf(entry(evm, AddressBranch.EXTERNAL, 0, hidden = true)))),
            evm,
            showHidden = false,
        )
        assertFalse((evmHidden[1] as AddressItem.AllHidden).accounts)
    }

    @Test
    fun `the control is off while one derives`() {
        val items = addressItems(
            state(
                pages = mapOf(key(evm, AddressBranch.EXTERNAL) to listOf(entry(evm, AddressBranch.EXTERNAL, 0))),
                generating = setOf(key(evm, AddressBranch.EXTERNAL)),
            ),
            evm,
            showHidden = false,
        )
        assertTrue((items.single { it is AddressItem.AddMore } as AddressItem.AddMore).generating)
    }

    @Test
    fun `item ids are stable and distinct`() {
        val rows = (0..2).map { entry(btc, AddressBranch.EXTERNAL, it) }
        val items = addressItems(
            state(
                pages = mapOf(
                    key(btc, AddressBranch.EXTERNAL) to rows,
                    key(btc, AddressBranch.CHANGE) to listOf(entry(btc, AddressBranch.CHANGE, 0)),
                ),
            ),
            btc,
            showHidden = false,
        )
        assertEquals(items.size, items.map { it.id }.toSet().size)
        assertEquals("row|${rows[1].urn}", items[2].id)
    }
}
