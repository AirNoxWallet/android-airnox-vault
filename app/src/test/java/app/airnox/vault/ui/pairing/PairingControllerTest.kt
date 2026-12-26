package app.airnox.vault.ui.pairing

import app.airnox.vault.text.LinkRefused
import app.airnox.vault.text.UiMessage
import app.airnox.vault.wallet.DeviceWallet
import app.airnox.vault.wallet.WalletStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import app.airnox.vault.crypto.SapFingerprint
import app.airnox.vault.device.SapSessionManager
import app.airnox.vault.device.SessionParams
import app.airnox.vault.device.SlotRelease
import app.airnox.vault.device.StallPhase
import app.airnox.vault.device.StaticHex
import org.junit.Assert.assertArrayEquals
import app.airnox.vault.device.NfcPairingArming
import app.airnox.vault.device.NfcPairingEnd
import app.airnox.vault.device.GrantChange
import app.airnox.vault.device.PeerDirectory
import app.airnox.vault.device.SapPairingDriver
import app.airnox.vault.transport.HostCardUri
import app.airnox.vault.R
import app.airnox.vault.transport.NativePeerStore
import app.airnox.vault.transport.NfcReadiness
import app.airnox.vault.transport.SapPairingSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Verifies the pairing controller: the step machine below the SAS (which must record NOTHING without a verified
 * static) and the REAL peers half — every edit keyed on the full static, written to the roster and re-read from
 * it, one at a time. */
/** A [SlotRelease] that records rather than reaching the process-scoped holder. */
private class RecordingSlot : SlotRelease {
    val released = mutableListOf<Any>()
    val handoffs = mutableListOf<Deferred<Any?>>()
    override fun releaseAsync(owned: Any) { released += owned }
    override fun releaseAsyncOnHandoff(owner: Deferred<Any?>) { handoffs += owner }
    val awaitedBounds = mutableListOf<Long>()
    override suspend fun awaitPendingRelease(boundMs: Long) { awaitedBounds += boundMs }
}

class PairingControllerTest {
    private val seeded = mutableListOf<DeviceWallet>()

    /** The fake roster never actually suspends, so an unconfined scope runs every write to completion
     *  inline — the state holder is exercised exactly as it behaves, without a scheduler to pump. */
    private val scope = CoroutineScope(Dispatchers.Unconfined)

    @Before
    fun seed() {
        seeded += WalletStore.add("bbbb0000bbbb0001", "Pair A", "BIP-39", ByteArray(0), imported = false)
        seeded += WalletStore.add("bbbb0000bbbb0002", "Pair B", "BIP-39", ByteArray(0), imported = false)
    }

    @After
    fun cleanup() {
        seeded.forEach { WalletStore.remove(it.id) }
        seeded.clear()
    }

    /** A roster double: records every write that LANDS and answers reads from what it holds. */
    private class FakeDirectory(initial: List<NativePeerStore.Peer> = emptyList()) : PeerDirectory {
        val records = initial.toMutableList()
        val bindingWrites = mutableListOf<Triple<ByteArray, Set<String>, Boolean>>()

        /** When set, a binding write PARKS here until the test releases it — the only way to have a write
         *  genuinely in flight, which is what the second-tap guard is about. */
        var gate: CompletableDeferred<Unit>? = null

        /** When set, EVERY operation throws it. */
        var failWith: Throwable? = null

        /** When set, a roster READ parks here until the test releases it — a reload genuinely in flight. */
        var readGate: CompletableDeferred<Unit>? = null

        /** When set, a roster READ takes its snapshot FIRST and parks here before answering with it — a read that
         *  saw the roster before a later write landed. */
        var staleReadGate: CompletableDeferred<Unit>? = null

        override suspend fun pairedPeers(): List<NativePeerStore.Peer> {
            val snapshot = records.toList()
            staleReadGate?.let { it.await(); return snapshot }
            readGate?.await()
            failWith?.let { throw it }
            return records.toList()
        }

        /** The wallets this device holds, as the holder reads them at the write; null holds every id a test names. */
        var held: (() -> Set<String>)? = null

        override suspend fun changeGrant(connectedStatic: ByteArray, change: GrantChange): Set<String>? {
            var next: Set<String>? = null
            val landed = write(connectedStatic) { old ->
                change.appliedTo(old.boundWallets, held?.invoke() ?: change.share).also { next = it } to old.proAllowed
            }
            return next.takeIf { landed }
        }

        override suspend fun setProAllowed(connectedStatic: ByteArray, allowed: Boolean): Boolean =
            write(connectedStatic) { old -> old.boundWallets to allowed }

        private suspend fun write(
            connectedStatic: ByteArray,
            next: (NativePeerStore.Peer) -> Pair<Set<String>, Boolean>,
        ): Boolean {
            gate?.await()
            failWith?.let { throw it }
            val i = records.indexOfFirst { it.staticPub.contentEquals(connectedStatic) }
            if (i < 0) return false
            val old = records[i]
            val (boundWallets, proAllowed) = next(old)
            bindingWrites += Triple(connectedStatic, boundWallets, proAllowed)
            // Mirror the coordinator: only the two fields a grant is about change; the floor is carried.
            records[i] = NativePeerStore.Peer(
                staticPub = old.staticPub, name = old.name, boundWallets = boundWallets,
                proAllowed = proAllowed, lastSeen = old.lastSeen, transport = old.transport,
                counter = old.counter,
            )
            return true
        }

        /** When set, a forget PARKS here until the test releases it. */
        var forgetGate: CompletableDeferred<Unit>? = null

        /** When set, only a forget throws it, the way a link open elsewhere refuses one. */
        var forgetFailWith: Throwable? = null

        /** Every forget that removed a record, by static. */
        val forgotten = mutableListOf<ByteArray>()

        override suspend fun forgetPeer(connectedStatic: ByteArray): Boolean {
            forgetGate?.await()
            failWith?.let { throw it }
            forgetFailWith?.let { throw it }
            return records.removeAll { it.staticPub.contentEquals(connectedStatic) }
                .also { if (it) forgotten += connectedStatic }
        }
    }

    private fun record(fill: Int, bound: Set<String> = emptySet(), pro: Boolean = false, lastSeen: Long = 0L) =
        NativePeerStore.Peer(
            staticPub = ByteArray(NativePeerStore.PEER_STATIC_SIZE) { fill.toByte() },
            name = "desktop-$fill", boundWallets = bound, proAllowed = pro, lastSeen = lastSeen,
            transport = SapPairingSession.Transport.BLE, counter = 7uL,
        )

    @Test
    fun `a quiet reload shows a write made elsewhere and keeps the line on screen`() {
        // A sync stamps the desktop's last-seen time while the list is open. The re-read it triggers must not wipe the
        // line the user is reading, as refresh() would.
        val directory = FakeDirectory(listOf(record(0x40)))
        val c = controller(directory)
        c.refresh()
        c.toggleBinding(c.peers.single(), "bbbb0000bbbb0001")
        val notice = c.lastNotice
        assertNotNull(notice)

        directory.records[0] = record(0x40, bound = setOf("bbbb0000bbbb0001"), lastSeen = 1_760_000_000L)
        c.reloadQuietly()

        assertEquals(1_760_000_000L, c.peers.single().lastSeen)
        assertEquals("the line stands", notice, c.lastNotice)
        assertFalse(c.busy)
    }

    @Test
    fun `a quiet reload is not dropped while an edit is in flight`() {
        // refresh() returns at once while busy; a sync landing during a grant edit would then go unseen.
        val directory = FakeDirectory(listOf(record(0x41), record(0x42)))
        val c = controller(directory)
        c.refresh()
        val gate = CompletableDeferred<Unit>()
        directory.gate = gate
        c.toggleBinding(c.peers.first(), "bbbb0000bbbb0001")
        assertTrue("the edit is in flight", c.busy)

        directory.records[1] = record(0x42, lastSeen = 1_760_000_000L)
        c.reloadQuietly()

        assertEquals(1_760_000_000L, c.peers[1].lastSeen)
        assertTrue("the edit still holds the controls", c.busy)
        gate.complete(Unit)
        assertFalse(c.busy)
        assertEquals(setOf("bbbb0000bbbb0001"), c.peers[0].boundWallets.toSet())
        assertEquals(1_760_000_000L, c.peers[1].lastSeen)
    }

