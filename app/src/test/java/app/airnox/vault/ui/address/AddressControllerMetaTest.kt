package app.airnox.vault.ui.address

import app.airnox.vault.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the controller does with the METADATA store — the half of an address that is not re-derived from the seed.
 * A lock took all three, and the wallet came back showing a fixed page of five, unlabelled, with nothing hidden —
 * as though it had never been used. */
class AddressControllerMetaTest {

    private val spec = DeviceChains.ROSTER.first { it.derivable && it.hasChange }

    /** A service that derives the coordinates it is asked for, and records what the controller asked. Like the
     * real one, it refuses a page of more than the core's limit; it declines every page from [declinesFrom] on. */
    private class FakeService(private val chainKey: String, private val declinesFrom: Int = Int.MAX_VALUE) : AddressService {
        val asked = mutableListOf<Triple<AddressBranch, Int, Int>>() // branch, start, count
        override fun isUnlocked() = true
        override fun tree() = WalletTree("W", "wid00000", "wid00000", DeviceChains.ROSTER, emptyList())
        override suspend fun derive(
            spec: ChainSpec,
            branch: AddressBranch,
            account: Int,
            start: Int,
            count: Int,
        ): DerivedPage {
            asked += Triple(branch, start, count)
            require(count in 1..AddressService.MAX_DERIVE_BATCH_COUNT) { "count must be 1..100" }
            if (start >= declinesFrom) return DerivedPage.Declined(R.string.address_declined_no_account, "test")
            return DerivedPage.Addresses(
                (0 until count).map { k -> entryAt(chainKey, branch, start + k) },
            )
        }

        override suspend fun verify(spec: ChainSpec, branch: AddressBranch, account: Int, index: Int) =
            entryAt(chainKey, branch, index)
    }

    /** A store that remembers, so the controller's reads and writes can both be seen. */
    private class FakeMeta(
        var externalCount: Int = 0,
        private val changeCount: Int = 0,
        /** The chains whose recorded count the store cannot read. */
        private val unreadableKeys: Set<String> = emptySet(),
    ) : AddressMetaStore {
        val labelWrites = mutableListOf<Pair<String, String?>>()
        val seeded = mutableListOf<String>()
        val hiddenWrites = mutableListOf<Pair<String, Boolean>>()
        var registry: List<Label> = emptyList()

        override suspend fun recorded(chainKey: String, branch: AddressBranch): List<RecordedAddress> {
            val n = if (branch == AddressBranch.CHANGE) changeCount else externalCount
            return (0 until n).map { RecordedAddress(urnAt(chainKey, branch, it), "enc$it") }
        }

        override suspend fun countFor(chainKey: String): Int =
            externalCount.also { check(chainKey !in unreadableKeys) { "the document could not be read" } }
        override suspend fun seedIfEmpty(chainKey: String, receiving: Int, change: Int): Int {
            check(chainKey !in unreadableKeys) { "the document could not be read" }
            seeded += chainKey
            return externalCount
        }
        override suspend fun record(entries: List<RecordedAddress>) = Unit
        override suspend fun flagsFor(urns: List<String>): Map<String, AddressFlags> = emptyMap()
        override suspend fun labels(): List<Label> = registry
        override suspend fun setLabel(urn: String, name: String?, color: String?) {
            labelWrites += urn to name
        }

        override suspend fun setHidden(urn: String, hidden: Boolean) {
            hiddenWrites += urn to hidden
        }
    }

    private class FakeCatalog(private val svc: AddressService, private val store: AddressMetaStore) : WalletCatalog {
        override fun wallets() = listOf(WalletRef("wid00000", "W"))
        override fun service(walletId: String): AddressService = svc
        override fun meta(walletId: String): AddressMetaStore = store
    }

    private val scope = CoroutineScope(Dispatchers.Unconfined)

    private fun controller(svc: AddressService, meta: AddressMetaStore) =
        AddressController(FakeCatalog(svc, meta), scope, log = {}) { true }

