package app.airnox.vault.wallet

/** The address-book document a session serves for one wallet, read when a desktop connects, so one session serves
 * one snapshot. Empty when none was written; null when it could not be read, and then nothing is served. */
object SessionAddressBooks {

    fun documentFor(repository: AddressMetaRepository?, walletId: String): ByteArray? {
        if (repository == null) return null
        return try {
            repository.loadDocument(walletId) ?: ByteArray(0)
        } catch (e: Exception) {
            null
        }
    }
}
