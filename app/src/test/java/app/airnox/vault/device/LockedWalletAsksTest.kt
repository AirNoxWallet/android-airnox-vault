package app.airnox.vault.device

import app.airnox.vault.wallet.DeviceWallet
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/** What the phone names after a sync: the wallets the last session answered wallet_locked for, while they stay
 * locked. */
class LockedWalletAsksTest {

    private val main = DeviceWallet("aaaaaaaaaaaaaaaa", "Main", "12 words")
    private val cold = DeviceWallet("bbbbbbbbbbbbbbbb", "Cold storage", "24 words")
    private val spare = DeviceWallet("cccccccccccccccc", "Spare", "12 words")

    @After
    fun leaveItEmpty() = LockedWalletAsks.beginSession()

    @Test
    fun `the wallets a session asked for while locked are named in the list's order`() {
        LockedWalletAsks.beginSession()
        LockedWalletAsks.note(listOf(spare.id))
        LockedWalletAsks.note(listOf(cold.id, spare.id))

        assertEquals(setOf(cold.id, spare.id), LockedWalletAsks.walletIds)
        assertEquals(listOf(cold, spare), LockedWalletAsks.stillLocked(listOf(main, cold, spare)) { false })
    }

    @Test
    fun `an unlocked or deleted wallet is not named`() {
        LockedWalletAsks.beginSession()
        LockedWalletAsks.note(listOf(cold.id, spare.id))

        val named = LockedWalletAsks.stillLocked(listOf(main, cold)) { it == cold.id }

        assertEquals("cold opened, spare is no longer held", emptyList<DeviceWallet>(), named)
    }

    @Test
    fun `a new session forgets what the last one could not send`() {
        LockedWalletAsks.note(listOf(cold.id))

        LockedWalletAsks.beginSession()

        assertEquals(emptySet<String>(), LockedWalletAsks.walletIds)
        assertEquals(emptyList<DeviceWallet>(), LockedWalletAsks.stillLocked(listOf(cold)) { false })
    }
}
