package app.airnox.vault.ui.session

import app.airnox.vault.text.UiMessage
import app.airnox.vault.transport.HostHelloUri
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The QR session responder's answer to a host card — the narrow machine behind the card-first re-sync. */
class QrSessionCardAnswerTest {

    private val pinned = ByteArray(32) { (0x40 + it).toByte() }
    private val other = ByteArray(32) { (0x70 + it).toByte() }
    private val own = ByteArray(32) { (0x80 + it).toByte() }
    private val token = ByteArray(16) { (0xa0 + it).toByte() }
    private val knownTag = "00000000-0000-4000-8000-000000000000"

    private fun b64(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    private fun card(pk: ByteArray = pinned, t: ByteArray = token, tr: String = "qr"): String =
        "airnox-vault://host?v=1&pk=${b64(pk)}&t=${b64(t)}&tr=$tr"

    private class Rig(pinned: ByteArray, own: ByteArray? = ByteArray(32) { (0x80 + it).toByte() }, ownThrow: Throwable? = null) {
        var tokenSeen: ByteArray? = null
        var staticSeen: ByteArray? = null
        val answer = QrSessionCardAnswer(
            pinnedStaticPub = pinned.copyOf(), // the machine's own copy: resolution must be by CONTENT
            ownStaticPub = { ownThrow?.let { throw it }; own },
            deriveKnownTag = { t, s -> tokenSeen = t; staticSeen = s; "00000000-0000-4000-8000-000000000000" },
        )
    }

    @Test
    fun theDesktopsOwnCardIsAnsweredAsTheKnownHost() = runBlocking {
        val rig = Rig(pinned)
        rig.answer.accept(card())
        assertEquals(HostHelloUri.build(token, knownTag), rig.answer.helloUri)
        assertTrue(token.contentEquals(rig.tokenSeen)) // the hello ECHOES the card's token…
        assertTrue(own.contentEquals(rig.staticSeen)) // …over THIS phone's static (the known-host shape)
        assertNull(rig.answer.failure)
    }

    @Test
    fun anotherDesktopsCardIsNotThisSessionsToAnswer() = runBlocking {
        val rig = Rig(pinned)
        rig.answer.accept(card(pk = other))
        assertNull(rig.answer.helloUri)
        assertNull(rig.tokenSeen)
    }

    @Test
    fun aBleOnlyCardIsAnsweredOnTheAirNotHere() = runBlocking {
        val rig = Rig(pinned)
        rig.answer.accept(card(tr = "ble"))
        assertNull(rig.answer.helloUri)
        assertNull(rig.tokenSeen)
        // …but a card offering both is answered by the symbol (QR wins, as everywhere).
        rig.answer.accept(card(tr = "ble,qr"))
        assertEquals(HostHelloUri.build(token, knownTag), rig.answer.helloUri)
    }

    @Test
    fun anythingThatIsNotACardIsIgnored() = runBlocking {
        val rig = Rig(pinned)
        rig.answer.accept("WIFI:S:cafe;T:WPA;P:pass;;")
        rig.answer.accept(HostHelloUri.build(token, knownTag)) // OUR kind of hello, not a card
        rig.answer.accept("not even a uri")
        assertNull(rig.answer.helloUri)
        assertNull(rig.answer.failure)
    }

    @Test
    fun aCardStillDecodingAfterTheDismissIsAnsweredAgain() = runBlocking {
        val rig = Rig(pinned)
        rig.answer.accept(card())
        val first = rig.answer.helloUri
        assertNotNull(first)
        rig.answer.accept(card()) // conflated on the camera's way down: the same hello, nothing new
        assertEquals(first, rig.answer.helloUri)
        rig.answer.dismiss()
        assertNull(rig.answer.helloUri)
        // The desktop is STILL showing the card: it has not read the answer. A latch here would be a dead end (the
        // desktop keeps its token across a failed run) — the card is answered afresh.
        rig.answer.accept(card())
        assertEquals(first, rig.answer.helloUri)
        rig.answer.dismiss()
        val reMinted = ByteArray(16) { (0xb0 + it).toByte() }
        rig.answer.accept(card(t = reMinted)) // the desktop re-minted: a NEW answer, echoing the NEW token
        assertEquals(HostHelloUri.build(reMinted, knownTag), rig.answer.helloUri)
        assertTrue(first != rig.answer.helloUri)
    }

    @Test
    fun ourBleOnlyCardIsSaidNotAnswered() = runBlocking {
        val rig = Rig(pinned)
        rig.answer.accept(card(tr = "ble"))
        assertNull(rig.answer.helloUri)
        assertEquals(QrSessionCardAnswer.BLE_ONLY_CARD, rig.answer.failure)
        rig.answer.accept(card(pk = other, tr = "ble")) // another desktop's BLE-only card: not even said
        assertEquals(QrSessionCardAnswer.BLE_ONLY_CARD, rig.answer.failure)
        rig.answer.accept(card()) // the desktop re-showed a card that offers QR: answered, the notice gone
        assertNotNull(rig.answer.helloUri)
        assertNull(rig.answer.failure)
    }

    @Test
    fun anIdentitySeamFailureIsPaintedNotThrown() = runBlocking {
        val absent = Rig(pinned, own = null)
        absent.answer.accept(card())
        assertNull(absent.answer.helloUri)
        assertEquals(QrSessionCardAnswer.IDENTITY_NOT_READY, absent.answer.failure)

        val thrown = Rig(pinned, ownThrow = IllegalStateException("locked"))
        thrown.answer.accept(card())
        assertEquals(QrSessionCardAnswer.IDENTITY_NOT_READY, thrown.answer.failure)

        // A cancellation is the screen going down, never a failure to paint.
        val cancelled = Rig(pinned, ownThrow = CancellationException("bye"))
        assertThrows(CancellationException::class.java) { runBlocking { cancelled.answer.accept(card()) } }
        Unit // JUnit wants a void method; runBlocking would otherwise hand back the Throwable
    }
}