    @Test
    fun `a first visit derives the seed page`() {
        val svc = FakeService(spec.key)
        val ctl = controller(svc, FakeMeta())
        ctl.openChain(spec)
        assertEquals(
            listOf(AddressBranch.EXTERNAL to 5, AddressBranch.CHANGE to 2),
            svc.asked.map { it.first to it.third },
        )
        assertEquals(listOf(0, 0), svc.asked.map { it.second })
        assertEquals("the count follows what was derived", 5, ctl.state.value.countFor(spec))
    }

    @Test
    fun `a wallet that generated more addresses gets them all back, not the seed page`() {
        // Eight recorded receiving addresses must read back as eight after a lock: five would look like a loss on the
        // screen whose whole job is to say which addresses exist.
        val svc = FakeService(spec.key)
        val ctl = controller(svc, FakeMeta(externalCount = 8, changeCount = 3))
        ctl.openChain(spec)
        assertEquals(
            listOf(AddressBranch.EXTERNAL to 8, AddressBranch.CHANGE to 3),
            svc.asked.map { it.first to it.third },
        )
        assertEquals(8, ctl.state.value.addressesFor(spec, AddressBranch.EXTERNAL, showHidden = true).size)
    }

    @Test
    fun `more recorded addresses than the core derives in one page come back whole, a page at a time`() {
        val svc = FakeService(spec.key)
        val ctl = controller(svc, FakeMeta(externalCount = 250, changeCount = 101))
        ctl.openChain(spec)
        assertEquals(
            listOf(
                Triple(AddressBranch.EXTERNAL, 0, 100),
                Triple(AddressBranch.EXTERNAL, 100, 100),
                Triple(AddressBranch.EXTERNAL, 200, 50),
                Triple(AddressBranch.CHANGE, 0, 100),
                Triple(AddressBranch.CHANGE, 100, 1),
            ),
            svc.asked,
        )
        assertEquals((0 until 250).toList(), ctl.state.value.addressesFor(spec, AddressBranch.EXTERNAL, showHidden = true).map { it.index })
        assertEquals((0 until 101).toList(), ctl.state.value.addressesFor(spec, AddressBranch.CHANGE, showHidden = true).map { it.index })
        assertEquals(250, ctl.state.value.countFor(spec))

        // The next receiving address is the first index past the recorded ones, never one of them.
        svc.asked.clear()
        ctl.generateNextReceiving(spec)
        assertEquals(listOf(Triple(AddressBranch.EXTERNAL, 250, 1)), svc.asked)
        assertEquals(251, ctl.state.value.addressesFor(spec, AddressBranch.EXTERNAL, showHidden = true).size)
    }

    @Test
    fun `a refusal of a later page keeps the addresses before it`() {
        val ctl = controller(FakeService(spec.key, declinesFrom = 100), FakeMeta(externalCount = 150))
        ctl.openChain(spec)
        assertEquals((0 until 100).toList(), ctl.state.value.addressesFor(spec, AddressBranch.EXTERNAL, showHidden = true).map { it.index })
        assertNull(ctl.state.value.declinedIn(spec, AddressBranch.EXTERNAL))
    }

    @Test
    fun `a refusal of the first page is the refusal`() {
        val ctl = controller(FakeService(spec.key, declinesFrom = 0), FakeMeta(externalCount = 150))
        ctl.openChain(spec)
        assertTrue(ctl.state.value.addressesFor(spec, AddressBranch.EXTERNAL, showHidden = true).isEmpty())
        assertEquals("test", ctl.state.value.declinedIn(spec, AddressBranch.EXTERNAL)?.subject)
    }

    @Test
    fun `a count the store cannot read is a failed count, not one still counting`() {
        val ctl = controller(FakeService(spec.key), FakeMeta(unreadableKeys = setOf(spec.key)))
        assertNull(ctl.state.value.countFor(spec))
        assertTrue(ctl.state.value.countFailed(spec))
    }

    @Test
    fun `a chain whose count cannot be read costs only its own row`() {
        val first = DeviceChains.ROSTER.first()
        val ctl = controller(FakeService(first.key), FakeMeta(externalCount = 3, unreadableKeys = setOf(first.key)))
        assertTrue(ctl.state.value.countFailed(first))
        DeviceChains.ROSTER.drop(1).forEach { later ->
            assertEquals("${later.key} after the failed ${first.key}", 3, ctl.state.value.countFor(later))
            assertFalse(ctl.state.value.countFailed(later))
        }
    }

