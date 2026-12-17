package app.airnox.vault.ui.session

import app.airnox.vault.transport.HostHelloUri
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The offer to pair again after a card answer: the key the wait starts on and the answer itself, and nothing
 * before a card of this session's desktop was answered. */
class QrSessionCardAnswerPairAgainTest {

    private val pinned = ByteArray(32) { (0x40 + it).toByte() }
    private val other = ByteArray(32) { (0x70 + it).toByte() }
    private val own = ByteArray(32) { (0x80 + it).toByte() }
    private val token = ByteArray(16) { (0xa0 + it).toByte() }
    private val secondToken = ByteArray(16) { (0xc0 + it).toByte() }
    private val knownTag = "00000000-0000-4000-8000-000000000000"
    private val unpairedTag = "11111111-1111-4111-9111-111111111111"

    private fun b64(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    private fun card(pk: ByteArray = pinned, t: ByteArray = token, tr: String = "qr"): String =
        "airnox-vault://host?v=1&pk=${b64(pk)}&t=${b64(t)}&tr=$tr"

    private val unpairedTokens = mutableListOf<ByteArray>()

    private val answer = QrSessionCardAnswer(
        pinnedStaticPub = pinned,
        ownStaticPub = { own },
        deriveKnownTag = { _, _ -> knownTag },
        deriveUnpairedTag = { t -> unpairedTokens += t.copyOf(); unpairedTag },
    )

    @Test
    fun nothingAnsweredLeavesNothingToPairAgainWith() = runBlocking {
        assertNull(answer.answeredCardKey)
        assertNull(answer.pairMeHelloUri())
        // Another desktop's card, and this desktop's card offering only the air: neither was answered here.
        answer.accept(card(pk = other))
        answer.accept(card(tr = "ble"))
        assertNull(answer.answeredCardKey)
        assertNull(answer.pairMeHelloUri())
        assertTrue(unpairedTokens.isEmpty())
    }

    @Test
    fun thePairAgainAnswerEchoesTheAnsweredCardUnderThePairMeTag() = runBlocking {
        answer.accept(card())
        assertEquals(HostHelloUri.build(token, unpairedTag), answer.pairMeHelloUri())
        assertEquals("derived once, for this card", 1, unpairedTokens.size)
        assertTrue(token.contentEquals(unpairedTokens[0]))
        // The known-host answer the card got is untouched by asking for the other one.
        assertEquals(HostHelloUri.build(token, knownTag), answer.helloUri)
    }

    @Test
    fun theSameCardDecodedAgainKeepsItsKeyAndANewCardChangesIt() = runBlocking {
        // Every decode parses a fresh array. A key that moved with it would restart the wait at camera cadence and
        // the offer would never come.
        answer.accept(card())
        val first = answer.answeredCardKey
        assertNotNull(first)
        answer.accept(card())
        assertEquals(first, answer.answeredCardKey)
        // A desktop that re-minted its token is a new window: a new wait, and the pair-me answer follows the card.
        answer.accept(card(t = secondToken))
        assertNotEquals(first, answer.answeredCardKey)
        assertEquals(HostHelloUri.build(secondToken, unpairedTag), answer.pairMeHelloUri())
    }

    @Test
    fun aDerivationThatThrowsIsSaidNotThrown() = runBlocking {
        val throwing = QrSessionCardAnswer(
            pinnedStaticPub = pinned,
            ownStaticPub = { own },
            deriveKnownTag = { _, _ -> knownTag },
            deriveUnpairedTag = { throw IllegalStateException("the bridge is not loaded") },
        )
        throwing.accept(card())
        assertNull(throwing.pairMeHelloUri())
        assertNotNull("the screen is told why", throwing.failure)
    }
}
