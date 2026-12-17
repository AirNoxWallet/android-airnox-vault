package app.airnox.vault.ui.address

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Switching to a locked wallet reports it locked and gates derivation off; requestUnlockActive prompts and opens
 * the session. The fake [WalletUnlocker] never suspends, so assertions see the settled state. */
class AddressControllerUnlockTest {
    /** A per-wallet service whose isUnlocked flips when the fake unlocker "opens" it. */
    private class FakeService(var open: Boolean) : AddressService {
        override fun isUnlocked() = open
        override fun tree() = WalletTree("W", "wid00000", "wid00000", DeviceChains.ROSTER, emptyList())
        override suspend fun derive(spec: ChainSpec, branch: AddressBranch, account: Int, start: Int, count: Int) =
            DerivedPage.Addresses(emptyList())
        override suspend fun verify(spec: ChainSpec, branch: AddressBranch, account: Int, index: Int): AddressEntry =
            error("verify unused in this test")
    }

    private class FakeCatalog(private val svc: FakeService) : WalletCatalog {
        override fun wallets() = listOf(WalletRef("wid00000", "W"))
        override fun service(walletId: String): AddressService = svc
    }

    private val scope = CoroutineScope(Dispatchers.Unconfined)

    @Test
    fun `a locked active wallet reports locked, and requestUnlock opens it on success`() {
        val svc = FakeService(open = false)
        var asked: String? = null
        val ctl = AddressController(FakeCatalog(svc), scope) { walletId ->
            asked = walletId
            svc.open = true // simulate the native session opening
            true
        }
        assertFalse(ctl.state.value.unlocked)
        ctl.requestUnlockActive()
        assertEquals("wid00000", asked)      // the ACTIVE wallet was the one unlocked
        assertTrue(ctl.state.value.unlocked)  // recomposed via the generation bump → reads the now-open session
        assertFalse(ctl.state.value.unlocking)      // the in-flight flag was cleared
    }

    @Test
    fun `a cancelled or failed unlock leaves the wallet locked`() {
        val svc = FakeService(open = false)
        val ctl = AddressController(FakeCatalog(svc), scope) { false } // biometric cancelled / could not open
        ctl.requestUnlockActive()
        assertFalse(ctl.state.value.unlocked)
        assertFalse(ctl.state.value.unlocking)
    }

    @Test
    fun `requestUnlock is a no-op when the wallet is already unlocked`() {
        val svc = FakeService(open = true)
        var calls = 0
        val ctl = AddressController(FakeCatalog(svc), scope) { calls++; true }
        ctl.requestUnlockActive()
        assertEquals(0, calls)                // never prompted the biometric
        assertTrue(ctl.state.value.unlocked)
    }
}