    @Test
    fun `an older read finishing late does not put the old list back`() {
        val directory = FakeDirectory(listOf(record(0x43)))
        val c = controller(directory)
        c.refresh()
        val late = CompletableDeferred<Unit>()
        directory.staleReadGate = late
        c.reloadQuietly() // reads the one-desktop roster, then parks

        directory.staleReadGate = null
        directory.records += record(0x44) // a pairing landed meanwhile
        c.reloadQuietly()
        assertEquals(2, c.peers.size)

        late.complete(Unit)
        assertEquals("the older read was dropped", 2, c.peers.size)
    }

    @Test
    fun `a quiet reload that cannot read keeps the list and says nothing`() {
        val directory = FakeDirectory(listOf(record(0x45)))
        val c = controller(directory)
        c.refresh()

        directory.failWith = IllegalStateException("locked")
        c.reloadQuietly()

        assertEquals(1, c.peers.size)
        assertNull(c.lastError)
        assertTrue(c.peersState is PairingController.PeersState.Loaded)
    }

    @Test
    fun `the lit tab takes the user to the peers list`() {
        // A peer detail, with the lit Devices tab: the tab must lead back to the list.
        val c = controller()
        c.goTo(PairingStep.PeerDetail(StaticHex.encode(ByteArray(32) { 1 })))
        assertTrue(c.canGoBack)

        c.popToRoot()

        assertEquals(PairingStep.Peers, c.current)
        assertFalse("no trail behind a tab tap", c.canGoBack)
    }

    @Test
    fun `the lit tab cannot abandon a pairing that owns the link`() {
        // THE guard. A pairing in flight holds the device's Noise static and a slot in the manager, and the flow's
        // own exit path is what knows how to close it — so a thumb landing on the lit tab must not drop it.
        val c = controller()
        arriveOverBle(c)
        assertTrue("the advertise step owns the link", c.current.ownsTheLink())

        c.popToRoot()

        assertEquals("the pairing stands", PairingStep.BleAdvertise, c.current)
    }

    @Test
    fun `the lit tab is harmless from the peers list`() {
        val c = controller()

        c.popToRoot()

        assertEquals(PairingStep.Peers, c.current)
        assertFalse(c.canGoBack)
    }

    private fun controller(directory: PeerDirectory = FakeDirectory()) =
        PairingController(DeviceWalletRegistry(), directory, scope)

    /** A card arrival is the only way into a pairing: the BLE route lands on the advertise step with the derived
     * rendezvous UUID armed. */
    private fun arriveOverBle(c: PairingController) =
        c.refreshThenStartBlePairing("642e0d3c-4c29-484d-9800-9a219b15ef69")

    /** A unit test has no handshake to reach the code comparison with, so it stands at that step directly. */
    private fun confirmWithNoHandshake(c: PairingController) {
        c.goTo(PairingStep.SasCompare)
        c.confirmSas()
    }

    private fun bleCard() =
        HostCardUri.HostCard(ByteArray(32) { 6 }, ByteArray(16) { 7 }, listOf(HostCardUri.Transport.BLE))

    @Test
    fun `a BLE arrival opens a pairing only with the card it answers`() {
        // The desktop binds every BLE pairing to the card it shows, and the card stands for the code: there is no
        // compare step over BLE. So the card is part of the window, and an arrival without one refuses at the
        // advertise step as an arrival without a uuid does — checked ahead of the slot, which this build lacks.
        val bare = controller()
        arriveOverBle(bare)
        assertEquals(PairingStep.BleAdvertise, bare.current)
        bare.startBleSession()
        assertNull(bare.ble)
        assertEquals(PairingController.NO_CARD_WINDOW, bare.lastError)

        val carded = controller()
        carded.refreshThenStartBlePairing("642e0d3c-4c29-484d-9800-9a219b15ef69", bleCard())
        carded.startBleSession()
        assertNull("past the window, only the missing slot stops it", carded.lastError)
    }

    @Test
    fun `the QR arrival with no link slot refuses and says so`() {
        // A build that cannot open a pairing must not walk the user into a screen that films nothing: the refusal is
        // on lastError and the flow stays where it was.
        val c = controller()
        c.refreshThenStartQrPairing()
        assertEquals(PairingStep.Peers, c.current)
        assertEquals(PairingTransport.QR, c.transport)
        assertEquals(PairingController.NO_LINK_SLOT, c.lastError)
    }

    @Test
    fun `the BLE arrival lands on the advertise step with both window shapes armed`() {
        // The uuids must survive from the arrival to startBleSession — the Bluetooth permission prompt sits between
        // the two, so they are HELD state, not arguments threaded through the screen.
        val c = controller(FakeDirectory(listOf(record(1))))
        c.refreshThenStartQrPairing()
        assertEquals(PairingTransport.QR, c.transport)
        c.refreshThenStartBlePairing("642e0d3c-4c29-484d-9800-9a219b15ef69")
        assertEquals(PairingStep.BleAdvertise, c.current)
        assertEquals(PairingTransport.BLE, c.transport)
        assertEquals("642e0d3c-4c29-484d-9800-9a219b15ef69", c.pendingBleServiceUuid.toString())
        assertTrue(c.peersState is PairingController.PeersState.Loaded)

        // An advertise step reached with nothing armed refuses to open anything: there is no fixed UUID to fall back
        // to.
        val bare = controller(FakeDirectory())
        bare.goTo(PairingStep.BleAdvertise)
        bare.startBleSession()
        assertNull(bare.ble)
        assertEquals(PairingController.NO_CARD_WINDOW, bare.lastError)
    }

    @Test
    fun `an advertise step that stands down by itself drops its window and says why`() {
        val c = controller(FakeDirectory(listOf(record(1))))
        c.refreshThenStartBlePairing("642e0d3c-4c29-484d-9800-9a219b15ef69")
        c.standDownBle(BleWindowEnd.AWAY)
        assertNull(c.pendingBleServiceUuid)
        assertEquals(PairingController.BLE_STOPPED_AWAY, c.lastError)
        assertEquals("the step stays, with its words", PairingStep.BleAdvertise, c.current)
        c.refreshThenStartBlePairing("642e0d3c-4c29-484d-9800-9a219b15ef69")
        c.standDownBle(BleWindowEnd.TIMED_OUT)
        assertEquals(PairingController.BLE_STOPPED_TIMED_OUT, c.lastError)
        // Anywhere but the advertise step there is nothing to stand down.
        val idle = controller(FakeDirectory(listOf(record(1))))
        idle.standDownBle(BleWindowEnd.AWAY)
        assertNull(idle.lastError)
    }

    @Test
    fun `leaving the advertise step drops the card window's armed shapes`() {
        // A card arrival arms the derived shapes, the user backs out, and a later entry to the advertise step must
        // not advertise the stale window: with the shapes dropped, it refuses instead.
        val c = controller(FakeDirectory(listOf(record(1))))
        c.refreshThenStartBlePairing("642e0d3c-4c29-484d-9800-9a219b15ef69")
        c.back()
        assertEquals(PairingStep.Peers, c.current)
        assertNull(c.pendingBleServiceUuid)
        // toPeers is the other way out, and it drops them too.
        c.refreshThenStartBlePairing("642e0d3c-4c29-484d-9800-9a219b15ef69")
        c.toPeers()
        assertNull(c.pendingBleServiceUuid)
    }

    @Test
    fun `the scan-desktop arrival reloads and opens the QR step as one serialized unit`() {
        // One method, because serialize() sets `busy` at once: a separate QR start after refresh() would be refused
        // and leave the user on the list with no error.
        val dir = FakeDirectory(listOf(record(1)))
        val gate = CompletableDeferred<Unit>()
        dir.readGate = gate
        val c = controller(dir)

        c.refreshThenStartQrPairing()
        assertEquals("still reloading — nothing routed yet", PairingStep.Peers, c.current)
        assertTrue(c.busy)
        assertNull("and nothing refused yet either", c.lastError)

        gate.complete(Unit)
        // With no slot the open half REFUSES — but only after the reload landed inside the same unit.
        assertEquals(PairingController.NO_LINK_SLOT, c.lastError)
        assertEquals(PairingTransport.QR, c.transport)
        assertTrue("the roster reload was not skipped on the way", c.peersState is PairingController.PeersState.Loaded)
        assertFalse(c.busy)
    }

