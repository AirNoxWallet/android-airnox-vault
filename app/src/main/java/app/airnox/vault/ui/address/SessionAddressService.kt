package app.airnox.vault.ui.address

import app.airnox.vault.R
import app.airnox.vault.chain.NetworkType
import app.airnox.vault.wallet.DeviceAddressPaths
import app.airnox.vault.wallet.MhdaUrn
import app.airnox.vault.wallet.WalletSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The part of an unlocked [WalletSession] that [SessionAddressService] needs, as an interface, so its logic can
 * be tested without the native library. */
interface AddressDeriver {
    fun isOpen(walletId: String): Boolean
    fun deriveAddresses(walletId: String, urns: List<String>): List<String>
    fun derivePubkey(walletId: String, urn: String): String
}

/** Which leaves to ask for: the coordinates, which need no unlocked wallet and no key. Kotlin must not build these
 * URNs: only the native library knows every family's shape. */
interface AddressCoordinates {
    fun batchUrns(
        walletId: String,
        chainKey: String,
        account: Int,
        change: Boolean,
        start: Int,
        count: Int,
    ): List<String>?
}

/** Production [AddressDeriver] over the process-scoped native [WalletSession] (opened at unlock). */
object WalletSessionAddressDeriver : AddressDeriver {
    override fun isOpen(walletId: String): Boolean = WalletSession.isOpen(walletId)
    override fun deriveAddresses(walletId: String, urns: List<String>): List<String> =
        WalletSession.deriveAddresses(walletId, urns)
    override fun derivePubkey(walletId: String, urn: String): String =
        WalletSession.derivePubkey(walletId, urn)
}

/** Production [AddressCoordinates]: the shared core, over JNI. Never a Kotlin path builder. */
object NativeAddressCoordinates : AddressCoordinates {
    override fun batchUrns(
        walletId: String,
        chainKey: String,
        account: Int,
        change: Boolean,
        start: Int,
        count: Int,
    ): List<String>? = DeviceAddressPaths.batchUrns(walletId, chainKey, account, change, start, count)
}

/** The real [AddressService], over the unlocked native [WalletSession]. Only encoded addresses and public keys
 * come back, never a secret. */
class SessionAddressService(
    private val walletId: String,
    private val walletName: String,
    private val deriver: AddressDeriver = WalletSessionAddressDeriver,
    private val coordinates: AddressCoordinates = NativeAddressCoordinates,
    // WHAT THE DEVICE REMEMBERS about these addresses. The derivation outputs below are recomputed from
    // the seed every time; the label a user typed and the addresses they hid are not, and before this
    // store they lasted exactly as long as the process did.
    private val meta: AddressMetaStore = NoAddressMeta,
) : AddressService {
    private val fingerprint: String = walletId.take(8) // BIP-32 root fingerprint — a strict prefix of wi:

    override fun isUnlocked(): Boolean = deriver.isOpen(walletId)

    override fun tree(): WalletTree = WalletTree(
        walletName = walletName,
        walletId = walletId,
        fingerprint = fingerprint,
        chains = DeviceChains.ROSTER,
        labels = emptyList(),
    )

    override suspend fun derive(spec: ChainSpec, branch: AddressBranch, account: Int, start: Int, count: Int): DerivedPage {
        require(count in 1..AddressService.MAX_DERIVE_BATCH_COUNT) { "count must be 1..${AddressService.MAX_DERIVE_BATCH_COUNT}" }
        require(account >= 0) { "account must be a non-negative hardened index" } // Int is inherently < 2^31
        require(start >= 0 && start.toLong() + count <= AddressService.HARDENED_BOUND) { "start+count exceeds the 2^31 receive-index bound" }
        return withContext(Dispatchers.Default) {
            // Ask FIRST, derive second: the core owns which leaves exist, so a refusal costs no key work and
            // an acceptance hands back the exact URNs the device will parse.
            val urns = coordinates.batchUrns(
                walletId = walletId,
                chainKey = spec.key,
                account = account,
                change = branch == AddressBranch.CHANGE,
                start = start,
                count = count,
            ) ?: return@withContext declineReason(spec, branch, account)
            val encoded = deriver.deriveAddresses(walletId, urns)
            // RECORD FIRST, then read back: what the wallet has derived is part of what it remembers, and
            // the flags for a row the store has never seen would be an empty answer rather than a default.
            meta.record(urns.indices.map { k -> RecordedAddress(urns[k], encoded[k]) })
            // ONE store read for the page, not one per row: each is a native lookup, and a page is five.
            val flags = meta.flagsFor(urns)
            DerivedPage.Addresses(
                urns.indices.map { k -> entry(spec, urns[k], encoded[k], start + k, flags[urns[k]]) },
            )
        }
    }

    /** VERIFY_ADDR re-derives a leaf the device ALREADY produced, so a refusal here is a fault rather than an
     * answer — the coordinate came off an entry in the roster. */
    override suspend fun verify(spec: ChainSpec, branch: AddressBranch, account: Int, index: Int): AddressEntry {
        require(account >= 0 && index >= 0) { "out-of-range coordinates" }
        return withContext(Dispatchers.Default) {
            val urn = requireNotNull(
                coordinates.batchUrns(
                    walletId = walletId,
                    chainKey = spec.key,
                    account = account,
                    change = branch == AddressBranch.CHANGE,
                    start = index,
                    count = 1,
                )?.firstOrNull(),
            ) { "the device declines the coordinate it derived: ${spec.key} $branch account=$account index=$index" }
            val encoded = deriver.deriveAddresses(walletId, listOf(urn)).first()
            entry(spec, urn, encoded, index, meta.flagsFor(listOf(urn))[urn])
        }
    }

    /** Why the device said no, in the user's terms. The core does not say which of its rules refused (by design —
     * one typed "no"), so this reads the coordinate the same way the core's own rules do rather than claiming to
     * quote it. */
    private fun declineReason(spec: ChainSpec, branch: AddressBranch, account: Int): DerivedPage.Declined {
        val reason = when {
            !spec.derivable -> R.string.address_declined_not_derivable
            spec.coordinate == Coordinate.ACCOUNT && branch == AddressBranch.CHANGE ->
                R.string.address_declined_no_change
            spec.coordinate == Coordinate.ACCOUNT && account != 0 -> R.string.address_declined_no_account
            else -> R.string.address_declined_other
        }
        return DerivedPage.Declined(reason, spec.title)
    }

    /** Assemble a roster record: the REAL derivation outputs (urn/encoded/path/pubkey) plus the two device-state
     * flags the metadata store remembers. A pubkey taken from any other row's URN would pair account N's address
     * with account 0's key, which fails verification at best and misattributes funds at worst. */
    private fun entry(
        spec: ChainSpec,
        urn: String,
        encoded: String,
        index: Int,
        flags: AddressFlags?,
    ): AddressEntry = AddressEntry(
        urn = urn,
        // The path read back out of the URN the native library returned, never rebuilt here.
        path = MhdaUrn.path(urn).orEmpty(),
        index = index,
        encoded = encoded,
        pubkey = if (spec.hasPubkey) deriver.derivePubkey(walletId, urn) else null,
        labelId = flags?.labelId,
        hidden = flags?.hidden == true,
        walletVersion = if (spec.chain.network == NetworkType.TON) TON_LIST_CONTRACT else null,
        web3Used = false,
        cold = false,
    )

    private companion object {
        /** The contract word of this device's own TON rows: WalletSession derives a TON address under V3R2. */
        const val TON_LIST_CONTRACT = "v3r2"
    }
}
