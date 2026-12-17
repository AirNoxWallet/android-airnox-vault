package app.airnox.vault.ui.address

import app.airnox.vault.R
import app.airnox.vault.chain.DerivationType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure-logic tests for [SessionAddressService] over fake seams — no native session / `.so` needed. */
class SessionAddressServiceTest {
    private val walletId = "0123456789abcdef0123456789abcdef" // a 32-hex wi:

    /** Records the URNs it was asked to derive and returns deterministic placeholders. */
    private class FakeDeriver(val open: Boolean = true) : AddressDeriver {
        val asked = mutableListOf<List<String>>()
        /** WHICH urn each pubkey was asked for — the binding a row's key has to its own coordinate. */
        val pubkeyUrns = mutableListOf<String>()
        val threads = mutableSetOf<String>()
        override fun isOpen(walletId: String) = open
        override fun deriveAddresses(walletId: String, urns: List<String>): List<String> {
            asked += urns
            threads += Thread.currentThread().name
            return List(urns.size) { i -> "enc$i" }
        }
        // Answers with the urn ITSELF, so a caller that passed the wrong one is visible in the entry.
        override fun derivePubkey(walletId: String, urn: String): String {
            pubkeyUrns += urn
            return "pub-of:$urn"
        }
    }

    /** One recorded ask of the coordinate seam. */
    private data class Ask(val chainKey: String, val account: Int, val change: Boolean, val start: Int, val count: Int)

    /** The core's answer, faked: [urnsFor] returns null to DECLINE, as the core does for a coordinate no family
     * defines. */
    private class FakeCoordinates(
        private val urnsFor: (Ask) -> List<String>?,
    ) : AddressCoordinates {
        val asks = mutableListOf<Ask>()
        override fun batchUrns(
            walletId: String,
            chainKey: String,
            account: Int,
            change: Boolean,
            start: Int,
            count: Int,
        ): List<String>? {
            val ask = Ask(chainKey, account, change, start, count)
            asks += ask
            return urnsFor(ask)
        }
    }

    private fun btc() = DeviceChains.ROSTER.first { it.ticker == "BTC" }
    private fun eth() = DeviceChains.ROSTER.first { it.ticker == "ETH" }
    private fun sol() = DeviceChains.ROSTER.first { it.ticker == "SOL" }
    private fun sui() = DeviceChains.ROSTER.first { it.ticker == "SUI" }
    private fun ton() = DeviceChains.ROSTER.first { it.ticker == "TON" }

    /** The shape the core really returns for the BIP families, per family: bitcoin is bip84 on coin 0 and evm is
     * bip44 on coin 60, and a fake that answered bip44/60 for both would let a real path mix-up through while
     * looking like it pinned one. */
    private fun bipUrns(ask: Ask): List<String> {
        val spec = DeviceChains.ROSTER.first { it.key == ask.chainKey }
        val charge = if (ask.change) 1 else 0
        return (0 until ask.count).map { k ->
            "urn:mhda:${ask.chainKey}:dt:${spec.derivationType.token}:dp:" +
                "${spec.pathPrefix}/${ask.account}'/$charge/${ask.start + k}:wi:$walletId"
        }
    }

    /** The shape the core really returns for Solana: Phantom's all-hardened template, account'-indexed. */
    private fun solUrns(ask: Ask): List<String> = (0 until ask.count).map { k ->
        "urn:mhda:${ask.chainKey}:dt:slip10:dp:m/44'/501'/${ask.start + k}'/0':wi:$walletId"
    }

    private fun service(
        deriver: FakeDeriver = FakeDeriver(),
        coordinates: FakeCoordinates = FakeCoordinates { ask -> bipUrns(ask) },
    ) = SessionAddressService(walletId, "Main", deriver, coordinates)

    // ---- The roster ---------------------------------------------------------------------------------

    @Test
    fun `every family of the roster is derivable, TON included`() {
        // The partition, not samples of it: anything flipping is a claim about what the device will derive,
        // and this file is where that claim is made.
        assertEquals(emptyList<String>(), DeviceChains.ROSTER.filterNot { it.derivable }.map { it.ticker })
        assertEquals(
            listOf("BTC", "ETH", "TRX", "SOL", "SUI", "TON"),
            DeviceChains.ROSTER.filter { it.derivable }.map { it.ticker },
        )
    }