    @Test
    fun `returning to the peers list is terminal and cannot pop back into the flow`() {
        // Every route out of a pairing clears the back stack: system back from the list must leave the flow, not walk
        // back into a pairing that is over.
        val c = controller()
        arriveOverBle(c)
        assertTrue("the walk pushed steps to pop", c.canGoBack)
        c.toPeers()
        assertEquals(PairingStep.Peers, c.current)
        assertFalse(c.canGoBack)
        c.back()
        assertEquals(PairingStep.Peers, c.current)
    }

    @Test
    fun `a confirm with no live handshake refuses, says so, and records NOTHING`() {
        // Only a SAS-verified identity may be put where a peer belongs.
        val directory = FakeDirectory()
        val c = controller(directory)
        confirmWithNoHandshake(c)

        assertEquals(PairingStep.Peers, c.current)
        assertEquals(PairingController.NOTHING_TO_CONFIRM, c.lastError)
        assertEquals("no roster write", 0, directory.records.size)
        assertEquals("and no binding write either", 0, directory.bindingWrites.size)
        assertEquals("the list stays empty", 0, c.peers.size)
    }

    @Test
    fun `the peers list is read from the roster`() {
        val directory = FakeDirectory(listOf(record(0x11), record(0x22, bound = setOf("w1"))))
        val c = controller(directory)
        c.refresh()

        assertEquals(2, c.peers.size)
        assertEquals(listOf("w1"), c.peers[1].boundWallets)
        // The display id is DERIVED from the static, and the static is carried so a write never has to
        // reach for the (grindable) fingerprint.
        assertEquals(SapFingerprint.of(c.peers[1].staticPub), c.peers[1].id)
    }

    @Test
    fun `toggling a binding keeps the rest of the grant, keyed on the static, then re-reads`() {
        val peer = record(0x33, bound = setOf("keep-me"))
        val directory = FakeDirectory(listOf(peer))
        val c = controller(directory)
        c.refresh()

        c.toggleBinding(c.peers.single(), "grant-me")

        val (static, bound, pro) = directory.bindingWrites.single()
        assertTrue("keyed on the full static, never the fingerprint", static.contentEquals(peer.staticPub))
        assertEquals("the existing grant is carried forward", setOf("keep-me", "grant-me"), bound)
        assertFalse(pro)
        assertEquals("and the screen shows what the roster now holds", 2, c.peers.single().boundWallets.size)
    }

    // The screen's list is older than the roster: a deleted wallet, or one the desktop asked to take off its own
    // grant, has left the record while the row on screen still carries it.
    private fun screenOlderThanTheRoster(directory: FakeDirectory): PairingController {
        val c = controller(directory)
        c.refresh()
        directory.records[0] = record(0x45, bound = setOf("bbbb0000bbbb0002"))
        return c
    }

    @Test
    fun `a tick on an old screen does not give back a share taken away meanwhile`() {
        val directory = FakeDirectory(listOf(record(0x45, bound = setOf("bbbb0000bbbb0001", "bbbb0000bbbb0002"))))
        val c = screenOlderThanTheRoster(directory)

        c.toggleBinding(c.peers.single(), "cccc0000cccc0003")

        assertEquals(setOf("bbbb0000bbbb0002", "cccc0000cccc0003"), directory.records.single().boundWallets)
    }

    @Test
    fun `an untick on an old screen does not give back a share taken away meanwhile`() {
        val directory = FakeDirectory(listOf(record(0x45, bound = setOf("bbbb0000bbbb0001", "bbbb0000bbbb0002"))))
        val c = screenOlderThanTheRoster(directory)

        c.toggleBinding(c.peers.single(), "bbbb0000bbbb0002")

        assertEquals(emptySet<String>(), directory.records.single().boundWallets)
    }

    @Test
    fun `a pro consent on an old screen does not give back a share taken away meanwhile`() {
        val directory = FakeDirectory(listOf(record(0x45, bound = setOf("bbbb0000bbbb0001", "bbbb0000bbbb0002"))))
        val c = screenOlderThanTheRoster(directory)

        c.setProAllowed(c.peers.single(), true)

        assertEquals(setOf("bbbb0000bbbb0002"), directory.records.single().boundWallets)
        assertTrue(directory.records.single().proAllowed)
    }

    @Test
    fun `a tick for a wallet deleted while the screen was open shares nothing and says so`() {
        val directory = FakeDirectory(listOf(record(0x46, bound = setOf("bbbb0000bbbb0002"))))
        directory.held = WalletStore::staying
        val c = controller(directory)
        c.refresh()
        WalletStore.remove("bbbb0000bbbb0001")

        c.toggleBinding(c.peers.single(), "bbbb0000bbbb0001")

        assertEquals(setOf("bbbb0000bbbb0002"), directory.records.single().boundWallets)
        assertEquals(UiMessage.of(R.string.pairing_wallet_already_removed), c.lastError)
        assertNull("no share is promised", c.lastNotice)
    }

    @Test
    fun `a wallet being deleted cannot be shared, and can be again when the delete failed`() {
        val directory = FakeDirectory(listOf(record(0x47)))
        directory.held = WalletStore::staying
        val c = controller(directory)
        c.refresh()

        WalletStore.beginLeaving("bbbb0000bbbb0001")
        c.toggleBinding(c.peers.single(), "bbbb0000bbbb0001")
        WalletStore.endLeaving("bbbb0000bbbb0001")
        assertTrue(directory.records.single().boundWallets.isEmpty())

        c.toggleBinding(c.peers.single(), "bbbb0000bbbb0001")
        assertEquals(setOf("bbbb0000bbbb0001"), directory.records.single().boundWallets)
    }

    @Test
    fun `an untick for a wallet this device no longer lists takes it off`() {
        val directory = FakeDirectory(listOf(record(0x48, bound = setOf("gone"))))
        directory.held = WalletStore::staying
        val c = controller(directory)
        c.refresh()

        c.toggleBinding(c.peers.single(), "gone")

        assertTrue(directory.records.single().boundWallets.isEmpty())
        assertNull(c.lastError)
    }

    @Test
    fun `a tick says the wallet will be shared with that desktop, naming both`() {
        val directory = FakeDirectory(listOf(record(0x34)))
        val c = controller(directory)
        c.refresh()
        val wallet = c.wallets.first { it.name == "Pair A" }

        c.toggleBinding(c.peers.single(), wallet.id)

        assertEquals(
            app.airnox.vault.text.UiMessage.of(
                app.airnox.vault.R.string.pairing_grant_will_share, "Pair A", "desktop-52",
            ),
            c.lastNotice,
        )
    }

    @Test
    fun `an untick says the wallet will be removed from that desktop`() {
        val directory = FakeDirectory(listOf(record(0x35, bound = setOf("bbbb0000bbbb0002"))))
        val c = controller(directory)
        c.refresh()

        c.toggleBinding(c.peers.single(), "bbbb0000bbbb0002")

        assertEquals(setOf<String>(), directory.bindingWrites.single().second)
        assertEquals(
            app.airnox.vault.text.UiMessage.of(
                app.airnox.vault.R.string.pairing_grant_will_remove, "Pair B", "desktop-53",
            ),
            c.lastNotice,
        )
    }

    @Test
    fun `a write that did not land says nothing about sharing`() {
        // The line is a promise about the next connection, so it may only follow a write the roster took: a failed
        // write and a write for a desktop that is gone both leave it unsaid.
        val failing = FakeDirectory(listOf(record(0x36)))
        val c = controller(failing)
        c.refresh()
        failing.failWith = java.io.IOException("disk full")
        c.toggleBinding(c.peers.single(), "bbbb0000bbbb0001")
        assertNotNull("the failure is reported", c.lastError)
        assertNull("and no share is promised", c.lastNotice)

        val gone = FakeDirectory(listOf(record(0x37)))
        val c2 = controller(gone)
        c2.refresh()
        val peer = c2.peers.single()
        gone.records.clear() // unpaired elsewhere while the screen was open
        c2.toggleBinding(peer, "bbbb0000bbbb0001")
        assertNull(c2.lastNotice)
    }

