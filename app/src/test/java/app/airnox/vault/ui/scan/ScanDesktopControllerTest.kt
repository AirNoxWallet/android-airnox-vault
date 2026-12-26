package app.airnox.vault.ui.scan

import app.airnox.vault.device.SessionParams
import app.airnox.vault.device.StaticHex
import app.airnox.vault.transport.HostCardUri
import app.airnox.vault.transport.HostHelloUri
import app.airnox.vault.transport.NativePeerStore
import app.airnox.vault.transport.NfcReadiness
import app.airnox.vault.transport.RadioReadiness
import app.airnox.vault.transport.SapPairingSession
import java.util.Base64
import kotlinx.coroutines.CancellationException
import app.airnox.vault.text.LinkRefused
import app.airnox.vault.R
import app.airnox.vault.text.UiMessage
import app.airnox.vault.wallet.ScannedContact
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The scan-desktop state machine over fake derivations. The hello echoes the scanned card's token, a known
 * desktop gets this phone's own static and an unknown one the pair-me shape, and every failure names itself. */
class ScanDesktopControllerTest {

    private val deskStatic = ByteArray(32) { (0x40 + it).toByte() }
    private val ownStatic = ByteArray(32) { (0x80 + it).toByte() }
    private val cardToken = ByteArray(16) { (0xa0 + it).toByte() }

    private val knownTag = "00000000-0000-4000-8000-000000000000"
    private val unpairedTag = "11111111-1111-4111-9111-111111111111"