    @Test
    fun `TON is SLIP-10 like its siblings and walks accounts`() {
        // The core derives TON on m/44'/607'/A'/0'/0', "exactly like Solana / Sui"; its address also depends
        // on the wallet contract, which a row names (V3R2 here, the device's own list).
        assertEquals(DerivationType.SLIP10, ton().derivationType)
        assertTrue(ton().derivable)
        assertEquals(Coordinate.ACCOUNT, ton().coordinate)
    }

    @Test
    fun `a TON row names the contract its address is encoded under, and no other row does`() = runBlocking {
        val tonUrns = { ask: Ask ->
            (0 until ask.count).map { k ->
                "urn:mhda:${ask.chainKey}:dt:slip10:dp:m/44'/607'/${ask.start + k}'/0'/0':wi:$walletId"
            }
        }
        val ton = service(coordinates = FakeCoordinates(tonUrns)).derive(ton(), AddressBranch.EXTERNAL, 0, 0, 2)
        assertEquals(listOf("v3r2", "v3r2"), (ton as DerivedPage.Addresses).entries.map { it.walletVersion })
        val sol = service(coordinates = FakeCoordinates { ask -> solUrns(ask) })
            .derive(sol(), AddressBranch.EXTERNAL, 0, 0, 1)
        assertNull((sol as DerivedPage.Addresses).entries.single().walletVersion)
    }

    @Test
    fun `solana exports its pubkey, because ed25519 signatures carry no recovery`() {
        // Without it the desktop refuses every device-signed Solana transaction at its watch-only verify.
        assertTrue(sol().hasPubkey)
        assertTrue(sui().hasPubkey)
        assertFalse(eth().hasPubkey)
        assertFalse(DeviceChains.ROSTER.first { it.ticker == "TRX" }.hasPubkey)
    }

    @Test
    fun `a SLIP-10 page enumerates accounts and a BIP page addresses`() {
        assertEquals(Coordinate.ACCOUNT, sol().coordinate)
        assertEquals(Coordinate.ACCOUNT, sui().coordinate)
        assertEquals(Coordinate.ADDRESS_INDEX, eth().coordinate)
        assertEquals(Coordinate.ADDRESS_INDEX, btc().coordinate)
    }

    // ---- Asking, rather than building ---------------------------------------------------------------

    @Test
    fun `derive asks the core for the coordinates and derives exactly what it is handed`() = runBlocking {
        val deriver = FakeDeriver()
        val coords = FakeCoordinates { ask -> bipUrns(ask) }
        val page = service(deriver, coords).derive(eth(), AddressBranch.EXTERNAL, 0, 0, 3)

        assertEquals(listOf(Ask("nt:evm:ci:1", 0, false, 0, 3)), coords.asks)
        assertEquals(1, deriver.asked.size) // ONE batch call, not N
        assertEquals(bipUrns(coords.asks.first()), deriver.asked.first())
        val entries = (page as DerivedPage.Addresses).entries
        assertEquals(3, entries.size)
        assertEquals("enc2", entries[2].encoded)
    }

    @Test
    fun `the change branch reaches the core as the change flag`() = runBlocking {
        val coords = FakeCoordinates { ask -> bipUrns(ask) }
        service(coordinates = coords).derive(btc(), AddressBranch.CHANGE, 1, 4, 2)
        assertEquals(listOf(Ask("nt:bitcoin:ci:bitcoin", 1, true, 4, 2)), coords.asks)
    }

    @Test
    fun `the path shown is the one the core returned, all-hardened included`() = runBlocking {
        val coords = FakeCoordinates { ask -> solUrns(ask) }
        val page = service(coordinates = coords).derive(sol(), AddressBranch.EXTERNAL, 0, 0, 2)
        val entries = (page as DerivedPage.Addresses).entries
        // Not "m/44'/501'/0'/0/0", which is what a five-field BIP builder would have produced.
        assertEquals("m/44'/501'/0'/0'", entries[0].path)
        assertEquals("m/44'/501'/1'/0'", entries[1].path)
    }