    @Test
    fun `the next operation clears the line, like an error`() {
        val directory = FakeDirectory(listOf(record(0x38)))
        val c = controller(directory)
        c.refresh()
        c.toggleBinding(c.peers.single(), "bbbb0000bbbb0001")
        assertNotNull(c.lastNotice)

        c.setProAllowed(c.peers.single(), true)

        assertNull(c.lastNotice)
    }

    @Test
    fun `pro consent is a separate write that leaves the acl alone`() {
        val directory = FakeDirectory(listOf(record(0x44, bound = setOf("w1"))))
        val c = controller(directory)
        c.refresh()

        c.setProAllowed(c.peers.single(), true)

        val (_, bound, pro) = directory.bindingWrites.single()
        assertEquals(setOf("w1"), bound)
        assertTrue(pro)
        assertTrue(c.peers.single().proAllowed)
    }

    @Test
    fun `forgetting a peer removes it by STATIC and returns to the list`() {
        val directory = FakeDirectory(listOf(record(0x55), record(0x66)))
        val c = controller(directory)
        c.refresh()
        val victim = c.peers.first()

        c.forget(victim)

        assertEquals(1, directory.records.size)
        assertFalse(directory.records.any { it.staticPub.contentEquals(victim.staticPub) })
        assertEquals(PairingStep.Peers, c.current)
    }

    @Test
    fun `a second write is refused while one is in flight`() {
        // Two taps must not race: the second would be computed from the list the first is about to replace,
        // so it would silently undo it. Park the first write to make "in flight" real.
        val directory = FakeDirectory(listOf(record(0x77)))
        val c = controller(directory)
        c.refresh()
        val gate = CompletableDeferred<Unit>()
        directory.gate = gate

        c.toggleBinding(c.peers.single(), "a") // parks inside the write
        assertTrue("the controller reports itself busy", c.busy)
        c.toggleBinding(c.peers.single(), "b") // dropped — the first has not landed

        gate.complete(Unit)
        assertEquals("exactly one write reached the roster", 1, directory.bindingWrites.size)
        assertFalse("and it is no longer busy afterwards", c.busy)
    }

    @Test
    fun `a write that fails is reported and the list still shows what the roster holds`() {
        // The roster is unchanged on a failed write, so the list on screen is still correct — what must
        // change is that the user is TOLD, instead of the screen silently showing the pre-write state as
        // though the edit had landed.
        val directory = FakeDirectory(listOf(record(0x88, bound = setOf("w1"))))
        val c = controller(directory)
        c.refresh()
        directory.failWith = IllegalStateException("roster is locked")

        c.toggleBinding(c.peers.single(), "w2")

        // A diagnostic, so our words for the failed step, naming the throwable's class, not its log line.
        assertEquals(UiMessage.of(R.string.pairing_failed_with, "IllegalStateException"), c.lastError)
        assertFalse("not stuck busy", c.busy)
        assertEquals("nothing was written", 0, directory.bindingWrites.size)
        assertEquals("and the last known truth is still on screen", listOf("w1"), c.peers.single().boundWallets)
    }

    @Test
    fun `a refusal this app wrote reaches the screen whole, not as its log line`() {
        // A diagnostic shows our fallback (above); OUR OWN refusal must not either. LinkRefused carries a
        // sentence AND a diagnostic message, and the controller is the seam that has to pick the sentence.
        val directory = FakeDirectory(listOf(record(1, bound = setOf("w1"))))
        val c = controller(directory)
        c.refresh()
        directory.failWith = LinkRefused(SessionParams.LOCKED)

        c.toggleBinding(c.peers.single(), "w2")

        assertEquals(SessionParams.LOCKED, c.lastError)
    }

    @Test
    fun `a roster that cannot be read is UNAVAILABLE, never an empty list`() {
        // "No desktops are paired" is a claim about this device's authorization state. Making it while the
        // roster is unreadable would tell a user with paired desktops that nothing can reach their wallets.
        val directory = FakeDirectory(listOf(record(0x99)))
        directory.failWith = IllegalStateException("peer store is not bootstrapped")
        val c = controller(directory)

        c.refresh()

        val state = c.peersState
        assertTrue("state is $state", state is PairingController.PeersState.Unavailable)
        assertEquals(
            UiMessage.of(R.string.pairing_failed_with, "IllegalStateException"),
            (state as PairingController.PeersState.Unavailable).reason,
        )
        assertEquals("and the convenience list does not pretend otherwise", 0, c.peers.size)
    }

    @Test
    fun `editing a peer another device already removed is reported, not silently accepted`() {
        val directory = FakeDirectory(listOf(record(0xAA)))
        val c = controller(directory)
        c.refresh()
        val stale = c.peers.single()
        directory.records.clear() // unpaired elsewhere while this screen was open

        c.setProAllowed(stale, true)

        assertNotNull(c.lastError)
        assertEquals("the write left no trace", 0, directory.bindingWrites.size)
        assertTrue(c.peersState is PairingController.PeersState.Loaded)
        assertEquals("and the re-read shows the peer is gone", 0, c.peers.size)
    }

    @Test
    fun `an error is cleared when the next operation starts`() {
        val directory = FakeDirectory(listOf(record(0xBB)))
        val c = controller(directory)
        c.refresh()
        directory.failWith = IllegalStateException("transient")
        c.setProAllowed(c.peers.single(), true)
        assertNotNull(c.lastError)

        directory.failWith = null
        c.refresh()

        assertNull("a stale error is its own kind of lie", c.lastError)
    }

    @Test
    fun `back pops the most recently pushed step`() {
        val c = controller()
        arriveOverBle(c) // Peers -> BleAdvertise
        c.goTo(PairingStep.Success)
        c.back()
        assertEquals(PairingStep.BleAdvertise, c.current)
    }

    @Test
    fun `back from the compare step leaves the pairing instead of landing on a QR step with nothing behind it`() {
        // The compare step's back ends the QR turn machine, so the QR step under it has nothing left to show: the pop
        // goes on to the step the pairing started from, and nothing there holds the card-free responder down.
        val c = controller()
        c.goTo(PairingStep.QrPairing)
        c.goTo(PairingStep.SasCompare)

        c.back()

        assertEquals(PairingStep.Peers, c.current)
        assertFalse("nothing left owns the link", c.current.ownsTheLink())
        assertFalse(c.canGoBack)
    }

    @Test
    fun `back on the compare step does nothing while an operation is in flight, and leaves once it is over`() {
        // A JVM test has no handshake to confirm, so a parked roster read holds the same latch a confirm holds.
        val dir = FakeDirectory()
        val c = controller(dir)
        c.goTo(PairingStep.QrPairing)
        c.goTo(PairingStep.SasCompare)
        val gate = CompletableDeferred<Unit>()
        dir.readGate = gate
        c.refresh()
        assertTrue(c.busy)

        c.back()

        assertEquals("the step under a confirm stays", PairingStep.SasCompare, c.current)
        assertTrue("and so does the way back from it", c.canGoBack)

        gate.complete(Unit)
        assertFalse(c.busy)
        c.back()
        assertEquals(PairingStep.Peers, c.current)
    }

    @Test
    fun `back from any other step is not held by an operation in flight`() {
        val dir = FakeDirectory()
        val c = controller(dir)
        c.goTo(PairingStep.Success)
        dir.readGate = CompletableDeferred()
        c.refresh()
        assertTrue(c.busy)

        c.back()

        assertEquals(PairingStep.Peers, c.current)
    }

    // === The GRANT that follows a pairing ==============================================================
    // Reachable in a unit test because PairingStep.Grant CARRIES its subject: the screen and the ACL write
    // read the same static from the same place, so a test can stand at that step without a live handshake.

    private val pairedFill = 9
    private fun pairedStatic() = ByteArray(NativePeerStore.PEER_STATIC_SIZE) { pairedFill.toByte() }
    private fun grantStep() = PairingStep.Grant(StaticHex.encode(pairedStatic()))

    // === The NFC route: the card armed for the scanned desktop, its pairing confirmed by the card =================

    private class FakeNfcArming : NfcPairingArming {
        var armed: HostCardUri.HostCard? = null
        var onEnd: ((NfcPairingEnd) -> Unit)? = null
        var onTraffic: (() -> Unit)? = null
        var disarms = 0

