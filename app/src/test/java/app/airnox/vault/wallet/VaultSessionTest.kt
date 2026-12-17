package app.airnox.vault.wallet

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The session owns the password it is given: it is wiped when the session closes or is given another. */
class VaultSessionTest {
    @After fun cleanup() = VaultSession.close()

    @Test fun closeWipesThePassword() {
        val pw = "correct horse".toCharArray()
        VaultSession.open(pw)
        assertTrue(VaultSession.isOpen)
        assertSame(pw, VaultSession.appPassword)
        VaultSession.close()
        assertFalse(VaultSession.isOpen)
        assertNull(VaultSession.appPassword)
        assertArrayEquals(CharArray(pw.size), pw)
    }

    @Test fun anotherPasswordWipesTheOneBefore() {
        val first = "first".toCharArray()
        val second = "second".toCharArray()
        VaultSession.open(first)
        VaultSession.open(second)
        assertArrayEquals(CharArray(first.size), first)
        assertArrayEquals("second".toCharArray(), second)
        VaultSession.open(second) // the same array again is kept, not wiped
        assertArrayEquals("second".toCharArray(), second)
    }

    @Test fun theOpenFlagFollowsTheSession() {
        // The host's lock gate is derived from this flag: a close that left it true would show the workspace locked.
        assertFalse(VaultSession.opened.value)
        VaultSession.open("pw".toCharArray())
        assertTrue(VaultSession.opened.value)
        VaultSession.close()
        assertFalse(VaultSession.opened.value)
    }

    @Test fun aCloseDecidedBeforeALaterOpenLeavesThatOpenAlone() {
        VaultSession.open("first".toCharArray())
        val before = VaultSession.epoch
        assertTrue("nothing opened since: it closes", VaultSession.closeIf(before))
        assertFalse(VaultSession.isOpen)
        val read = VaultSession.epoch
        VaultSession.open("second".toCharArray())
        assertFalse("an open came after: it stays", VaultSession.closeIf(read))
        assertTrue(VaultSession.isOpen)
    }
}
