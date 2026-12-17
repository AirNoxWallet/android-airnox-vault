package app.airnox.vault.wallet

/** The URNs the device would derive for a coordinate range, asked of the native library and never built here. A
 * refusal is null, not an exception: some coordinates are undefined. */
object DeviceAddressPaths {

    init {
        System.loadLibrary("airnox_vault")
    }

    /** The URNs for [count] leaves of [chainKey] from [start], or null when the device declines. For the BIP
     * families the range walks address indices, for SLIP-10 accounts. */
    fun batchUrns(
        walletId: String,
        chainKey: String,
        account: Int = 0,
        change: Boolean = false,
        start: Int = 0,
        count: Int = 1,
    ): List<String>? = nativeBatchUrns(walletId, chainKey, account, change, start, count)?.toList()

    private external fun nativeBatchUrns(
        walletId: String,
        chainKey: String,
        account: Int,
        change: Boolean,
        start: Int,
        count: Int,
    ): Array<String>?
}