    @Test
    fun `the coordinate is the one asked for, not the tail of the path`() = runBlocking {
        // A SLIP-10 path ENDS in a fixed hardened segment, so a tail parse reads 0 for every account —
        // which would send VERIFY_ADDR to the first account whatever row the user tapped.
        val coords = FakeCoordinates { ask -> solUrns(ask) }
        val page = service(coordinates = coords).derive(sol(), AddressBranch.EXTERNAL, 0, 2, 2)
        val entries = (page as DerivedPage.Addresses).entries
        assertEquals(2, entries[0].index)
        assertEquals(3, entries[1].index)
    }

    @Test
    fun `derive exports a pubkey exactly for the pubkey-scope chains`() = runBlocking {
        val withKey = DeviceChains.ROSTER.filter { it.hasPubkey }.map { it.ticker }.toSet()
        assertEquals(setOf("BTC", "SOL", "SUI", "TON"), withKey)
        val deriver = FakeDeriver()
        val svc = SessionAddressService(walletId, "Main", deriver, FakeCoordinates { ask -> bipUrns(ask) })
        assertNull((svc.derive(eth(), AddressBranch.EXTERNAL, 0, 0, 1) as DerivedPage.Addresses).entries[0].pubkey)
        assertTrue(deriver.pubkeyUrns.isEmpty()) // a non-scope chain asks for no key at all
        assertTrue((svc.derive(btc(), AddressBranch.EXTERNAL, 0, 0, 1) as DerivedPage.Addresses).entries[0].pubkey != null)
    }

    @Test
    fun `every row's pubkey is derived from that row's own urn`() = runBlocking {
        // THE ed25519 TRAP. A signature carries no recovery, so the desktop verifies against the pubkey the device
        // shipped beside the address — and on Solana the address IS the base58 of that pubkey.
        val deriver = FakeDeriver()
        val coords = FakeCoordinates { ask -> solUrns(ask) }
        val entries = (SessionAddressService(walletId, "Main", deriver, coords)
            .derive(sol(), AddressBranch.EXTERNAL, 0, 0, 3) as DerivedPage.Addresses).entries

        assertEquals(entries.map { it.urn }, deriver.pubkeyUrns)
        entries.forEach { e -> assertEquals("pub-of:${e.urn}", e.pubkey) }
        // And the urns themselves are three DISTINCT accounts, so the assertion above has something to bite on.
        assertEquals(3, entries.map { it.urn }.toSet().size)
    }

    @Test
    fun `derivation runs off the caller's thread`() = runBlocking {
        // Stated in AddressService's KDoc as a requirement: the real JNI derive is slow, so a service that
        // ran it on the caller's dispatcher would block whatever thread the screen called it from.
        val deriver = FakeDeriver()
        service(deriver).derive(eth(), AddressBranch.EXTERNAL, 0, 0, 1)
        assertEquals(1, deriver.threads.size)
        assertTrue(deriver.threads.first(), deriver.threads.first() != Thread.currentThread().name)
    }

    @Test
    fun `derive leaves device-state flags at neutral defaults until the meta store lands`() = runBlocking {
        val e = (service().derive(btc(), AddressBranch.EXTERNAL, 0, 0, 1) as DerivedPage.Addresses).entries[0]
        assertNull(e.labelId)
        assertFalse(e.hidden)
        assertFalse(e.web3Used)
        assertFalse(e.cold)
        assertNull(e.walletVersion)
    }

    // ---- Refusals -----------------------------------------------------------------------------------

    @Test
    fun `a coordinate the device declines is an answer, and costs no key work`() = runBlocking {
        val deriver = FakeDeriver()
        val page = service(deriver, FakeCoordinates { null })
            .derive(sol(), AddressBranch.CHANGE, 0, 0, 1)
        val declined = page as DerivedPage.Declined
        // WHICH refusal, about WHICH chain.
        assertEquals(R.string.address_declined_no_change, declined.reason)
        assertEquals("Solana", declined.subject)
        assertTrue("no derive may run on a refusal", deriver.asked.isEmpty())
    }