        /** The drive thread's report of how the pairing ended. */
        fun outcome(outcome: SapPairingDriver.Outcome, pinned: ByteArray?) =
            onEnd!!(NfcPairingEnd.Outcome(outcome, pinned))

        /** The drive thread's report of a reader's OPEN, or of a frame it sent the pairing. */
        fun traffic() = onTraffic!!()

        override fun arm(card: HostCardUri.HostCard, onTraffic: () -> Unit, onEnd: (NfcPairingEnd) -> Unit) {
            armed = card
            this.onTraffic = onTraffic
            this.onEnd = onEnd
        }

        override fun disarm() {
            armed = null
            disarms++
        }
    }

    private fun nfcCard() =
        HostCardUri.HostCard(ByteArray(32) { 4 }, ByteArray(16) { 5 }, listOf(HostCardUri.Transport.NFC))

    /** The tap step's clock and what its watch asked to run later. */
    private var stallNow = 0L
    private val stallJobs = mutableListOf<() -> Unit>()

    private fun runStallJobs() = stallJobs.toList().also { stallJobs.clear() }.forEach { it() }

    private fun nfcController(
        nfc: FakeNfcArming,
        directory: PeerDirectory = FakeDirectory(),
        readiness: () -> NfcReadiness = { NfcReadiness.ON },
    ) = PairingController(
        DeviceWalletRegistry(), directory, scope, nfcPairing = nfc, nfcReadiness = readiness,
        nowMs = { stallNow }, stallSchedule = { _, block -> stallJobs += block; { stallJobs -= block } },
    )

    @Test
    fun `a tap step no reader answers stands down with its notice, the card disarmed`() {
        val nfc = FakeNfcArming()
        val c = nfcController(nfc)
        c.refreshThenStartNfcPairing(nfcCard())
        stallNow = 119_999L
        runStallJobs()
        assertNotNull("armed until the limit", nfc.armed)
        stallNow = 120_000L
        runStallJobs()
        assertEquals(PairingStep.NfcTap, c.current)
        assertEquals(PairingController.NFC_STOPPED_TIMED_OUT, c.lastError)
        assertNull(nfc.armed)
        assertEquals(1, nfc.disarms)
    }

    @Test
    fun `a tap step left before the limit never stands down`() {
        val nfc = FakeNfcArming()
        val c = nfcController(nfc)
        c.refreshThenStartNfcPairing(nfcCard())
        c.back()
        stallNow = 1_000_000L
        runStallJobs()
        assertTrue(c.lastError != PairingController.NFC_STOPPED_TIMED_OUT)
        assertEquals(1, nfc.disarms)
    }

    @Test
    fun `a reader's OPEN and every frame after it keep the tap window open, and silence after them still ends it`() {
        val nfc = FakeNfcArming()
        val c = nfcController(nfc)
        c.refreshThenStartNfcPairing(nfcCard())
        stallNow = 119_000L
        nfc.traffic() // the OPEN, a second before the limit
        stallNow = 121_000L
        runStallJobs()
        assertNull("a pairing the reader opened is never cut at the tap step's limit", c.lastError)
        assertEquals(nfcCard(), nfc.armed)
        stallNow = 200_000L
        nfc.traffic() // a frame of the handshake
        stallNow = 319_999L
        runStallJobs()
        assertNull(c.lastError)
        stallNow = 320_000L
        runStallJobs()
        assertEquals(PairingController.NFC_STOPPED_TIMED_OUT, c.lastError)
        assertNull(nfc.armed)
    }

    @Test
    fun `with NFC off the tap window does not run, and it runs whole once NFC is on and stops when it goes off`() {
        var now = NfcReadiness.OFF
        val nfc = FakeNfcArming()
        val c = nfcController(nfc, readiness = { now })
        c.refreshThenStartNfcPairing(nfcCard())
        stallNow = 200_000L
        runStallJobs()
        assertNull("no reader could answer a phone with NFC off", c.lastError)
        assertEquals("the card stays armed for NFC coming on", nfcCard(), nfc.armed)
        now = NfcReadiness.ON
        c.nfcRechecked()
        stallNow = 319_999L
        runStallJobs()
        assertNull(c.lastError)
        now = NfcReadiness.OFF
        c.nfcRechecked()
        stallNow = 1_000_000L
        runStallJobs()
        assertNull("switched off again, the wait is the person's", c.lastError)
        now = NfcReadiness.ON
        c.nfcRechecked()
        stallNow = 1_119_999L
        runStallJobs()
        assertNull("on again, the window starts afresh", c.lastError)
        stallNow = 1_120_000L
        runStallJobs()
        assertEquals(PairingController.NFC_STOPPED_TIMED_OUT, c.lastError)
        assertNull(nfc.armed)
    }

    @Test
    fun `the QR stand-down ends the QR step with its notice, and touches no other step`() {
        val qr = controller()
        qr.goTo(PairingStep.QrPairing)
        qr.standDown(StallPhase.QR_PAIRING)
        assertEquals(PairingController.QR_STOPPED_TIMED_OUT, qr.lastError)
        assertEquals("the QR step is left for the one it opened from", PairingStep.Peers, qr.current)
        val peers = controller()
        peers.standDown(StallPhase.QR_PAIRING)
        peers.standDown(StallPhase.NFC_TAP)
        assertNull(peers.lastError)
        assertEquals(PairingStep.Peers, peers.current)
    }

    @Test
    fun `with no NFC the tap step arms nothing and says so`() {
        val nfc = FakeNfcArming()
        val c = nfcController(nfc, readiness = { NfcReadiness.ABSENT })
        c.refreshThenStartNfcPairing(nfcCard())
        assertEquals(PairingStep.NfcTap, c.current)
        assertNull(nfc.armed)
        assertEquals(NfcReadiness.ABSENT, c.nfcState)
        c.back()
        assertEquals(0, nfc.disarms)
    }

    @Test
    fun `with NFC off the card is armed, and the tap step reads NFC again when it is back on screen`() {
        var now = NfcReadiness.OFF
        val nfc = FakeNfcArming()
        val c = nfcController(nfc, readiness = { now })
        c.refreshThenStartNfcPairing(nfcCard())
        assertEquals(nfcCard(), nfc.armed)
        assertEquals(NfcReadiness.OFF, c.nfcState)
        c.nfcRechecked()
        assertEquals(NfcReadiness.OFF, c.nfcState)
        now = NfcReadiness.ON
        c.nfcRechecked()
        assertEquals(NfcReadiness.ON, c.nfcState)
    }

    @Test
    fun `NFC switched off while the tap step is on screen is read as off`() {
        var now = NfcReadiness.ON
        val nfc = FakeNfcArming()
        val c = nfcController(nfc, readiness = { now })
        c.refreshThenStartNfcPairing(nfcCard())
        assertEquals(NfcReadiness.ON, c.nfcState)
        now = NfcReadiness.OFF
        c.nfcRechecked()
        assertEquals(NfcReadiness.OFF, c.nfcState)
        assertEquals("the card stays armed for NFC coming back on", nfcCard(), nfc.armed)
        now = NfcReadiness.ON
        c.nfcRechecked()
        assertEquals(NfcReadiness.ON, c.nfcState)
    }

    @Test
    fun `NFC is read again only while the tap step is on screen`() {
        var now = NfcReadiness.OFF
        val c = nfcController(FakeNfcArming(), readiness = { now })
        c.refreshThenStartNfcPairing(nfcCard())
        c.back()
        now = NfcReadiness.ON
        c.nfcRechecked()
        assertEquals(NfcReadiness.OFF, c.nfcState)
    }

    @Test
    fun `an NFC card arrival arms the card for its desktop and waits on the tap step, owning no link`() {
        val nfc = FakeNfcArming()
        val c = nfcController(nfc)
        c.refreshThenStartNfcPairing(nfcCard())
        assertEquals(PairingStep.NfcTap, c.current)
        assertEquals(nfcCard(), nfc.armed)
        assertEquals(PairingTransport.NFC, c.transport)
        assertFalse("the NFC card is the pairing's link: standing it down turns the tap away", c.current.ownsTheLink())
    }

