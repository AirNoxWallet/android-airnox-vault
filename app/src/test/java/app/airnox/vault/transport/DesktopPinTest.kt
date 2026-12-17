package app.airnox.vault.transport

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** WHICH desktop a card-free responder answers as. The pin is the only thing standing between "a phone paired with
 * several desktops can reconnect without a card" and "whoever writes to the link last decides which identity this
 * phone answers as", so each refusal below is the point of the class, not decoration. */
class DesktopPinTest {

    private fun static(fill: Byte) = ByteArray(32) { fill }

    @Test
    fun `a single paired desktop is pinned from the start and needs no hint`() {
        val a = static(1)
        val pin = DesktopPin.single(a)
        assertFalse(pin.needsHint())
        assertArrayEquals(a, pin.chosen())
    }

    @Test
    fun `several desktops wait to be named, and the name must be one of them`() {
        val a = static(1)
        val b = static(2)
        val pin = DesktopPin.awaitingName(listOf(a, b))
        assertTrue(pin.needsHint())
        assertNull(pin.chosen())

        // A stranger cannot open a session here: the pin stays unset and the endpoint therefore shut.
        assertFalse(pin.accept(static(9)))
        assertTrue(pin.needsHint())

        assertTrue(pin.accept(b))
        assertFalse(pin.needsHint())
        assertArrayEquals(b, pin.chosen())
    }

    @Test
    fun `a chosen pin cannot be moved`() {
        // The latch that matters: once this phone has decided which desktop it answers as, a later name -
        // a second hint on the same connection, a racing write - cannot redirect it.
        val a = static(1)
        val b = static(2)
        val pin = DesktopPin.awaitingName(listOf(a, b))
        assertTrue(pin.accept(a))
        assertFalse(pin.accept(b))
        assertArrayEquals(a, pin.chosen())

        // And a phone that already knew is likewise immovable, while still accepting its own name - which
        // is what an honest desktop sends to a phone that did not need telling.
        val known = DesktopPin.single(a)
        assertFalse(known.accept(b))
        assertTrue(known.accept(a))
        assertArrayEquals(a, known.chosen())
    }

    @Test
    fun `statics are compared by contents, and nothing is shared with the caller`() {
        val a = static(1)
        val pin = DesktopPin.awaitingName(listOf(a))
        // A different array with the same bytes must be accepted: ByteArray.equals is reference equality,
        // and this is exactly the comparison that must not be one.
        assertTrue(pin.accept(ByteArray(32) { 1 }))

        // The pin holds its own copy, so a caller reusing its wire buffer cannot rewrite the pinned identity.
        val named = ByteArray(32) { 3 }
        val other = DesktopPin.awaitingName(listOf(ByteArray(32) { 3 }))
        assertTrue(other.accept(named))
        named.fill(7)
        assertArrayEquals(ByteArray(32) { 3 }, other.chosen())
    }

    @Test
    fun `no candidates is a pin nothing can set`() {
        val pin = DesktopPin.awaitingName(emptyList())
        assertTrue(pin.needsHint())
        assertFalse(pin.accept(static(1)))
        assertNull(pin.chosen())
    }

    @Test
    fun `a name a hint chose lasts until its central leaves, then another paired desktop may name itself`() {
        val pin = DesktopPin.awaitingName(listOf(static(1), static(2)))
        assertTrue(pin.accept(static(1)))
        assertFalse("pinned while A is on the link", pin.accept(static(2)))
        pin.release()
        assertTrue(pin.needsHint())
        assertTrue("B is served after A left", pin.accept(static(2)))
        assertArrayEquals(static(2), pin.chosen())
    }

    @Test
    fun `a single pin is never released`() {
        val pin = DesktopPin.single(static(3))
        pin.release()
        assertFalse(pin.needsHint())
        assertArrayEquals(static(3), pin.chosen())
    }

    @Test
    fun `knows tells a paired desktop from a stranger, chosen or not`() {
        val pin = DesktopPin.awaitingName(listOf(static(1), static(2)))
        assertTrue(pin.accept(static(1)))
        assertTrue(pin.knows(static(2)))
        assertFalse(pin.knows(static(9)))
        assertFalse(DesktopPin.single(static(3)).knows(static(1)))
    }

    @Test
    fun `a blind hint names the paired static its resolver finds, and the name decides nothing`() {
        val a = static(1)
        val b = static(2)
        val pin = DesktopPin.awaitingName(listOf(a, b))
        val hint = ByteArray(16) { 5 }
        var asked: List<ByteArray> = emptyList()
        val named = pin.namedBy(hint) { h, desktops ->
            assertArrayEquals("the hint goes to the resolver as written", hint, h)
            asked = desktops
            1
        }
        assertArrayEquals(b, named)
        assertEquals("asked over every paired static, in roster order", 2, asked.size)
        assertArrayEquals(a, asked[0])
        assertArrayEquals(b, asked[1])
        assertTrue("naming is not taking: the pin waits for accept", pin.needsHint())

        assertNull("a hint no paired desktop wrote names no one", pin.namedBy(hint) { _, _ -> null })
        assertNull("an index outside the roster names no one", pin.namedBy(hint) { _, _ -> 2 })
        assertNull(pin.namedBy(hint) { _, _ -> -1 })

        named!![0] = 9
        assertArrayEquals("the name is a copy: the pin's own statics stay", b, pin.namedBy(hint) { _, _ -> 1 })
        assertArrayEquals("a single pin resolves over its one desktop", a, DesktopPin.single(a).namedBy(hint) { _, _ -> 0 })
    }
}
