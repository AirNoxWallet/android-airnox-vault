package app.airnox.vault.device

import org.junit.Assert.assertEquals
import org.junit.Test

/** What one edit of a desktop's grant does to the wallets it names, and to the ones it does not. */
class GrantChangeTest {

    @Test
    fun `a change moves only what it names`() {
        val held = setOf("a", "b", "c")
        assertEquals(setOf("a", "c"), GrantChange(share = setOf("c"), unshare = setOf("b")).appliedTo(setOf("a", "b"), held))
        assertEquals(setOf("a", "b"), GrantChange().appliedTo(setOf("a", "b"), held))
        assertEquals("sharing again changes nothing", setOf("a"), GrantChange(share = setOf("a")).appliedTo(setOf("a"), held))
        assertEquals("nor does taking off what is not there", setOf("a"), GrantChange(unshare = setOf("b")).appliedTo(setOf("a"), held))
    }

    @Test
    fun `a wallet this device does not hold is never added, and leaves only by name`() {
        assertEquals(setOf("a"), GrantChange(share = setOf("gone", "a")).appliedTo(emptySet(), setOf("a")))
        assertEquals("an old grant stays", setOf("gone", "a"), GrantChange(share = setOf("a")).appliedTo(setOf("gone"), setOf("a")))
        assertEquals(emptySet<String>(), GrantChange(unshare = setOf("gone")).appliedTo(setOf("gone"), emptySet()))
    }
}