    @Test
    fun `an NFC card from a paired desktop says the tap step pairs it again, and an unknown one does not`() {
        val known = nfcController(FakeNfcArming(), FakeDirectory(listOf(record(4), record(pairedFill))))
        known.refreshThenStartNfcPairing(nfcCard())
        assertEquals(PairingStep.NfcTap, known.current)
        assertEquals("desktop-4", known.nfcRepairName)
        val unknown = nfcController(FakeNfcArming(), FakeDirectory(listOf(record(pairedFill))))
        unknown.refreshThenStartNfcPairing(nfcCard())
        assertNull(unknown.nfcRepairName)
    }

    @Test
    fun `a desktop paired again is named only once its card is read against the roster, never from the card before`() {
        val dir = FakeDirectory(listOf(record(4)))
        val c = nfcController(FakeNfcArming(), dir)
        c.refreshThenStartNfcPairing(nfcCard())
        assertEquals("desktop-4", c.nfcRepairName)
        c.back()
        val gate = CompletableDeferred<Unit>()
        dir.readGate = gate
        c.refreshThenStartNfcPairing(HostCardUri.HostCard(ByteArray(32) { 3 }, ByteArray(16) { 5 }, nfcCard().transports))
        assertNull("the last card's desktop is not named while the roster is read", c.nfcRepairName)
        gate.complete(Unit)
        assertEquals(PairingStep.NfcTap, c.current)
        assertNull(c.nfcRepairName)
    }

    @Test
    fun `a paired NFC outcome goes to the grant for the static it pinned, under the default name`() {
        val nfc = FakeNfcArming()
        val c = nfcController(nfc, FakeDirectory(listOf(record(pairedFill))))
        c.refreshThenStartNfcPairing(nfcCard())
        nfc.outcome(SapPairingDriver.Outcome.Paired("fp"), pairedStatic())
        assertEquals(grantStep(), c.current)
        assertEquals(PairingController.DEFAULT_PEER_NAME, c.pendingPeerName)
        assertNull(c.lastError)
        assertTrue("the tap's stall check ended with the pairing", stallJobs.isEmpty())
    }

    @Test
    fun `a failed NFC outcome returns to the roster and says why`() {
        val nfc = FakeNfcArming()
        val c = nfcController(nfc)
        c.refreshThenStartNfcPairing(nfcCard())
        nfc.outcome(SapPairingDriver.Outcome.CardMismatch, null)
        assertEquals(PairingStep.Peers, c.current)
        assertEquals(UiMessage.of(R.string.pairing_outcome_card), c.lastError)
    }

    @Test
    fun `leaving the tap step disarms the card, and a failure after it changes nothing`() {
        val nfc = FakeNfcArming()
        val c = nfcController(nfc)
        c.refreshThenStartNfcPairing(nfcCard())
        c.back()
        assertEquals(PairingStep.Peers, c.current)
        assertEquals(1, nfc.disarms)
        assertNull(nfc.armed)
        nfc.outcome(SapPairingDriver.Outcome.CardMismatch, null)
        assertEquals(PairingStep.Peers, c.current)
        assertNull(c.lastError)
        assertNull(c.lastNotice)
        c.toPeers()
        assertEquals("a disarmed card is not disarmed again", 1, nfc.disarms)
    }

    @Test
    fun `a pairing whose confirm began before the user left is said, not dropped`() {
        val nfc = FakeNfcArming()
        val dir = FakeDirectory()
        val c = nfcController(nfc, dir)
        c.refreshThenStartNfcPairing(nfcCard())
        c.back()
        dir.records += record(pairedFill) // the confirm recorded it as the user tapped Cancel
        nfc.outcome(SapPairingDriver.Outcome.Paired("fp"), pairedStatic())
        assertEquals(PairingStep.Peers, c.current)
        assertEquals(UiMessage.of(R.string.pairing_nfc_paired_hint), c.lastNotice)
        assertEquals("the list shows the desktop it recorded", 1, c.peers.size)
    }

    @Test
    fun `an NFC pairing that faulted returns to the roster and says what failed`() {
        val nfc = FakeNfcArming()
        val c = nfcController(nfc)
        c.refreshThenStartNfcPairing(nfcCard())
        val boom = IllegalStateException("the roster write failed")
        nfc.onEnd!!(NfcPairingEnd.Fault(boom))
        assertEquals(PairingStep.Peers, c.current)
        assertEquals(
            UiMessage.ofRefusal(boom, R.string.pairing_failed_with, "IllegalStateException"),
            c.lastError,
        )
        assertEquals("the card was already disarmed by its own end", 0, nfc.disarms)
    }

    @Test
    fun `the NFC sync hint goes once a sync with that desktop lands, and stays for another desktop's`() {
        val nfc = FakeNfcArming()
        val dir = FakeDirectory(listOf(record(pairedFill, lastSeen = 100L), record(0x42, lastSeen = 100L)))
        val c = nfcController(nfc, dir)
        c.refreshThenStartNfcPairing(nfcCard())
        nfc.outcome(SapPairingDriver.Outcome.Paired("fp"), pairedStatic())
        c.toggleGrant("bbbb0000bbbb0001")
        c.commitNfcGrant()
        val hint = UiMessage.of(R.string.pairing_nfc_paired_hint)
        assertEquals(hint, c.lastNotice)
        c.reloadQuietly() // a write that did not touch it
        assertEquals(hint, c.lastNotice)
        dir.records[1] = record(0x42, lastSeen = 200L) // another desktop synced
        c.reloadQuietly()
        assertEquals(hint, c.lastNotice)
        val i = dir.records.indexOfFirst { it.staticPub.contentEquals(pairedStatic()) }
        dir.records[i] = record(pairedFill, bound = setOf("bbbb0000bbbb0001"), lastSeen = 300L)
        c.reloadQuietly()
        assertNull("the hinted desktop synced", c.lastNotice)
    }

    @Test
    fun `an NFC grant writes the wallets and returns to the roster, saying how the sync starts`() {
        val nfc = FakeNfcArming()
        val dir = FakeDirectory(listOf(record(pairedFill)))
        val c = nfcController(nfc, dir)
        c.refreshThenStartNfcPairing(nfcCard())
        nfc.outcome(SapPairingDriver.Outcome.Paired("fp"), pairedStatic())
        c.toggleGrant("bbbb0000bbbb0001")
        c.commitNfcGrant()
        assertEquals(setOf("bbbb0000bbbb0001"), dir.bindingWrites.single().second)
        assertEquals(PairingStep.Peers, c.current)
        assertEquals(UiMessage.of(R.string.pairing_nfc_paired_hint), c.lastNotice)
    }

    // === Whether the desktop just paired replaces one paired before ===========================================

    /** The NFC route's confirmed pairing of [pairedStatic], landing on its Grant step over [dir]. */
    private fun pairedOver(dir: FakeDirectory): PairingController {
        val nfc = FakeNfcArming()
        val c = nfcController(nfc, dir)
        c.refreshThenStartNfcPairing(nfcCard())
        nfc.outcome(SapPairingDriver.Outcome.Paired("fp"), pairedStatic())
        assertEquals(grantStep(), c.current)
        return c
    }

    private fun peerOf(c: PairingController, fill: Int) =
        c.peers.single { it.staticPub.contentEquals(record(fill).staticPub) }

    @Test
    fun `the replace offer comes only when other desktops are paired`() {
        val alone = pairedOver(FakeDirectory(listOf(record(pairedFill))))
        assertTrue("nothing to replace with the new desktop alone", alone.replaceCandidates.isEmpty())

        val c = pairedOver(FakeDirectory(listOf(record(1), record(pairedFill))))
        assertEquals(listOf(peerOf(c, 1)), c.replaceCandidates)
    }

    @Test
    fun `the replace offer never names the desktop just paired, and choosing it removes nothing`() {
        val dir = FakeDirectory(listOf(record(1), record(pairedFill), record(2)))
        val c = pairedOver(dir)

        assertEquals(2, c.replaceCandidates.size)
        assertFalse(c.replaceCandidates.any { it.staticPub.contentEquals(pairedStatic()) })

        c.replaceWith(peerOf(c, pairedFill))
        assertEquals(3, dir.records.size)
        assertTrue(dir.forgotten.isEmpty())
        assertEquals("the question stays open", 2, c.replaceCandidates.size)
        assertNull("the desktop just paired is not gone, so nothing is said", c.lastError)
    }

