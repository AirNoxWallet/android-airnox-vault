package app.airnox.vault.ui.address

import app.airnox.vault.chain.DerivationType
import app.airnox.vault.chain.NetworkType

/** One wallet's on-device address derivation. There is no way to read an account key (xpub), by design: the native
 * library never gives out the account's public key and chain code. */
interface AddressService {
    /** Whether this wallet's derivation is available — its native session is open (the seed is loaded). A locked
     * wallet surfaces a "locked" state in the home instead of deriving/fabricating; an always-ready service
     * defaults to true. */
    fun isUnlocked(): Boolean = true
    fun tree(): WalletTree

    /** One page of leaves, or the device's typed refusal ([DerivedPage.Declined]). */
    suspend fun derive(spec: ChainSpec, branch: AddressBranch, account: Int, start: Int, count: Int): DerivedPage
    suspend fun verify(spec: ChainSpec, branch: AddressBranch, account: Int, index: Int): AddressEntry

    companion object {
        /** The core's limit: the most leaves it derives or names in one page. */
        const val MAX_DERIVE_BATCH_COUNT = 100
        const val HARDENED_BOUND = 1L shl 31 // account < 2^31; start+count <= 2^31
    }
}
