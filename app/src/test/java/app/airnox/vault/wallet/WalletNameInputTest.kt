package app.airnox.vault.wallet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** A typed wallet name holds 24 UTF-16 units and never ends on half of a surrogate pair. The desktop uses the same
 * rule. */
class WalletNameInputTest {
    private val grin = "😀" // U+1F600, two units
    private val flag = "🇺🇦" // U+1F1FA U+1F1E6, four units

    private fun hasLoneSurrogate(s: String): Boolean {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c.isHighSurrogate()) {
                if (i + 1 >= s.length || !s[i + 1].isLowSurrogate()) return true
                i += 2
                continue
            }
            if (c.isLowSurrogate()) return true
            i++
        }
        return false
    }

    @Test
    fun `the limit is 24 units`() {
        assertEquals(24, WalletNameInput.MAX_UNITS)
    }

    @Test
    fun `a short name stays and one unit a letter is cut at 24 in any script`() {
        assertEquals("Cold storage", WalletNameInput.cut("Cold storage"))
        assertEquals("a".repeat(24), WalletNameInput.cut("a".repeat(30)))
        assertEquals("я".repeat(24), WalletNameInput.cut("я".repeat(30)))
        assertEquals("冷".repeat(24), WalletNameInput.cut("冷".repeat(30)))
        assertEquals("a".repeat(24), WalletNameInput.cut("a".repeat(24)))
    }

    @Test
    fun `a pair is kept whole or not at all`() {
        val u5 = WalletNameInput.cut("a".repeat(23) + grin)
        assertEquals("a".repeat(23), u5)
        assertFalse(hasLoneSurrogate(u5))
        assertEquals("a".repeat(22) + grin, WalletNameInput.cut("a".repeat(22) + grin))
        assertEquals(flag.repeat(6), WalletNameInput.cut(flag.repeat(30)))
    }

    // What an edit inserted is cut to the room left, never the text after the cursor.
    @Test
    fun `an edit keeps what fits and never pushes the rest of the name out`() {
        val a24 = "a".repeat(24)
        assertEquals(a24, WalletNameInput.limitEdit("", "a".repeat(30))) // a paste into an empty field
        assertEquals(a24, WalletNameInput.limitEdit(a24, "yz" + a24)) // typed at the start of a full field
        assertEquals(a24, WalletNameInput.limitEdit(a24, "a".repeat(10) + "yz" + "a".repeat(14))) // in the middle
        assertEquals(
            "a".repeat(10) + "bcde" + "a".repeat(10),
            WalletNameInput.limitEdit("a".repeat(20), "a".repeat(10) + "bcdefgh" + "a".repeat(10)),
        ) // a paste into the middle keeps the four units that fit
        assertEquals("a".repeat(23), WalletNameInput.limitEdit("a".repeat(23), "a".repeat(23) + grin)) // no half pair
        assertEquals(
            "a".repeat(10) + grin + "a".repeat(11),
            WalletNameInput.limitEdit("a".repeat(21), "a".repeat(10) + grin + grin + "a".repeat(11)),
        ) // three units of room in the middle: one whole pair, not half of the second
        assertEquals("b", WalletNameInput.limitEdit(a24, "b")) // the whole name replaced
        assertEquals("Cold", WalletNameInput.limitEdit("Cold storage", "Cold")) // a deletion
        assertEquals("\u044F".repeat(24), WalletNameInput.limitEdit("\u044F".repeat(30), "\u044F".repeat(29)))
    }
}