    private fun b64(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    private fun card(
        pk: ByteArray = deskStatic,
        token: ByteArray = cardToken,
        tr: String = "ble,qr",
    ): String = "airnox-vault://host?v=1&pk=${b64(pk)}&t=${b64(token)}&tr=$tr"

    private fun pairedDesk(name: String = "study desktop") = NativePeerStore.Peer(
        staticPub = deskStatic.copyOf(), // the roster's OWN instance — resolution must be by content
        name = name,
        boundWallets = emptySet(),
        proAllowed = false,
        lastSeen = 1_700_000_000L,
        transport = SapPairingSession.Transport.QR,
        counter = null,
    )

    /** A controller over fakes, capturing what the derivations were asked for. */
    private class Rig(
        peers: List<NativePeerStore.Peer> = emptyList(),
        own: ByteArray? = ByteArray(32) { (0x80 + it).toByte() },
        peersThrow: Throwable? = null,
        ownThrow: Throwable? = null,
        radio: RadioReadiness = RadioReadiness.USABLE,
        nfc: NfcReadiness = NfcReadiness.ON,
        val hold: ScanAnswerHold = ScanAnswerHold(),
        sapFrame: (ByteArray) -> Boolean = { false },
        contact: (String) -> ScannedContact? = { null },
    ) {
        /** The raw reads the frame check was asked about. */
        val framesChecked = mutableListOf<ByteArray>()
        /** The radio as the controller's probe reads it; a test moves it by hand. */
        var radioNow: RadioReadiness = radio

        /** This phone's NFC as the controller's probe reads it, and how often it was read. */
        var nfcNow: NfcReadiness = nfc
        var nfcReads = 0
        var rosterReads = 0
        var knownTokenSeen: ByteArray? = null
        var knownStaticSeen: ByteArray? = null
        var unpairedTokenSeen: ByteArray? = null

        val controller = ScanDesktopController(
            peers = { rosterReads++; peersThrow?.let { throw it } ?: peers },
            ownStaticPub = { ownThrow?.let { throw it }; own },
            deriveKnownTag = { token, staticPub ->
                knownTokenSeen = token
                knownStaticSeen = staticPub
                "00000000-0000-4000-8000-000000000000"
            },
            deriveUnpairedTag = { token ->
                unpairedTokenSeen = token
                "11111111-1111-4111-9111-111111111111"
            },
            bleReadiness = { radioNow },
            nfcReadiness = { nfcReads++; nfcNow },
            hold = hold,
            isSapFrame = { bytes -> framesChecked += bytes; sapFrame(bytes) },
            contactOf = { text -> contact(text) },
        )
    }

    @Test
    fun foreignTextIsIgnoredAndTheCameraStaysUp() = runBlocking {
        val rig = Rig()
        rig.controller.accept("WIFI:S:cafe;T:WPA;P:pass;;")
        rig.controller.accept("airnox-vault://hello?v=1&t=${b64(cardToken)}&tag=$knownTag") // OUR hello, not a card
        rig.controller.accept("not even a uri")
        assertEquals(ScanDesktopController.Stage.Scanning, rig.controller.stage)
        assertNull(rig.knownTokenSeen)
        assertNull(rig.unpairedTokenSeen)
    }

    @Test
    fun anUnknownHostRoutesToPairingWithTheUnpairedTag() = runBlocking {
        val rig = Rig(peers = emptyList())
        rig.controller.accept(card())
        val stage = rig.controller.stage as ScanDesktopController.Stage.Showing
        assertNull(stage.knownHex)
        assertNull(stage.knownName)
        assertEquals(HostHelloUri.build(cardToken, unpairedTag), stage.helloUri)
        // The hello ECHOES the scanned card's token — the desktop routes nothing for any other.
        assertTrue(cardToken.contentEquals(rig.unpairedTokenSeen))
        assertNull(rig.knownTokenSeen)
    }

    @Test
    fun aKnownHostRoutesToSyncWithTheTagOverThisPhonesOwnStatic() = runBlocking {
        val rig = Rig(peers = listOf(pairedDesk()), own = ownStatic)
        rig.controller.accept(card()) // pk arrives as a FRESH array out of the URI, never the roster's
        val stage = rig.controller.stage as ScanDesktopController.Stage.Showing
        assertEquals(StaticHex.encode(deskStatic), stage.knownHex)
        assertEquals("study desktop", stage.knownName)
        assertEquals(HostHelloUri.build(cardToken, knownTag), stage.helloUri)
        assertTrue(cardToken.contentEquals(rig.knownTokenSeen))
        assertTrue(ownStatic.contentEquals(rig.knownStaticSeen))
        assertNull(rig.unpairedTokenSeen)
    }

    @Test
    fun theFirstCardLatchesTheMachine() = runBlocking {
        val rig = Rig(peers = emptyList())
        rig.controller.accept(card())
        val shown = rig.controller.stage
        // A second card — different token, different desktop — must not swap the answer mid-show.
        rig.controller.accept(card(pk = ByteArray(32) { 9 }, token = ByteArray(16) { 3 }))
        assertEquals(shown, rig.controller.stage)
        assertTrue(cardToken.contentEquals(rig.unpairedTokenSeen)) // still the FIRST card's token
    }

    @Test
    fun resetRearmsTheCameraAndAnswersAFreshCardAfresh() = runBlocking {
        val rig = Rig(peers = emptyList())
        rig.controller.accept(card())
        rig.controller.reset()
        assertEquals(ScanDesktopController.Stage.Scanning, rig.controller.stage)
        val reMinted = ByteArray(16) { 7 }
        rig.controller.accept(card(token = reMinted))
        val stage = rig.controller.stage as ScanDesktopController.Stage.Showing
        assertEquals(HostHelloUri.build(reMinted, unpairedTag), stage.helloUri)
        assertTrue(reMinted.contentEquals(rig.unpairedTokenSeen)) // the NEW token, not a stale echo
    }

    @Test
    fun aCardOfferingNoUsableLinkFailsInsteadOfRouting() = runBlocking {
        // Link-less (only a link this parser does not speak): nothing this entry can ride — refuse loudly, before
        // any derivation.
        val rig = Rig(peers = emptyList())
        rig.controller.accept(card(tr = "usb"))
        val stage = rig.controller.stage as ScanDesktopController.Stage.Failed
        assertEquals(ScanDesktopController.NO_USABLE_LINK, stage.message)
        assertNull(rig.unpairedTokenSeen) // refused before any derivation
        // And the failure latches like a show does — a card decoding at camera cadence must not repaint.
        rig.controller.accept(card())
        assertTrue(rig.controller.stage is ScanDesktopController.Stage.Failed)
    }

    @Test
    fun aBleOnlyCardRoutesAnUnknownHostToTheAdvertisedPairing() = runBlocking {
        // The BLE answer is the advertisement: no symbol, and both shapes derived under the card's token.
        val rig = Rig(peers = emptyList())
        rig.controller.accept(card(tr = "ble"))
        val stage = rig.controller.stage as ScanDesktopController.Stage.BleRouting
        assertNull(stage.knownHex)
        assertNull(stage.knownName)
        assertEquals(unpairedTag, stage.pairUuid)
        assertEquals(knownTag, stage.sessionUuid)
        assertTrue(cardToken.contentEquals(rig.unpairedTokenSeen))
        assertTrue(cardToken.contentEquals(rig.knownTokenSeen)) // the session shape: THIS token…
        assertTrue(ownStatic.contentEquals(rig.knownStaticSeen)) // …over THIS phone's own static
    }

    @Test
    fun aBleOnlyCardRoutesAKnownHostToTheAdvertisedSession() = runBlocking {
        val rig = Rig(peers = listOf(pairedDesk()))
        rig.controller.accept(card(tr = "ble"))
        val stage = rig.controller.stage as ScanDesktopController.Stage.BleRouting
        assertEquals(StaticHex.encode(deskStatic), stage.knownHex)
        assertEquals("study desktop", stage.knownName)
        assertEquals(knownTag, stage.sessionUuid)
    }

    @Test
    fun aBleOnlyCardIsRefusedBeforeAnythingElseWhenTheRadioIsUnusable() = runBlocking {
        // The radio is probed first, before the roster (which throws here, to prove the order) and before any
        // derivation, and the refusal names the way forward.
        val rig = Rig(
            peersThrow = IllegalStateException("roster must not be read"),
            radio = RadioReadiness.OFF,
        )
        rig.controller.accept(card(tr = "ble"))
        val stage = rig.controller.stage as ScanDesktopController.Stage.BluetoothOff
        assertEquals(ScanDesktopController.BLE_OFF, stage.message)
        assertNull(rig.unpairedTokenSeen)
        assertNull(rig.knownTokenSeen)
        // Back still returns to the camera, and a usable radio (switched on meanwhile) then routes as before.
        rig.controller.reset()
        assertEquals(ScanDesktopController.Stage.Scanning, rig.controller.stage)
        val absent = Rig(radio = RadioReadiness.ABSENT)
        absent.controller.accept(card(tr = "ble"))
        assertEquals(
            ScanDesktopController.BLE_ABSENT,
            (absent.controller.stage as ScanDesktopController.Stage.Failed).message,
        )
    }

    // ---- Bluetooth off, then on: the same card, answered as if the radio had been on ----

    @Test
    fun aRadioSwitchedOnAnswersTheSameCardWithNoSecondScan() = runBlocking {
        // The unknown route: the pair-me shape AND the session shape, both derived from the card that was
        // scanned while the radio was off — not from anything read later.
        val rig = Rig(peers = emptyList(), radio = RadioReadiness.OFF)
        rig.controller.accept(card(tr = "ble"))
        assertTrue(rig.controller.stage is ScanDesktopController.Stage.BluetoothOff)
        assertEquals("nothing is read while the radio is off", 0, rig.rosterReads)

        rig.radioNow = RadioReadiness.USABLE
        rig.controller.bluetoothReturned()
        val stage = rig.controller.stage as ScanDesktopController.Stage.BleRouting
        assertNull(stage.knownHex)
        assertEquals(unpairedTag, stage.pairUuid)
        assertEquals(knownTag, stage.sessionUuid)
        assertArrayEquals(cardToken, rig.unpairedTokenSeen)
        assertArrayEquals(cardToken, rig.knownTokenSeen)
        assertArrayEquals(ownStatic, rig.knownStaticSeen)
    }

    @Test
    fun aRadioSwitchedOnRoutesAKnownDesktopToItsSession() = runBlocking {
        val rig = Rig(peers = listOf(pairedDesk()), radio = RadioReadiness.OFF)
        rig.controller.accept(card(tr = "ble"))
        rig.radioNow = RadioReadiness.USABLE
        rig.controller.bluetoothReturned()
        val stage = rig.controller.stage as ScanDesktopController.Stage.BleRouting
        assertEquals(StaticHex.encode(deskStatic), stage.knownHex)
        assertEquals("study desktop", stage.knownName)
        val synced = mutableListOf<String>()
        rig.controller.continueBleRoute(
            onSyncWithBle = { hex, _, _, _ -> synced += hex },
            onPairNewBle = { _, _ -> error("a paired desktop must not be sent to pairing") },
        )
        assertEquals(listOf(StaticHex.encode(deskStatic)), synced)
    }

    @Test
    fun aRadioStillOffMovesNothing() = runBlocking {
        val rig = Rig(peers = emptyList(), radio = RadioReadiness.OFF)
        rig.controller.accept(card(tr = "ble"))
        val parked = rig.controller.stage
        rig.controller.bluetoothReturned()
        assertEquals(parked, rig.controller.stage)
        assertEquals(0, rig.rosterReads)
        assertNull(rig.unpairedTokenSeen)
        assertNull(rig.knownTokenSeen)
    }

    @Test
    fun aRadioThatCameOnWithoutAnAdvertiserIsRefusedWithScanAgain() = runBlocking {
        // On, but the stack cannot advertise: nothing to enable any more, so the ordinary refusal — the one
        // with "Scan again" — and no derivation.
        val rig = Rig(peers = emptyList(), radio = RadioReadiness.OFF)
        rig.controller.accept(card(tr = "ble"))
        rig.radioNow = RadioReadiness.NO_ADVERTISER
        rig.controller.bluetoothReturned()
        val stage = rig.controller.stage as ScanDesktopController.Stage.Failed
        assertEquals(ScanDesktopController.BLE_NO_ADVERTISER, stage.message)
        assertNull(rig.unpairedTokenSeen)
    }

    @Test
    fun onlyAnOffRadioParksTheCard() = runBlocking {
        // The other two radio refusals have nothing to enable: they stay refusals, with "Scan again".
        for ((radio, line) in listOf(
            RadioReadiness.ABSENT to ScanDesktopController.BLE_ABSENT,
            RadioReadiness.NO_ADVERTISER to ScanDesktopController.BLE_NO_ADVERTISER,
        )) {
            val rig = Rig(peers = emptyList(), radio = radio)
            rig.controller.accept(card(tr = "ble"))
            val stage = rig.controller.stage as? ScanDesktopController.Stage.Failed
            assertEquals("$radio", line, stage?.message)
        }
    }

    @Test
    fun theReturnOfTheRadioIsInertAnywhereButOnAParkedCard() = runBlocking {
        val scanning = Rig(peers = emptyList())
        scanning.controller.bluetoothReturned()
        assertEquals(ScanDesktopController.Stage.Scanning, scanning.controller.stage)

        val refused = Rig(peers = emptyList())
        refused.controller.accept(card(tr = "nfc"))
        val failed = refused.controller.stage
        refused.controller.bluetoothReturned()
        assertEquals(failed, refused.controller.stage)

        // Back to the camera from a parked card drops the card with it: a radio switched on afterwards answers
        // nothing, and the next card is scanned afresh.
        val parked = Rig(peers = emptyList(), radio = RadioReadiness.OFF)
        parked.controller.accept(card(tr = "ble"))
        parked.controller.reset()
        parked.radioNow = RadioReadiness.USABLE
        parked.controller.bluetoothReturned()
        assertEquals(ScanDesktopController.Stage.Scanning, parked.controller.stage)
        assertNull(parked.unpairedTokenSeen)
    }

    @Test
    fun aCardOfferingQrIgnoresTheRadioProbe() = runBlocking {
        // QR wins when both are offered, and a QR route needs no radio: a phone with Bluetooth off must
        // still be able to answer a card that offers QR, and a QR-only card must never even ask.
        val both = Rig(radio = RadioReadiness.OFF)
        both.controller.accept(card(tr = "ble,qr"))
        assertTrue(both.controller.stage is ScanDesktopController.Stage.Showing)
        var asked = false
        val qrOnly = ScanDesktopController(
            peers = { emptyList() },
            ownStaticPub = { ByteArray(32) },
            deriveKnownTag = { _, _ -> error("unused") },
            deriveUnpairedTag = { _ -> "11111111-1111-4111-9111-111111111111" },
            bleReadiness = { asked = true; RadioReadiness.OFF },
        )
        qrOnly.accept(card(tr = "qr"))
        assertTrue(qrOnly.stage is ScanDesktopController.Stage.Showing)
        assertFalse(asked)
    }

    @Test
    fun aCardOfferingBothLinksTakesTheQrPath() = runBlocking {
        // Pinned so a wider card cannot silently change the route: the phone is standing at a screen
        // either way, and the hello answers on the exact panel the desktop is watching.
        val rig = Rig(peers = emptyList())
        rig.controller.accept(card(tr = "ble,qr"))
        assertTrue(rig.controller.stage is ScanDesktopController.Stage.Showing)
    }

    @Test
    fun continueBleRouteSendsEachAnswerToItsResponderAndNothingElse() = runBlocking {
        val known = Rig(peers = listOf(pairedDesk()))
        known.controller.accept(card(tr = "ble"))
        val synced = mutableListOf<Triple<String, String, String>>()
        val paired = mutableListOf<String>()
        known.controller.continueBleRoute(
            onSyncWithBle = { hex, uuid, pair, _ -> synced += Triple(hex, uuid, pair) },
            onPairNewBle = { pair, _ -> paired += pair },
        )
        // The known route carries the pair-me shape too, for the offer to pair again.
        assertEquals(listOf(Triple(StaticHex.encode(deskStatic), knownTag, unpairedTag)), synced)
        assertTrue(paired.isEmpty())

        val unknown = Rig(peers = emptyList())
        unknown.controller.accept(card(tr = "ble"))
        unknown.controller.continueBleRoute(
            onSyncWithBle = { hex, uuid, pair, _ -> synced += Triple(hex, uuid, pair) },
            onPairNewBle = { pair, _ -> paired += pair },
        )
        assertEquals(1, synced.size) // unchanged
        assertEquals(listOf(unpairedTag), paired)

        // Inert off the BLE stage: a QR answer, a failure, or nothing at all routes nothing through here.
        val qr = Rig(peers = emptyList())
        qr.controller.accept(card()) // qr-capable card -> Showing
        val scanning = Rig()
        val failed = Rig(peers = emptyList())
        failed.controller.accept(card(tr = "nfc")) // -> Failed
        for (inert in listOf(qr.controller, scanning.controller, failed.controller)) {
            inert.continueBleRoute(
                onSyncWithBle = { hex, uuid, pair, _ -> synced += Triple(hex, uuid, pair) },
                onPairNewBle = { pair, _ -> paired += pair },
            )
        }
        assertEquals(1, synced.size)
        assertEquals(1, paired.size)
    }

    @Test
    fun anUnreadableRosterFailsLoudOnScreen() = runBlocking {
        val rig = Rig(peersThrow = IllegalStateException("the roster is not bootstrapped"))
        rig.controller.accept(card())
        val stage = rig.controller.stage as ScanDesktopController.Stage.Failed
        // A diagnostic, so our words for what failed rather than its English log line.
        assertEquals(UiMessage.of(R.string.scan_could_not_read_desktops), stage.message)
    }

    @Test
    fun aMissingIdentityFailsLoudOnScreen() = runBlocking {
        val rig = Rig(peers = emptyList(), own = null)
        rig.controller.accept(card())
        val stage = rig.controller.stage as ScanDesktopController.Stage.Failed
        assertEquals(ScanDesktopController.IDENTITY_NOT_READY, stage.message)
    }

    @Test
    fun aSeamThatREFUSESIsShownAsTheRefusalItIs() = runBlocking {
        // The identity seam can refuse rather than fail — a locked app is the case, and the sentence for it is
        // already written.
        val rig = Rig(ownThrow = LinkRefused(SessionParams.LOCKED))
        rig.controller.accept(card())
        val stage = rig.controller.stage as ScanDesktopController.Stage.Failed
        assertEquals(SessionParams.LOCKED, stage.message)
    }

    @Test
    fun aCancellationPropagatesInsteadOfPaintingAnError() {
        // The screen going down cancels the accepting coroutine; that must unwind, not flash Failed. All
        // THREE suspension arms — the roster read, the identity read (the mutex-guarded seam where a
        // relock's cancellation actually lands), and the derivation wrap — rethrow rather than paint.
        val roster = Rig(peersThrow = CancellationException("bye"))
        assertThrows(CancellationException::class.java) {
            runBlocking { roster.controller.accept(card()) }
        }
        assertEquals(ScanDesktopController.Stage.Scanning, roster.controller.stage)

        val identity = Rig(ownThrow = CancellationException("bye"))
        assertThrows(CancellationException::class.java) {
            runBlocking { identity.controller.accept(card()) }
        }
        assertEquals(ScanDesktopController.Stage.Scanning, identity.controller.stage)

        val derivation = ScanDesktopController(
            peers = { emptyList() },
            ownStaticPub = { ByteArray(32) },
            deriveKnownTag = { _, _ -> error("unused") },
            deriveUnpairedTag = { _ -> throw CancellationException("bye") },
        )
        assertThrows(CancellationException::class.java) {
            runBlocking { derivation.accept(card()) }
        }
        assertEquals(ScanDesktopController.Stage.Scanning, derivation.stage)
    }

    @Test
    fun anUnreadableIdentitySeamFailsLoudOnScreen() = runBlocking {
        val rig = Rig(ownThrow = IllegalStateException("no DeviceCoordinator is attached"))
        rig.controller.accept(card())
        val stage = rig.controller.stage as ScanDesktopController.Stage.Failed
        // A diagnostic, so our words for what failed rather than its English log line.
        assertEquals(ScanDesktopController.IDENTITY_NOT_READY, stage.message)
    }

    @Test
    fun continueRouteSendsTheKnownStaticToSyncAndNothingElse() = runBlocking {
        val rig = Rig(peers = listOf(pairedDesk()))
        rig.controller.accept(card())
        val synced = mutableListOf<String>()
        var paired = 0
        rig.controller.continueRoute(onSyncWith = { hex, _ -> synced += hex }, onPairNew = { paired++ })
        // The route-out is the decision this screen exists for: swapped callbacks would loop a paired
        // desktop into re-pairing, or hang a sync against an unknown one (a silent KK drop).
        assertEquals(listOf(StaticHex.encode(deskStatic)), synced)
        assertEquals(0, paired)
    }

    @Test
    fun continueRouteSendsAnUnknownHostToPairingAndNothingElse() = runBlocking {
        val rig = Rig(peers = emptyList())
        rig.controller.accept(card())
        val synced = mutableListOf<String>()
        var paired = 0
        rig.controller.continueRoute(onSyncWith = { hex, _ -> synced += hex }, onPairNew = { paired++ })
        assertTrue(synced.isEmpty())
        assertEquals(1, paired)
    }

    @Test
    fun continueRouteIsInertUnlessAHelloIsOnScreen() = runBlocking {
        var routed = 0
        val scanning = Rig()
        scanning.controller.continueRoute(onSyncWith = { _, _ -> routed++ }, onPairNew = { routed++ })

        val failed = Rig(peers = emptyList())
        failed.controller.accept(card(tr = "usb")) // no usable link -> Failed
        assertTrue(failed.controller.stage is ScanDesktopController.Stage.Failed)
        failed.controller.continueRoute(onSyncWith = { _, _ -> routed++ }, onPairNew = { routed++ })

        // A BLE answer routes through its OWN exit, never this one.
        val ble = Rig(peers = emptyList())
        ble.controller.accept(card(tr = "ble"))
        assertTrue(ble.controller.stage is ScanDesktopController.Stage.BleRouting)
        ble.controller.continueRoute(onSyncWith = { _, _ -> routed++ }, onPairNew = { routed++ })

        // Nor does an NFC answer.
        val nfc = Rig(peers = emptyList())
        nfc.controller.accept(card(tr = "nfc"))
        assertTrue(nfc.controller.stage is ScanDesktopController.Stage.NfcRouting)
        nfc.controller.continueRoute(onSyncWith = { _, _ -> routed++ }, onPairNew = { routed++ })

        assertEquals("a stale tap routes nowhere", 0, routed)
    }

    @Test
    fun anNfcOnlyCardRoutesAnUnknownHostToTheNfcPairingBoundToItsCard() = runBlocking {
        // A new phone scans the code first, as over Bluetooth, then lies on the reader: the pairing is the card's.
        val rig = Rig(peers = emptyList())
        rig.controller.accept(card(tr = "nfc"))
        val stage = rig.controller.stage as ScanDesktopController.Stage.NfcRouting
        assertNull(stage.knownHex)
        assertArrayEquals(deskStatic, stage.card.staticPub)
        assertArrayEquals(cardToken, stage.card.token)
        val routed = mutableListOf<HostCardUri.HostCard>()
        rig.controller.continueNfcRoute { routed += it }
        assertEquals(listOf(stage.card), routed)
    }

    @Test
    fun anNfcOnlyCardFromAPairedDesktopRoutesToAPairingAgainBoundToItsCard() = runBlocking {
        // A desktop shows its NFC code only to pair: one that still lists this phone, or forgot it, is paired again.
        val rig = Rig(peers = listOf(pairedDesk()))
        rig.controller.accept(card(tr = "nfc"))
        val stage = rig.controller.stage as ScanDesktopController.Stage.NfcRouting
        assertEquals(StaticHex.encode(deskStatic), stage.knownHex)
        assertEquals("study desktop", stage.knownName)
        val routed = mutableListOf<HostCardUri.HostCard>()
        rig.controller.continueNfcRoute { routed += it }
        assertEquals(listOf(stage.card), routed)
        assertFalse("the NFC card answers the tap: nothing may stand it down", stage.ownsTheLink())
    }

    @Test
    fun anNfcOnlyCardOnAPhoneWithNoNfcIsRefusedBeforeAnyRosterRead() = runBlocking {
        val rig = Rig(peers = listOf(pairedDesk()), nfc = NfcReadiness.ABSENT)
        rig.controller.accept(card(tr = "nfc"))
        val failed = rig.controller.stage as ScanDesktopController.Stage.Failed
        assertEquals(ScanDesktopController.NFC_ABSENT, failed.message)
        assertEquals(0, rig.rosterReads)
    }

    @Test
    fun anNfcOnlyCardWithNfcOffIsKeptAndAnsweredOnceNfcIsOn() = runBlocking {
        val rig = Rig(peers = emptyList(), nfc = NfcReadiness.OFF)
        rig.controller.accept(card(tr = "nfc"))
        val off = rig.controller.stage as ScanDesktopController.Stage.NfcOff
        assertArrayEquals(cardToken, off.card.token)
        assertEquals(ScanDesktopController.NFC_OFF, off.message)
        assertEquals(0, rig.rosterReads)
        assertFalse("NFC off waits for a tap as the NFC route does: nothing may stand it down", off.ownsTheLink())

        rig.controller.nfcReturned() // still off: nothing moves
        assertSame(off, rig.controller.stage)

        rig.nfcNow = NfcReadiness.ON
        rig.controller.nfcReturned()
        val routing = rig.controller.stage as ScanDesktopController.Stage.NfcRouting
        assertArrayEquals(cardToken, routing.card.token)
        rig.controller.nfcReturned() // inert once the card is answered
        assertSame(routing, rig.controller.stage)
    }

    @Test
    fun aCardWithNfcOffThatLosesNfcAltogetherIsRefused() = runBlocking {
        val rig = Rig(peers = emptyList(), nfc = NfcReadiness.OFF)
        rig.controller.accept(card(tr = "nfc"))
        rig.nfcNow = NfcReadiness.ABSENT
        rig.controller.nfcReturned()
        val failed = rig.controller.stage as ScanDesktopController.Stage.Failed
        assertEquals(ScanDesktopController.NFC_ABSENT, failed.message)
    }

    @Test
    fun aCardOfferingQrOrBluetoothNeverReadsNfc() = runBlocking {
        val qr = Rig(peers = emptyList(), nfc = NfcReadiness.ABSENT)
        qr.controller.accept(card(tr = "qr,nfc"))
        assertTrue(qr.controller.stage is ScanDesktopController.Stage.Showing)
        val ble = Rig(peers = emptyList(), nfc = NfcReadiness.ABSENT)
        ble.controller.accept(card(tr = "ble,nfc"))
        assertTrue(ble.controller.stage is ScanDesktopController.Stage.BleRouting)
        assertEquals(0, qr.nfcReads + ble.nfcReads)
    }

    @Test
    fun theLatchHoldsAcrossTheSuspensionInsideAccept() = runBlocking {
        // accept() is check-then-SUSPEND-then-write: the entry gate alone would let two interleaved calls both pass
        // and last-writer-wins the shown hello — the answer swap the latch exists to prevent.
        lateinit var controller: ScanDesktopController
        var recursed = false
        val innerToken = ByteArray(16) { 7 }
        controller = ScanDesktopController(
            peers = {
                if (!recursed) {
                    recursed = true
                    controller.accept(card(token = innerToken))
                }
                emptyList()
            },
            ownStaticPub = { ByteArray(32) },
            deriveKnownTag = { _, _ -> error("unused") },
            deriveUnpairedTag = { _ -> unpairedTag },
        )
        controller.accept(card()) // its roster read completes the inner accept first
        val stage = controller.stage as ScanDesktopController.Stage.Showing
        assertEquals(HostHelloUri.build(innerToken, unpairedTag), stage.helloUri)
    }

    // ---- What the camera is actually reading (the scan notice) -------------------------------------

    @Test
    fun aScanWithNothingWrongSaysNothing() = runBlocking {
        val rig = Rig()
        assertNull(rig.controller.scanNotice)
        assertFalse(rig.controller.sawUnrelatedSymbol)
    }

    @Test
    fun oneSymbolThatIsNotACardIsAlreadyWorthSaying() = runBlocking {
        // The analyzer suppresses CONSECUTIVE duplicates, so a steady aim at ONE wrong window arrives here
        // exactly once — anything waiting for a RUN of them would never fire for the case this exists for.
        val rig = Rig()
        rig.controller.accept("WIFI:S:cafe;T:WPA;P:pass;;")
        assertTrue(rig.controller.sawUnrelatedSymbol)
        assertEquals(ScanDesktopController.NOT_THE_CONNECTION_CODE, rig.controller.scanNotice)
    }

    @Test
    fun aSymbolThatCameBackAsRawBytesSaysTheSameThing() = runBlocking {
        // Deliberately the SAME sentence as the text case: the reader's Frame-vs-text split is a base64url
        // decode and nothing more, so "that is an AirNox transfer code" would be a claim about identity made
        // from a symbol validated only as an alphabet — and a bare Solana or TON address decodes that way.
        val rig = Rig()
        rig.controller.sawRawSymbol(ByteArray(8))
        assertTrue(rig.controller.sawUnrelatedSymbol)
        assertEquals(ScanDesktopController.NOT_THE_CONNECTION_CODE, rig.controller.scanNotice)
    }

    // Which message the controller reaches for.

    @Test
    fun aLatchedCardEndsTheScanAndTheNoticeWithIt() = runBlocking {
        val rig = Rig()
        rig.controller.accept("WIFI:S:cafe;;")
        assertTrue(rig.controller.sawUnrelatedSymbol) // the stimulus landed, so the assertion below means something
        rig.controller.accept(card(tr = "qr"))
        assertTrue(rig.controller.stage is ScanDesktopController.Stage.Showing)
        // The camera is gone with the Scanning stage, so a notice about the scan would describe a moment
        // that has passed.
        assertNull(rig.controller.scanNotice)
    }

    @Test
    fun aReadStillInFlightWhenTheCardLatchesCannotReopenTheNotice() = runBlocking {
        val rig = Rig()
        rig.controller.accept(card(tr = "qr"))
        rig.controller.sawRawSymbol(ByteArray(8))          // a symbol decoded before the camera left
        rig.controller.accept("WIFI:S:cafe;;") // and a text with it
        assertFalse(rig.controller.sawUnrelatedSymbol)
        assertNull(rig.controller.scanNotice)
    }

    @Test
    fun scanningAgainGreetsTheUserWithACleanSlate() = runBlocking {
        val rig = Rig()
        rig.controller.accept("WIFI:S:cafe;;")
        rig.controller.sawRawSymbol(ByteArray(8))
        assertTrue(rig.controller.sawUnrelatedSymbol)
        rig.controller.reset()
        assertFalse(rig.controller.sawUnrelatedSymbol)
        assertNull(rig.controller.scanNotice)
    }

    @Test
    fun aDerivationFaultLandsOnScreenRatherThanCrashingTheComposition() = runBlocking {
        val controller = ScanDesktopController(
            peers = { emptyList() },
            ownStaticPub = { ByteArray(32) },
            deriveKnownTag = { _, _ -> error("unused") },
            deriveUnpairedTag = { _ -> "NOT-A-UUID" }, // a broken derivation: the builder refuses it loudly
        )
        controller.accept(card())
        assertTrue(controller.stage is ScanDesktopController.Stage.Failed)
    }

    // ---- the answer held across a tab switch ----------------------------------------------------------------

    @Test
    fun aShownHelloIsHeldAndTheNextScreenOpensOnIt() = runBlocking {
        val rig = Rig(peers = listOf(pairedDesk()))
        rig.controller.accept(card(tr = "qr"))
        val shown = rig.controller.stage as ScanDesktopController.Stage.Showing
        assertSame(shown, rig.hold.answer)
        // The tab came back: a new controller over the same hold, whose seams are never asked again.
        val back = Rig(hold = rig.hold)
        assertSame(shown, back.controller.stage)
        assertEquals(0, back.rosterReads)
    }

    @Test
    fun onlyAShownHelloIsHeld() = runBlocking {
        val ble = Rig()
        ble.controller.accept(card(tr = "ble"))
        assertTrue(ble.controller.stage is ScanDesktopController.Stage.BleRouting)
        assertNull(ble.hold.answer)
        val failed = Rig(ownThrow = IllegalStateException("no identity"))
        failed.controller.accept(card(tr = "qr"))
        assertTrue(failed.controller.stage is ScanDesktopController.Stage.Failed)
        assertNull(failed.hold.answer)
    }

    @Test
    fun scanAgainDropsTheHeldAnswer() = runBlocking {
        val rig = Rig()
        rig.controller.accept(card(tr = "qr"))
        rig.controller.reset()
        assertNull(rig.hold.answer)
        assertEquals(ScanDesktopController.Stage.Scanning, Rig(hold = rig.hold).controller.stage)
    }

    @Test
    fun aHeldAnswerIsContinuedOnceAndThenLetGo() = runBlocking {
        val rig = Rig(peers = listOf(pairedDesk()))
        rig.controller.accept(card(tr = "qr"))
        val back = Rig(hold = rig.hold)
        var routes = 0
        repeat(2) { back.controller.continueRoute({ _, _ -> routes++ }, { routes++ }) }
        assertEquals(1, routes)
        assertNull(rig.hold.answer)
        assertEquals(ScanDesktopController.Stage.Scanning, Rig(hold = rig.hold).controller.stage)
    }

    @Test
    fun aNewHelloAfterScanAgainIsContinuedAgain() = runBlocking {
        val rig = Rig()
        var routes = 0
        rig.controller.accept(card(tr = "qr"))
        rig.controller.continueRoute({ _, _ -> routes++ }, { routes++ })
        rig.controller.reset()
        rig.controller.accept(card(tr = "qr"))
        rig.controller.continueRoute({ _, _ -> routes++ }, { routes++ })
        assertEquals(2, routes)
    }

    // ---- a protocol frame where the card was expected --------------------------------------------------------

    @Test
    fun aProtocolFrameSaysTheDesktopHasMovedOn() = runBlocking {
        val frame = byteArrayOf(1, 2, 3)
        val rig = Rig(sapFrame = { it.contentEquals(frame) })
        rig.controller.sawRawSymbol(frame)
        assertArrayEquals(frame, rig.framesChecked.single())
        assertTrue(rig.controller.sawProtocolFrame)
        assertEquals(ScanDesktopController.PAST_THE_CONNECTION_CODE, rig.controller.scanNotice)
        // A later read of something else does not take the finding back.
        rig.controller.sawRawSymbol(ByteArray(8))
        rig.controller.accept("WIFI:S:cafe;;")
        assertEquals(ScanDesktopController.PAST_THE_CONNECTION_CODE, rig.controller.scanNotice)
    }

    @Test
    fun rawBytesTheCheckRefusesKeepTheNotTheCodeNotice() = runBlocking {
        val rig = Rig(sapFrame = { false })
        rig.controller.sawRawSymbol(ByteArray(44))
        assertEquals(1, rig.framesChecked.size)
        assertFalse(rig.controller.sawProtocolFrame)
        assertEquals(ScanDesktopController.NOT_THE_CONNECTION_CODE, rig.controller.scanNotice)
    }

    @Test
    fun scanAgainForgetsTheProtocolFrame() = runBlocking {
        val rig = Rig(sapFrame = { true })
        rig.controller.sawRawSymbol(ByteArray(20))
        rig.controller.reset()
        assertFalse(rig.controller.sawProtocolFrame)
        assertNull(rig.controller.scanNotice)
    }

    @Test
    fun aFrameReadAfterTheCardLatchedIsNotEvenChecked() = runBlocking {
        val rig = Rig(sapFrame = { true })
        rig.controller.accept(card(tr = "qr"))
        rig.controller.sawRawSymbol(ByteArray(20))
        assertTrue(rig.framesChecked.isEmpty())
        assertFalse(rig.controller.sawProtocolFrame)
        assertNull(rig.controller.scanNotice)
    }

    @Test
    fun aContactCodeIsHandedOverOnceAndNothingIsReadAfterIt() = runBlocking {
        val alice = ScannedContact("0x52908400098527886E0F7030069857D2E4169EE7", "Alice")
        val rig = Rig(contact = { text -> alice.takeIf { text.startsWith("airnox:contact?") } })
        val handed = mutableListOf<ScannedContact>()
        rig.controller.accept("airnox:contact?v=1&addr=${alice.address}&title=Alice") { handed += it }
        assertEquals(listOf(alice), handed)
        assertFalse("a contact's code is not an unrelated symbol", rig.controller.sawUnrelatedSymbol)
        assertTrue(rig.controller.stage is ScanDesktopController.Stage.Scanning)
        // The camera reads the same symbol again before the screen is gone, and then a card.
        rig.controller.accept("airnox:contact?v=1&addr=${alice.address}&title=Alice") { handed += it }
        rig.controller.accept(card()) { handed += it }
        rig.controller.accept("WIFI:S:cafe;T:WPA;P:pass;;") { handed += it }
        assertEquals(1, handed.size)
        assertTrue("no card answered after the hand-over", rig.controller.stage is ScanDesktopController.Stage.Scanning)
        assertEquals(0, rig.rosterReads)
        assertFalse(rig.controller.sawUnrelatedSymbol)
    }

    @Test
    fun aHostCardIsNeverAskedAsAContact() = runBlocking {
        var asked = 0
        val rig = Rig(contact = { asked++; ScannedContact("0x52908400098527886E0F7030069857D2E4169EE7") })
        val handed = mutableListOf<ScannedContact>()
        rig.controller.accept(card(tr = "qr")) { handed += it }
        assertEquals(0, asked)
        assertTrue(handed.isEmpty())
        assertTrue(rig.controller.stage is ScanDesktopController.Stage.Showing)
    }

    @Test
    fun aContactCodeReadAfterACardLatchedIsIgnored() = runBlocking {
        val rig = Rig(contact = { ScannedContact("0x52908400098527886E0F7030069857D2E4169EE7") })
        val handed = mutableListOf<ScannedContact>()
        rig.controller.accept(card(tr = "qr"))
        rig.controller.accept("airnox:contact?v=1&addr=0x52908400098527886E0F7030069857D2E4169EE7") { handed += it }
        assertTrue(handed.isEmpty())
    }
}