    @Test
    fun `a non-derivable family says so in its own words`() = runBlocking {
        // No family of the roster is pending now; the rule still stands for the next one that is.
        val pending = ton().copy(derivable = false)
        val page = service(coordinates = FakeCoordinates { null }).derive(pending, AddressBranch.EXTERNAL, 0, 0, 1)
        val declined = page as DerivedPage.Declined
        assertEquals(R.string.address_declined_not_derivable, declined.reason)
        assertEquals("TON", declined.subject)
    }

    @Test
    fun `a BIP path survives the urn round trip too`() = runBlocking {
        val page = service().derive(btc(), AddressBranch.CHANGE, 1, 4, 1)
        val e = (page as DerivedPage.Addresses).entries[0]
        assertEquals("m/84'/0'/1'/1/4", e.path)
        assertEquals(4, e.index)
    }

    @Test
    fun `a refusal with no rule to name still says something`() = runBlocking {
        // The ONLY arm a running app can reach: the UI never asks for a change branch or a second account
        // under SLIP-10 (the roster and the controller both forbid it), so what a user could actually meet
        // is the core declining a derivable chain at an ordinary coordinate.
        val page = service(coordinates = FakeCoordinates { null }).derive(eth(), AddressBranch.EXTERNAL, 0, 0, 1)
        val declined = page as DerivedPage.Declined
        assertEquals(R.string.address_declined_other, declined.reason)
        assertEquals("Ethereum", declined.subject)
    }

    @Test
    fun `a second account level under SLIP-10 is refused by name`() = runBlocking {
        val page = service(coordinates = FakeCoordinates { null }).derive(sui(), AddressBranch.EXTERNAL, 1, 0, 1)
        val declined = page as DerivedPage.Declined
        assertEquals(R.string.address_declined_no_account, declined.reason)
        assertEquals("Sui", declined.subject)
    }

    @Test
    fun `derive still refuses a batch over the max before it asks anything`() = runBlocking {
        val coords = FakeCoordinates { ask -> bipUrns(ask) }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                service(coordinates = coords)
                    .derive(eth(), AddressBranch.EXTERNAL, 0, 0, AddressService.MAX_DERIVE_BATCH_COUNT + 1)
            }
        }
        assertTrue(coords.asks.isEmpty())
    }

    // ---- Verify -------------------------------------------------------------------------------------

    @Test
    fun `verify re-derives the single leaf at the coordinate`() = runBlocking {
        val coords = FakeCoordinates { ask -> solUrns(ask) }
        val e = service(coordinates = coords).verify(sol(), AddressBranch.EXTERNAL, 0, 7)
        assertEquals(listOf(Ask("nt:solana:ci:mainnet", 0, false, 7, 1)), coords.asks)
        assertEquals("m/44'/501'/7'/0'", e.path)
        assertEquals(7, e.index)
    }

    @Test
    fun `verify of a coordinate the device declines is a fault, not an answer`() = runBlocking {
        // The coordinate came off an entry the device itself produced, so a refusal here is a bug worth
        // reporting rather than a state to render.
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { service(coordinates = FakeCoordinates { null }).verify(eth(), AddressBranch.EXTERNAL, 0, 1) }
        }
        Unit
    }

    // ---- Everything else ----------------------------------------------------------------------------

    @Test
    fun `tree projects the shared roster with no labels and the fingerprint prefix`() {
        val tree = service().tree()
        assertEquals(DeviceChains.ROSTER, tree.chains)
        assertTrue(tree.labels.isEmpty())
        assertEquals(walletId.take(8), tree.fingerprint)
        assertEquals(walletId, tree.walletId)
        assertEquals("Main", tree.walletName)
    }

    @Test
    fun `isUnlocked reflects the session-open state`() {
        assertTrue(service(FakeDeriver(open = true)).isUnlocked())
        assertFalse(service(FakeDeriver(open = false)).isUnlocked())
    }
}
