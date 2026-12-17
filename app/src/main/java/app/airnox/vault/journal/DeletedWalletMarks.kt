package app.airnox.vault.journal

/** Which entries are drawn grey as "wallet deleted": those up to the wallet's last delete entry, or of a wallet
 * that is not among [live] now. A re-added wallet's newer entries are normal. */
class DeletedWalletMarks(private val live: Set<String>) {
    private val deletedLater = HashSet<String>()
    private var last: Long? = null

    /** Whether [entry], the next older one than any before it, is drawn as a deleted wallet's. */
    fun greyed(entry: JournalEntry): Boolean {
        last?.let { require(entry.seq < it) { "journal marks: entries out of order" } }
        last = entry.seq
        val id = entry.record.texts[JournalField.WALLET_ID] ?: return false
        if (entry.record.kind == JournalKind.WALLET_DELETE) deletedLater += id
        return id in deletedLater || id !in live
    }
}