    @Test
    fun `a confirm on a desktop removed elsewhere meanwhile says it is already removed`() {
        val dir = FakeDirectory(listOf(record(1), record(pairedFill)))
        val c = pairedOver(dir)
        val gone = peerOf(c, 1)
        dir.records.removeAll { it.staticPub.contentEquals(gone.staticPub) }
        c.reloadQuietly()
        assertTrue("the quiet reload dropped the row", c.replaceCandidates.isEmpty())

        c.replaceWith(gone)

        assertEquals(UiMessage.of(R.string.pairing_desktop_already_removed), c.lastError)
        assertTrue(dir.forgotten.isEmpty())
        assertEquals(grantStep(), c.current)
    }

    @Test
    fun `choosing a replaced desktop removes exactly that record and stays on the grant step`() {
        val dir = FakeDirectory(listOf(record(1), record(pairedFill), record(2)))
        val c = pairedOver(dir)

        c.replaceWith(peerOf(c, 1))

        assertEquals(1, dir.forgotten.size)
        assertArrayEquals(record(1).staticPub, dir.forgotten.single())
        assertEquals(listOf(pairedFill, 2), dir.records.map { it.staticPub[0].toInt() })
        assertEquals("the grant step stays", grantStep(), c.current)
        assertEquals(UiMessage.of(R.string.pairing_replace_unpaired, "desktop-1"), c.lastNotice)
        assertNull(c.lastError)
        assertTrue("the question is answered", c.replaceCandidates.isEmpty())
    }

    @Test
    fun `keep all removes nothing and answers the question`() {
        val dir = FakeDirectory(listOf(record(1), record(pairedFill)))
        val c = pairedOver(dir)

        c.keepAll()

        assertEquals(2, dir.records.size)
        assertTrue(dir.forgotten.isEmpty())
        assertTrue(c.replaceCandidates.isEmpty())
        c.replaceWith(peerOf(c, 1))
        assertTrue("an answered question removes nothing", dir.forgotten.isEmpty())
        assertEquals(grantStep(), c.current)
    }

    @Test
    fun `keep all tapped while the grant is being written does nothing`() {
        val dir = FakeDirectory(listOf(record(1), record(pairedFill)))
        val c = pairedOver(dir)
        val gate = CompletableDeferred<Unit>()
        dir.gate = gate
        c.toggleGrant("bbbb0000bbbb0001")
        c.commitGrant {}

        c.keepAll()
        assertEquals("the question stays open while busy", 1, c.replaceCandidates.size)
        gate.complete(Unit)
        assertEquals(1, c.replaceCandidates.size)
    }

    @Test
    fun `a refused replace keeps the record and the question`() {
        val dir = FakeDirectory(listOf(record(1), record(pairedFill)))
        val c = pairedOver(dir)
        val refusal = UiMessage.of(R.string.pairing_link_open_no_roster_edit)
        dir.forgetFailWith = LinkRefused(refusal)

        c.replaceWith(peerOf(c, 1))

        assertEquals(refusal, c.lastError)
        assertEquals(2, dir.records.size)
        assertEquals("the question stays open", listOf(peerOf(c, 1)), c.replaceCandidates)
        assertEquals(grantStep(), c.current)
        assertFalse(c.busy)
    }

    @Test
    fun `a double tap on replace unpairs one desktop`() {
        val dir = FakeDirectory(listOf(record(1), record(pairedFill), record(2)))
        val c = pairedOver(dir)
        val gate = CompletableDeferred<Unit>()
        dir.forgetGate = gate
        val first = peerOf(c, 1)
        val second = peerOf(c, 2)

        c.replaceWith(first)
        c.replaceWith(second)
        gate.complete(Unit)
        c.replaceWith(second)

        assertEquals(1, dir.forgotten.size)
        assertArrayEquals(first.staticPub, dir.forgotten.single())
        assertTrue(dir.records.any { it.staticPub.contentEquals(second.staticPub) })
    }

    @Test
    fun `a replace tapped while the grant is being written does nothing and keeps the question`() {
        val dir = FakeDirectory(listOf(record(1), record(pairedFill)))
        val c = pairedOver(dir)
        val gate = CompletableDeferred<Unit>()
        dir.gate = gate
        c.toggleGrant("bbbb0000bbbb0001")
        c.commitGrant {}

        c.replaceWith(peerOf(c, 1))
        gate.complete(Unit)

        assertTrue(dir.forgotten.isEmpty())
        assertEquals("the question stays open", 1, c.replaceCandidates.size)
    }

    @Test
    fun `the next pairing asks again`() {
        val nfc = FakeNfcArming()
        val dir = FakeDirectory(listOf(record(1), record(pairedFill)))
        val c = nfcController(nfc, dir)
        c.refreshThenStartNfcPairing(nfcCard())
        nfc.outcome(SapPairingDriver.Outcome.Paired("fp"), pairedStatic())
        c.keepAll()
        c.skipGrant()

        c.refreshThenStartNfcPairing(nfcCard())
        nfc.outcome(SapPairingDriver.Outcome.Paired("fp"), pairedStatic())

        assertEquals(grantStep(), c.current)
        assertEquals(1, c.replaceCandidates.size)
    }

    @Test
    fun `a replace leaves the grant choice for the new desktop as it was`() {
        val dir = FakeDirectory(listOf(record(1), record(pairedFill)))
        val c = pairedOver(dir)
        c.toggleGrant("bbbb0000bbbb0001")

        c.replaceWith(peerOf(c, 1))
        assertEquals(listOf("bbbb0000bbbb0001"), c.grantSelection.toList())

        var handedOn: ByteArray? = null
        c.commitGrant { handedOn = it }
        val (static, wallets, _) = dir.bindingWrites.single()
        assertArrayEquals(pairedStatic(), static)
        assertEquals(setOf("bbbb0000bbbb0001"), wallets)
        assertArrayEquals(pairedStatic(), handedOn)
    }

    @Test
    fun `the grant writes the ticked wallets against the FULL static and then hands on`() {
        val dir = FakeDirectory(listOf(record(pairedFill)))
        val c = controller(dir)
        c.goTo(grantStep())
        c.toggleGrant("bbbb0000bbbb0001")

        var handedOn: ByteArray? = null
        c.commitGrant { handedOn = it }

        assertEquals(1, dir.bindingWrites.size)
        val (static, wallets, pro) = dir.bindingWrites[0]
        // Keyed on the whole 32-byte identity, never the grindable display fingerprint.
        assertArrayEquals(pairedStatic(), static)
        assertEquals(setOf("bbbb0000bbbb0001"), wallets)
        assertFalse("a grant is about wallets; pro consent is its own decision", pro)
        assertArrayEquals("the continuation is handed the same static it wrote", pairedStatic(), handedOn)
    }

    @Test
    fun `the grant carries the peer's replay floor forward`() {
        // A write that dropped the floor would silently re-open the cross-session replay window.
        val dir = FakeDirectory(listOf(record(pairedFill)))
        val c = controller(dir)
        c.goTo(grantStep())
        c.toggleGrant("bbbb0000bbbb0001")
        c.commitGrant {}
        assertEquals(7uL, dir.records.single().counter)
    }

    @Test
    fun `an empty grant writes but does NOT hand on to a sync`() {
        // A sync with nothing shared is guaranteed to fail "grant at least one wallet on the device" — a
        // worse dead end than the screen the user is already on.
        val dir = FakeDirectory(listOf(record(pairedFill, bound = setOf("bbbb0000bbbb0001"))))
        val c = controller(dir)
        c.goTo(grantStep())

        var handedOn = false
        c.commitGrant { handedOn = true }

        assertEquals("the empty ACL is still written", setOf<String>(), dir.bindingWrites.single().second)
        assertFalse("...and nothing is handed on", handedOn)
    }

