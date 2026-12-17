package app.airnox.vault.ui.address

import androidx.annotation.StringRes
import app.airnox.vault.R
import app.airnox.vault.chain.Chain
import app.airnox.vault.chain.DerivationType

/** BIP external/change branch. `charge` is the BIP-44 change level (external=0, internal=1). */
enum class AddressBranch(@StringRes val label: Int, val charge: Int) {
    EXTERNAL(R.string.address_branch_external, 0),
    CHANGE(R.string.address_branch_change, 1),
}

/** A derived address. [path] and [index] are read out of the URN for display; the on-chain string is [encoded]. */
data class AddressEntry(
    val urn: String,            // canonical mhda URN string
    val encoded: String,        // user-visible on-chain address
    val path: String,           // dp path (for display)
    // The coordinate this leaf was derived AT, and the one a re-derive must ask for again.
    val index: Int,
    val pubkey: String?,        // exported only for BTC/Solana/Sui/TON (pubkey_scope)
    val labelId: String?,       // the id of the address's label
    val hidden: Boolean,        // user "forgot" it (dimmed, still listed)
    val walletVersion: String?, // TON contract variant (v3r2/v4r2); null elsewhere
    val web3Used: Boolean,      // durable "used for web3" marker
    val cold: Boolean,          // marked cold; only this device sets it, and asks first
)

/** What the moving coordinate of a batch MEANS for a family — and therefore what the screen may call it. The
 * SLIP-10 ed25519 families have no such level: every segment is hardened, so the only per-leaf coordinate is the
 * `account'` one and a page of them is a page of ACCOUNTS. */
enum class Coordinate(@StringRes val row: Int, @StringRes val addLabel: Int) {
    ADDRESS_INDEX(R.string.address_coordinate_index, R.string.address_add_receiving),
    ACCOUNT(R.string.address_coordinate_account, R.string.address_add_account),
}

/** What the device answered for a coordinate range. [Declined] is an answer, not a fault: some coordinates are
 * refused on purpose, and the screen says why. */
sealed interface DerivedPage {
    data class Addresses(val entries: List<AddressEntry>) : DerivedPage

    /** The refusal, as a resource and its subject rather than as a finished sentence. */
    data class Declined(@StringRes val reason: Int, val subject: String) : DerivedPage
}

/** Label registry entry (color null here maps to "" on the wire). */
data class Label(val id: String, val name: String, val color: String?)

/** A chain node in the wallet tree. A chain the device cannot derive is shown as such, never fabricated. */
data class ChainSpec(
    val chain: Chain,
    val ticker: String,
    val title: String,
    val derivationType: DerivationType,
    val pathPrefix: String,     // "m/<purpose>'/<coin>'"; "" for root
    val hasChange: Boolean,
    val hasPubkey: Boolean,
    val derivable: Boolean,
) {
    val key: String get() = chain.key()

    /** The account's path a key would be quoted at, `<prefix>/0'`; DISPLAY ONLY, as [pathPrefix] is. */
    val accountPath: String get() = "$pathPrefix/0'"

    /** The path of [branch]'s level under the first account, `<prefix>/0'/<charge>`; DISPLAY ONLY. */
    fun branchPath(branch: AddressBranch): String = "$accountPath/${branch.charge}"

    /** What a page of this chain enumerates — see [Coordinate]. */
    val coordinate: Coordinate
        get() = if (derivationType == DerivationType.SLIP10) Coordinate.ACCOUNT else Coordinate.ADDRESS_INDEX
}

data class WalletTree(
    val walletName: String,
    val walletId: String, // wi: — stamped into every derived URN (16 hex)
    val fingerprint: String, // BIP-32 root fingerprint (8 hex) — a STRICT prefix of walletId
    val chains: List<ChainSpec>,
    val labels: List<Label>,
)

sealed interface AddressStep {
    /** The wallet's chains, each with how many addresses it holds. */
    data object Chains : AddressStep

    /** One chain's addresses: its branches, its rows, and the control that derives another. */
    data class Addresses(val spec: ChainSpec) : AddressStep

    data object MasterKey : AddressStep
    data class Detail(val spec: ChainSpec, val branch: AddressBranch, val entry: AddressEntry) : AddressStep
    data class Verify(val spec: ChainSpec, val branch: AddressBranch, val entry: AddressEntry) : AddressStep
}