    @Test
    fun `opening a chain whose count cannot be read keeps it uncounted, never 0`() {
        val ctl = controller(FakeService(spec.key), FakeMeta(unreadableKeys = setOf(spec.key)))
        ctl.openChain(spec)
        assertNull(ctl.state.value.countFor(spec))
        assertTrue(ctl.state.value.countFailed(spec))
    }

    @Test
    fun `a count that was read is not a failed one`() {
        val ctl = controller(FakeService(spec.key), FakeMeta(externalCount = 3))
        assertEquals(3, ctl.state.value.countFor(spec))
        assertFalse(ctl.state.value.countFailed(spec))
    }

    @Test
    fun `the next generated address takes the coordinate the store says is free`() {
        // The page on screen and the recorded set agree today, and the store is the half that survives a
        // lock — so it is the half that decides. A next index taken from the page would re-derive an
        // address the wallet already has the moment the two ever differ.
        val svc = FakeService(spec.key)
        val meta = FakeMeta(externalCount = 6)
        val ctl = controller(svc, meta)
        ctl.openChain(spec)
        svc.asked.clear()
        // The store moved and the page on screen did not — the state after any write this screen did not
        // make. The durable count is the one that decides, or the next address would land on a coordinate
        // the wallet already holds.
        meta.externalCount = 7
        ctl.generateNextReceiving(spec)
        assertEquals(listOf(Triple(AddressBranch.EXTERNAL, 7, 1)), svc.asked)
    }

    @Test
    fun `a label edit reaches the store, and clearing it sends a null`() {
        val svc = FakeService(spec.key)
        val meta = FakeMeta(externalCount = 2)
        val ctl = controller(svc, meta)
        ctl.openChain(spec)
        val entry = ctl.state.value.addressesFor(spec, AddressBranch.EXTERNAL, showHidden = true).first()

        ctl.setLabel(spec, AddressBranch.EXTERNAL, entry, "  Salary  ")
        // Trimmed on the way down, so the durable copy and the chip on screen say the same thing.
        assertEquals(listOf(entry.urn to "Salary"), meta.labelWrites)

        val labelled = ctl.state.value.addressesFor(spec, AddressBranch.EXTERNAL, showHidden = true).first()
        ctl.setLabel(spec, AddressBranch.EXTERNAL, labelled, "   ")
        assertEquals(entry.urn to null, meta.labelWrites.last())
    }

    @Test
    fun `hiding an address reaches the store`() {
        val svc = FakeService(spec.key)
        val meta = FakeMeta(externalCount = 2)
        val ctl = controller(svc, meta)
        ctl.openChain(spec)
        val entry = ctl.state.value.addressesFor(spec, AddressBranch.EXTERNAL, showHidden = true).first()

        ctl.setHidden(spec, AddressBranch.EXTERNAL, entry, true)
        assertEquals(listOf(entry.urn to true), meta.hiddenWrites)
        assertTrue(ctl.state.value.addressesFor(spec, AddressBranch.EXTERNAL, showHidden = true).first().hidden)
    }

    @Test
    fun `the label registry is read from the store, so a chip survives the process`() {
        val meta = FakeMeta(externalCount = 1).apply {
            registry = listOf(Label("lbl_x", "Savings", "#37C7B0"))
        }
        val ctl = controller(FakeService(spec.key), meta)
        assertEquals("Savings", ctl.state.value.labelName("lbl_x"))
        assertEquals("#37C7B0", ctl.state.value.labelColor("lbl_x"))
        assertNull(ctl.state.value.labelName("lbl_unknown"))
    }

    private companion object {
        fun urnAt(chainKey: String, branch: AddressBranch, index: Int): String =
            "urn:mhda:$chainKey:dt:bip44:dp:m/44'/60'/0'/${branch.charge}/$index:wi:wid00000"

        fun entryAt(chainKey: String, branch: AddressBranch, index: Int): AddressEntry = AddressEntry(
            urn = urnAt(chainKey, branch, index),
            encoded = "0x$index",
            path = "m/44'/60'/0'/${branch.charge}/$index",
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