    @Test
    fun `a wallet deleted while the choice is open is not shared, the others are, and the roster says so`() {
        val dir = FakeDirectory(listOf(record(pairedFill)))
        dir.held = WalletStore::staying
        val c = controller(dir)
        c.goTo(grantStep())
        c.toggleGrant("bbbb0000bbbb0001")
        c.toggleGrant("bbbb0000bbbb0002")
        WalletStore.remove("bbbb0000bbbb0001")

        var handedOn = false
        c.commitGrant { handedOn = true }

        assertEquals(setOf("bbbb0000bbbb0002"), dir.records.single().boundWallets)
        assertFalse("a sync would cover the words", handedOn)
        assertEquals("the wallet choice cannot be left as if nothing were shared", PairingStep.Peers, c.current)
        assertEquals(UiMessage.of(R.string.pairing_wallet_already_removed), c.lastError)
    }

    @Test
    fun `a ticked wallet whose delete is running is not shared, and the roster says so`() {
        val dir = FakeDirectory(listOf(record(pairedFill)))
        dir.held = WalletStore::staying
        val c = controller(dir)
        c.goTo(grantStep())
        c.toggleGrant("bbbb0000bbbb0001")
        c.toggleGrant("bbbb0000bbbb0002")

        WalletStore.beginLeaving("bbbb0000bbbb0001")
        c.commitGrant {}
        WalletStore.endLeaving("bbbb0000bbbb0001")

        assertEquals(setOf("bbbb0000bbbb0002"), dir.records.single().boundWallets)
        assertEquals(UiMessage.of(R.string.pairing_wallet_already_removed), c.lastError)
    }

    @Test
    fun `a choice whose only wallet was deleted shares nothing, says so and starts no sync`() {
        val dir = FakeDirectory(listOf(record(pairedFill)))
        dir.held = WalletStore::staying
        val c = controller(dir)
        c.goTo(grantStep())
        c.toggleGrant("bbbb0000bbbb0001")
        WalletStore.remove("bbbb0000bbbb0001")

        var handedOn = false
        c.commitGrant { handedOn = true }

        assertTrue(dir.records.single().boundWallets.isEmpty())
        assertFalse(handedOn)
        assertEquals(UiMessage.of(R.string.pairing_wallet_already_removed), c.lastError)
    }

    @Test
    fun `a wallet unticked before a second try is taken off again`() {
        val dir = FakeDirectory(listOf(record(pairedFill, bound = setOf("bbbb0000bbbb0001"))))
        val c = controller(dir)
        c.goTo(grantStep())
        c.toggleGrant("bbbb0000bbbb0002")
        c.commitGrant {}
        assertEquals(setOf("bbbb0000bbbb0002"), dir.records.single().boundWallets)
    }

    @Test
    fun `a grant for a desktop that is gone reports it and hands nothing on`() {
        val dir = FakeDirectory() // the roster no longer holds it
        val c = controller(dir)
        c.goTo(grantStep())
        c.toggleGrant("bbbb0000bbbb0001")

        var handedOn = false
        c.commitGrant { handedOn = true }

        assertFalse("a write that landed nowhere must not start a sync", handedOn)
        assertNotNull(c.lastError)
    }

    @Test
    fun `toggling is local until the grant is committed`() {
        val dir = FakeDirectory(listOf(record(pairedFill)))
        val c = controller(dir)
        c.goTo(grantStep())
        c.toggleGrant("bbbb0000bbbb0001")
        c.toggleGrant("bbbb0000bbbb0002")
        c.toggleGrant("bbbb0000bbbb0001") // off again
        assertEquals(listOf("bbbb0000bbbb0002"), c.grantSelection.toList())
        assertTrue("nothing reaches the roster before the commit", dir.bindingWrites.isEmpty())
    }

    @Test
    fun `skipping the grant leaves the peer paired with no access`() {
        val dir = FakeDirectory(listOf(record(pairedFill)))
        val c = controller(dir)
        c.goTo(grantStep())
        c.toggleGrant("bbbb0000bbbb0001")
        c.skipGrant()
        assertEquals(PairingStep.Peers, c.current)
        assertTrue("skipping writes NOTHING", dir.bindingWrites.isEmpty())
        assertTrue(c.grantSelection.isEmpty())
    }

    @Test
    fun `the grant target is read from the step, so it cannot disagree with the screen`() {
        val c = controller(FakeDirectory(listOf(record(pairedFill))))
        assertNull("no target outside the grant step", c.grantTarget)
        c.goTo(grantStep())
        assertArrayEquals(pairedStatic(), c.grantTarget)
        c.skipGrant()
        assertNull(c.grantTarget)
    }

    @Test
    fun `a save tried again says what its outcome leaves unsaid, and nothing more`() {
        val paired = SapPairingDriver.Outcome.Paired("id")
        val nothing = SapPairingDriver.Outcome.NotAtCompareStep
        assertEquals(
            "a retry with nothing to save says so",
            UiMessage.of(R.string.pairing_outcome_nothing_to_confirm),
            PairingController.retryLine(nothing, desktopConnected = true),
        )
        assertEquals(
            "a record that landed after its desktop left asks for a look under Devices",
            UiMessage.of(R.string.pairing_retry_saved_desktop_left),
            PairingController.retryLine(paired, desktopConnected = false),
        )
        assertNull("a record that landed with its desktop on the link", PairingController.retryLine(paired, true))
        assertNull(
            "a failure is the confirm's own to say",
            PairingController.retryLine(SapPairingDriver.Outcome.NotConfirmed, desktopConnected = false),
        )
    }

    @Test
    fun `leaving a flow that never took the slot releases nothing`() {
        // The release is scoped to the driver this wizard was granted. This one never opened a pairing, so its
        // dispose must not release anything: that could close a successor's fresh session.
        val slot = RecordingSlot()
        val c = PairingController(
            DeviceWalletRegistry(), FakeDirectory(), scope,
            sessions = SapSessionManager(ThrowingGate),
            slotRelease = slot,
        )
        c.releaseOnDispose()
        assertTrue("nothing owned, so nothing released", slot.released.isEmpty())
        assertTrue("...and nothing promised either", slot.handoffs.isEmpty())
    }

    @Test
    fun `a refused QR pairing start reports the failure and wedges nothing`() {
        // The gate throws inside startPairing (no identity in a unit test). The refusal must surface on
        // lastError, leave the flow where it was, take no slot, and leave nothing for dispose to release —
        // a throw that left half-taken state here would strand the single slot for the process's life.
        val slot = RecordingSlot()
        val manager = SapSessionManager(ThrowingGate)
        val c = PairingController(
            DeviceWalletRegistry(), FakeDirectory(), scope,
            sessions = manager,
            appPassword = { "pw".toCharArray() },
            slotRelease = slot,
        )
        c.refreshThenStartQrPairing()
        assertNotNull("the gate's refusal reaches the screen", c.lastError)
        assertNull("no live QR pairing was created", c.qr)
        assertEquals("the flow stays where it was", PairingStep.Peers, c.current)
        assertTrue("the slot is untouched", kotlinx.coroutines.runBlocking { manager.isIdle() })
        c.releaseOnDispose()
        assertTrue("and there is nothing for the dispose to release", slot.released.isEmpty())
    }

    /** A gate that refuses to open anything: the slot manager exists here only to enable the release path. */
    private object ThrowingGate : app.airnox.vault.device.DeviceGate {
        override suspend fun openSession(
            appPassword: CharArray,
            connectedStatic: ByteArray,
            transport: app.airnox.vault.transport.SapSession.Transport,
            schemaMin: Int,
            schemaMax: Int,
            maxFramePayload: Int,
            maxMessageSize: Int,
        ) = throw UnsupportedOperationException("no endpoints in a unit test")

        override suspend fun openPairingSession(
            appPassword: CharArray,
            transport: SapPairingSession.Transport,
            maxFramePayload: Int,
            maxMessageSize: Int,
            card: app.airnox.vault.transport.HostCardUri.HostCard?,
        ) = throw UnsupportedOperationException("no endpoints in a unit test")

        override suspend fun recordPairedPeer(
            staticPub: ByteArray,
            name: String,
            transport: SapPairingSession.Transport,
        ) = throw UnsupportedOperationException("no endpoints in a unit test")

        override suspend fun persistPeerCounter(connectedStatic: ByteArray, counter: ULong): Boolean = true
        override suspend fun removePeer(connectedStatic: ByteArray): Boolean = false
        override suspend fun nameDesktop(connectedStatic: ByteArray, advertisedModel: String): Boolean = false
        override suspend fun unbindWallet(connectedStatic: ByteArray, walletId: String): Boolean = false
    }
}
