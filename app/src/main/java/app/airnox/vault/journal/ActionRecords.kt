package app.airnox.vault.journal

/** The entries of the actions outside a signing session: a pairing and its refusals, a desktop forgotten or
 * unpaired, a wallet shared or withdrawn, a wallet added, renamed or deleted, a wrong-password lockout, a storage
 * reset. Never a key, a seed, a phrase, a word of one or a password. */
object ActionRecords {
    /** The desktop [peerId] (its fingerprint) was paired under [peerName] over [transport] (a transport's code). */
    fun paired(atMs: Long, peerId: String, peerName: String, transport: Int): JournalRecord = JournalRecord.of(
        atMs, JournalKind.PAIR, JournalOutcome.PAIRED,
        texts = peer(peerId, peerName),
        numbers = mapOf(JournalField.TRANSPORT to transport.toLong()),
    )

    /** A pairing over [transport] ended unpaired: the person said the codes differed ([refusedByPhone] false), or
     * the phone refused it ([refusedByPhone] true: an active attacker on the wire, or a desktop the scanned card
     * does not name). No peer is named: the static is verified only once the person confirms. */
    fun pairingRefused(atMs: Long, refusedByPhone: Boolean, transport: Int): JournalRecord = JournalRecord.of(
        atMs, JournalKind.PAIR,
        if (refusedByPhone) JournalOutcome.REFUSED_BY_PHONE else JournalOutcome.SAS_REFUSED,
        numbers = mapOf(JournalField.TRANSPORT to transport.toLong()),
    )

    /** The desktop [peerId] is no longer paired: the person forgot it ([byDesktop] false) or the desktop unpaired
     * itself. */
    fun unpaired(
        atMs: Long,
        byDesktop: Boolean,
        peerId: String,
        peerName: String?,
        wallets: Collection<String>,
        walletName: (String) -> String?,
    ): JournalRecord = JournalRecord.of(
        atMs, JournalKind.UNPAIR,
        if (byDesktop) JournalOutcome.UNPAIRED_BY_DESKTOP else JournalOutcome.FORGOTTEN,
        texts = peer(peerId, peerName),
        items = wallets.sorted().map { JournalItem(wallet(it, walletName(it))) },
    )

    /** What a change of the desktop [peerId]'s grant from [before] to [after] did, as the person made it: one
     * entry per wallet, shared first, each set in order. */
    fun bindingsChanged(
        atMs: Long,
        peerId: String,
        peerName: String?,
        before: Set<String>,
        after: Set<String>,
        walletName: (String) -> String?,
    ): List<JournalRecord> =
        (after - before).sorted().map { share(atMs, JournalOutcome.SHARED, it, walletName(it), peerId, peerName) } +
            (before - after).sorted().map {
                share(atMs, JournalOutcome.WITHDRAWN_BY_PERSON, it, walletName(it), peerId, peerName)
            }

    /** The desktop [peerId] asked this phone to stop sharing [walletId] with it, and it no longer is. */
    fun withdrawnByDesktop(atMs: Long, walletId: String, walletName: String?, peerId: String, peerName: String?) =
        share(atMs, JournalOutcome.WITHDRAWN_BY_DESKTOP, walletId, walletName, peerId, peerName)

    /** A wallet entered this phone: created here ([imported] false) or imported; [seedMode] is the stored spelling. */
    fun walletAdded(atMs: Long, imported: Boolean, walletId: String, name: String, seedMode: String) =
        JournalRecord.of(
            atMs, JournalKind.WALLET_ADD, if (imported) JournalOutcome.IMPORTED else JournalOutcome.CREATED,
            texts = wallet(walletId, name) + (JournalField.SEED_MODE to seedMode),
        )

    /** The wallet [walletId] was renamed from [oldName] to [newName]. */
    fun walletRenamed(atMs: Long, walletId: String, oldName: String, newName: String) = JournalRecord.of(
        atMs, JournalKind.WALLET_RENAME, JournalOutcome.RENAMED,
        texts = mapOf(JournalField.WALLET_ID to walletId, JournalField.OLD_NAME to oldName, JournalField.NEW_NAME to newName),
    )

    /** The wallet [walletId], named [name], was marked cold ([cold] true: its seed stays shut at the app unlock) or hot. */
    fun walletMarked(atMs: Long, walletId: String, name: String, cold: Boolean) = JournalRecord.of(
        atMs, JournalKind.WALLET_MARK, if (cold) JournalOutcome.MARKED_COLD else JournalOutcome.MARKED_HOT,
        texts = wallet(walletId, name),
    )

    /** The wallet [walletId], named [name], was deleted from this phone. */
    fun walletDeleted(atMs: Long, walletId: String, name: String) = JournalRecord.of(
        atMs, JournalKind.WALLET_DELETE, JournalOutcome.DELETED, texts = wallet(walletId, name),
    )

    /** [failures] wrong passwords in a row: the next attempt waits [waitMs]. */
    fun lockedOut(atMs: Long, failures: Int, waitMs: Long) = JournalRecord.of(
        atMs, JournalKind.UNLOCK_LOCKOUT, JournalOutcome.LOCKED_OUT,
        numbers = mapOf(JournalField.FAILURES to failures.toLong(), JournalField.WAIT_MS to waitMs),
    )

    /** The storage was reset from epoch [found] (0 when no marker was readable) to [written], removing [wallets]
     * wallets. */
    fun storageReset(atMs: Long, found: Long, written: Long, wallets: Int) = JournalRecord.of(
        atMs, JournalKind.STORAGE_RESET, JournalOutcome.RESET,
        numbers = mapOf(
            JournalField.EPOCH_FOUND to found, JournalField.EPOCH_WRITTEN to written, JournalField.COUNT to wallets.toLong(),
        ),
    )

    private fun share(
        atMs: Long,
        outcome: JournalOutcome,
        walletId: String,
        walletName: String?,
        peerId: String,
        peerName: String?,
    ) = JournalRecord.of(atMs, JournalKind.WALLET_SHARE, outcome, texts = wallet(walletId, walletName) + peer(peerId, peerName))

    private fun wallet(id: String, name: String?): Map<JournalField, String> = buildMap {
        put(JournalField.WALLET_ID, id)
        if (!name.isNullOrEmpty()) put(JournalField.WALLET_NAME, name)
    }

    private fun peer(id: String, name: String?): Map<JournalField, String> = buildMap {
        put(JournalField.PEER_ID, id)
        if (!name.isNullOrEmpty()) put(JournalField.PEER_NAME, name)
    }
}

/** Queue what [build] makes on [sink]'s journal, best effort: a fault in either is swallowed, so a hook never
 * fails the action it records, and no journal at all records nothing. */
fun recordQuietly(sink: () -> JournalSink?, build: () -> JournalRecord) {
    runCatching { sink()?.record(build()) }
}
