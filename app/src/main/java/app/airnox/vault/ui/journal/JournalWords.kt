package app.airnox.vault.ui.journal

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import app.airnox.vault.R
import app.airnox.vault.chain.NetworkNames
import app.airnox.vault.journal.DurableResult
import app.airnox.vault.journal.JournalField
import app.airnox.vault.journal.JournalGapReason
import app.airnox.vault.journal.JournalItem
import app.airnox.vault.journal.JournalKind
import app.airnox.vault.journal.JournalOutcome
import app.airnox.vault.journal.JournalRecord
import app.airnox.vault.text.ProtocolText
import app.airnox.vault.text.UiMessage
import app.airnox.vault.transport.SapSession
import app.airnox.vault.transport.SapSession.ScreenedOperation.AmountUnit
import app.airnox.vault.ui.components.middleTruncate
import app.airnox.vault.ui.session.AmountReading
import app.airnox.vault.ui.session.head
import app.airnox.vault.ui.session.rawLine
import app.airnox.vault.ui.session.readAmount

/* What the journal screen says about an entry, as resources and values, never a sentence built in code: the row's
 * title, its second and third lines, its badge, and the entry's own page. Pure, so the JVM tests pin every word to
 * a resource. Protocol values (a network key, an address, an amount, a hash) are placed through ProtocolText. */

/** The badge's colour role: the theme's success, warning, danger, or the neutral tertiary one. */
enum class JournalRole { SUCCESS, WARNING, DANGER, NEUTRAL }

/** A value on an entry's page: our words, a protocol value in monospace, an address on its network's key, or a
 * figure beside its unit. */
sealed interface JournalValue {
    data class Words(val message: UiMessage) : JournalValue

    data class Protocol(val text: String) : JournalValue

    data class Address(val text: String, val network: String?) : JournalValue

    data class Figure(val text: String, val message: UiMessage, val raw: UiMessage? = null) : JournalValue
}

/** One line of an entry's page: [label] is one string that places the value ("Fee cap: %1$s"). */
data class JournalDetailRow(@StringRes val label: Int, val value: JournalValue)

/** An entry's own page: its number [seq] and moment [atMs] at the top, the [wallet] it names (marked when
 * deleted), the [title] that says what happened, then its [rows]. */
data class JournalDetail(
    val seq: Long,
    val atMs: Long,
    val wallet: UiMessage?,
    val title: UiMessage,
    val rows: List<JournalDetailRow>,
)

/** The colour role of [line]'s badge: a deleted wallet's period of use is neutral whatever its outcome. */
fun roleOf(line: JournalLine): JournalRole = if (line.greyed) JournalRole.NEUTRAL else roleOf(line.entry.record.outcome)

fun roleOf(outcome: JournalOutcome): JournalRole = when (outcome) {
    JournalOutcome.SIGNED, JournalOutcome.APPROVED, JournalOutcome.PAIRED, JournalOutcome.SHARED,
    JournalOutcome.CREATED, JournalOutcome.IMPORTED, JournalOutcome.CONFIRMED, JournalOutcome.DONE,
    -> JournalRole.SUCCESS
    JournalOutcome.TIMED_OUT, JournalOutcome.HELD_EXPIRED, JournalOutcome.CANCELLED, JournalOutcome.LOCKED_OUT,
    JournalOutcome.LATE, JournalOutcome.RESET, JournalOutcome.LOST,
    -> JournalRole.WARNING
    JournalOutcome.DECLINED, JournalOutcome.DECLINED_BY_RULE, JournalOutcome.SIGN_FAILED,
    JournalOutcome.DEVICE_FAULT, JournalOutcome.JOURNAL_REFUSED, JournalOutcome.SAS_REFUSED,
    JournalOutcome.REFUSED_BY_PHONE,
    -> JournalRole.DANGER
    JournalOutcome.REPORTED, JournalOutcome.WITHDRAWN, JournalOutcome.LINK_CLOSED, JournalOutcome.ABANDONED,
    JournalOutcome.APP_LOCKED, JournalOutcome.FORGOTTEN, JournalOutcome.UNPAIRED_BY_DESKTOP,
    JournalOutcome.WITHDRAWN_BY_PERSON, JournalOutcome.WITHDRAWN_BY_DESKTOP, JournalOutcome.RENAMED,
    JournalOutcome.DELETED, JournalOutcome.MARKED_COLD, JournalOutcome.MARKED_HOT,
    -> JournalRole.NEUTRAL
}

/** The kind's icon in the row's badge. */
@DrawableRes
fun iconOf(kind: JournalKind): Int = when (kind) {
    JournalKind.TX_SIGN, JournalKind.AUTO_CONFIRM -> R.drawable.ic_key
    JournalKind.TX_BROADCAST -> R.drawable.ic_broadcast
    JournalKind.MSG_SIGN -> R.drawable.ic_message
    JournalKind.META_CONFIRM -> R.drawable.ic_unsigned_tx
    JournalKind.PAIR, JournalKind.UNPAIR -> R.drawable.ic_desktop
    JournalKind.WALLET_SHARE -> R.drawable.ic_cloud_upload
    JournalKind.WALLET_ADD -> R.drawable.ic_add
    JournalKind.WALLET_RENAME -> R.drawable.ic_edit
    JournalKind.WALLET_DELETE -> R.drawable.ic_trash
    JournalKind.ADDRESS_VERIFY -> R.drawable.ic_shield
    JournalKind.UNLOCK_LOCKOUT, JournalKind.PASSWORD_CHANGE, JournalKind.WALLET_MARK -> R.drawable.ic_lock
    JournalKind.STORAGE_RESET -> R.drawable.ic_update
    JournalKind.JOURNAL_GAP -> R.drawable.ic_exclamation_circle
    JournalKind.PHRASE_SHOWN -> R.drawable.ic_question_circle
}

/** The word a Kind group is named by, on its field and in the filter sheet. */
@StringRes
fun wordOf(kind: JournalKindFilter): Int = when (kind) {
    JournalKindFilter.ALL -> R.string.journal_filter_all
    JournalKindFilter.SIGNATURES -> R.string.journal_kind_signatures
    JournalKindFilter.REQUESTS -> R.string.journal_kind_requests
    JournalKindFilter.ADDRESSES -> R.string.journal_kind_addresses
    JournalKindFilter.DEVICES -> R.string.journal_kind_devices
    JournalKindFilter.WALLETS -> R.string.journal_kind_wallets
    JournalKindFilter.SECURITY -> R.string.journal_kind_security
}

/** The one line under a Kind group's word in the filter sheet: what the group holds. */
@StringRes
fun hintOf(kind: JournalKindFilter): Int = when (kind) {
    JournalKindFilter.ALL -> R.string.journal_kind_all_hint
    JournalKindFilter.SIGNATURES -> R.string.journal_kind_signatures_hint
    JournalKindFilter.REQUESTS -> R.string.journal_kind_requests_hint
    JournalKindFilter.ADDRESSES -> R.string.journal_kind_addresses_hint
    JournalKindFilter.DEVICES -> R.string.journal_kind_devices_hint
    JournalKindFilter.WALLETS -> R.string.journal_kind_wallets_hint
    JournalKindFilter.SECURITY -> R.string.journal_kind_security_hint
}

/** The row's title: what happened, in one sentence of ours; a desktop goes by [peerName] when one is given. */
fun titleOf(record: JournalRecord, peerName: String? = null): UiMessage {
    val t = record.texts
    val wallet = name(t[JournalField.WALLET_NAME])
    val peer = peerOf(record, peerName)
    return when (record.kind) {
        JournalKind.TX_SIGN, JournalKind.MSG_SIGN -> signingTitle(record)
        JournalKind.TX_BROADCAST -> UiMessage.of(R.string.journal_broadcast_reported)
        JournalKind.PAIR -> when (record.outcome) {
            JournalOutcome.SAS_REFUSED -> UiMessage.of(R.string.journal_pair_refused)
            JournalOutcome.REFUSED_BY_PHONE -> UiMessage.of(R.string.journal_pair_refused_by_phone)
            else -> UiMessage.of(R.string.journal_paired, peer)
        }
        JournalKind.UNPAIR -> when (record.outcome) {
            JournalOutcome.UNPAIRED_BY_DESKTOP -> UiMessage.of(R.string.journal_unpaired_by_desktop, peer)
            else -> UiMessage.of(R.string.journal_unpaired, peer)
        }
        JournalKind.WALLET_SHARE -> when (record.outcome) {
            JournalOutcome.SHARED -> UiMessage.of(R.string.journal_shared, wallet, peer)
            JournalOutcome.WITHDRAWN_BY_DESKTOP -> UiMessage.of(R.string.journal_withdrawn_by_desktop, wallet, peer)
            else -> UiMessage.of(R.string.journal_withdrawn, wallet, peer)
        }
        JournalKind.WALLET_ADD -> when (record.outcome) {
            JournalOutcome.IMPORTED -> UiMessage.of(R.string.journal_wallet_imported, wallet)
            else -> UiMessage.of(R.string.journal_wallet_created, wallet)
        }
        JournalKind.WALLET_RENAME ->
            UiMessage.of(R.string.journal_wallet_renamed, name(t[JournalField.OLD_NAME]), name(t[JournalField.NEW_NAME]))
        JournalKind.WALLET_MARK -> when (record.outcome) {
            JournalOutcome.MARKED_COLD -> UiMessage.of(R.string.journal_wallet_marked_cold, wallet)
            else -> UiMessage.of(R.string.journal_wallet_marked_hot, wallet)
        }
        JournalKind.WALLET_DELETE -> UiMessage.of(R.string.journal_wallet_deleted, wallet)
        JournalKind.ADDRESS_VERIFY -> when (record.outcome) {
            JournalOutcome.CONFIRMED -> UiMessage.of(R.string.journal_address_verified, networkOf(record))
            else -> UiMessage.of(R.string.journal_address_not_confirmed, networkOf(record))
        }
        JournalKind.UNLOCK_LOCKOUT -> {
            val failures = (record.numbers[JournalField.FAILURES] ?: 0L).toInt()
            UiMessage.counted(R.plurals.journal_lockout, failures, failures, waitOf(record))
        }
        JournalKind.STORAGE_RESET ->
            (record.numbers[JournalField.COUNT] ?: 0L).toInt().let { UiMessage.counted(R.plurals.journal_storage_reset, it) }
        JournalKind.JOURNAL_GAP -> {
            val count = record.numbers[JournalField.COUNT]
            if (record.numbers[JournalField.GAP_REASON] == JournalGapReason.KEY_LOST.code || count == null) {
                UiMessage.of(R.string.journal_gap_key_lost)
            } else {
                UiMessage.counted(R.plurals.journal_gap, count.toInt())
            }
        }
        JournalKind.PASSWORD_CHANGE, JournalKind.PHRASE_SHOWN, JournalKind.AUTO_CONFIRM, JournalKind.META_CONFIRM ->
            UiMessage.of(R.string.journal_unknown)
    }
}

private fun signingTitle(record: JournalRecord): UiMessage {
    val network = networkOf(record)
    val message = record.kind == JournalKind.MSG_SIGN
    val id = when (record.outcome) {
        JournalOutcome.SIGNED -> if (message) R.string.journal_msg_signed else R.string.journal_tx_signed
        JournalOutcome.APPROVED -> R.string.journal_tx_approved_no_result
        JournalOutcome.SIGN_FAILED -> R.string.journal_tx_sign_failed
        JournalOutcome.LATE -> R.string.journal_tx_late
        JournalOutcome.DEVICE_FAULT -> R.string.journal_tx_device_fault
        JournalOutcome.DECLINED -> R.string.journal_tx_declined
        JournalOutcome.DECLINED_BY_RULE -> R.string.journal_tx_declined_by_rule
        JournalOutcome.TIMED_OUT -> R.string.journal_tx_timed_out
        JournalOutcome.HELD_EXPIRED -> R.string.journal_tx_expired_unopened
        JournalOutcome.WITHDRAWN -> R.string.journal_tx_withdrawn
        JournalOutcome.LINK_CLOSED -> R.string.journal_tx_link_closed
        JournalOutcome.ABANDONED -> R.string.journal_tx_abandoned
        JournalOutcome.APP_LOCKED -> R.string.journal_tx_app_locked
        JournalOutcome.JOURNAL_REFUSED -> R.string.journal_tx_journal_refused
        else -> R.string.journal_unknown
    }
    return if (id == R.string.journal_unknown) UiMessage.of(id) else UiMessage.of(id, network)
}

/** The row's second line: the wallet and the desktop, as many of them as the entry names; a deleted wallet's name
 * is marked. A refused pairing names no desktop, so it says the transport. */
fun subtitleOf(line: JournalLine): UiMessage? {
    val r = line.entry.record
    val walletName = r.texts[JournalField.WALLET_NAME]
        ?.let { if (line.greyed) UiMessage.of(R.string.journal_wallet_deleted_mark, it) else UiMessage.Verbatim(it) }
    val peer = (line.peerName ?: r.texts[JournalField.PEER_NAME])
        ?.let { UiMessage.Verbatim(peerOf(r, line.peerName)) }
    val over = transportOf(r)?.let { UiMessage.of(it) }
    val second = peer ?: over
    return when {
        walletName != null && second != null -> UiMessage.of(R.string.journal_line_pair, walletName, second)
        walletName != null -> walletName
        r.kind == JournalKind.PAIR && peer != null && over != null -> UiMessage.of(R.string.journal_line_pair, peer, over)
        else -> second
    }
}

/** The row's third line, for a signature: the first payee and what it was sent, as the device derived them and as
 * the confirm screen read it ([readingOf]): a verified token's figure with its symbol, a coin's with its ticker,
 * else the figure alone, marked as a token's where it is one. */
fun amountLineOf(record: JournalRecord): UiMessage? {
    if (!record.signing) return null
    val item = record.items.firstOrNull { it.texts[JournalField.TO] != null } ?: return null
    val to = ProtocolText.of(middleTruncate(item.texts.getValue(JournalField.TO)))
    val reading = readingOf(item, record) ?: return UiMessage.of(R.string.journal_line_to, to)
    val token = reading.name == null && item.texts[JournalField.UNIT]?.startsWith(UNIT_TOKEN) == true
    return UiMessage.of(if (token) R.string.journal_line_token else R.string.journal_line_amount, reading.head(), to)
}

/** An item's amount on its page ([readingOf], [valueOf]); null with no amount. */
internal fun amountValueOf(item: JournalItem, record: JournalRecord): JournalValue? = readingOf(item, record)?.let(::valueOf)

/** An item's fee cap, which is paid in its network's coin whatever the item sends ([valueOf]); null with no fee. */
internal fun feeValueOf(item: JournalItem, record: JournalRecord): JournalValue? {
    val raw = item.texts[JournalField.FEE] ?: return null
    return valueOf(readAmount(networkKeyOf(item, record), AmountUnit.NATIVE, raw) ?: AmountReading(raw, null, null, null))
}

// [reading] on an entry's page: its figure as the row names it, a long press copying the bare figure, with the raw
// figure in its unit on a line under it; the raw figure alone when it has no scale here.
private fun valueOf(reading: AmountReading): JournalValue =
    reading.figure?.let { JournalValue.Figure(it, reading.head(), reading.rawLine()) } ?: JournalValue.Protocol(reading.raw)

/** An item's amount as the confirm screen reads it ([readAmount]), from what the entry recorded: its UNIT
 * (`native`; `token`, counted in the item's CONTRACT; `token_swap`, a token amount the CONTRACT does not count, a
 * swap's router; either with `/<decimals>` when the signed bytes stated the scale), its AMOUNT and its network. */
internal fun readingOf(item: JournalItem, record: JournalRecord): AmountReading? {
    val raw = item.texts[JournalField.AMOUNT] ?: return null
    val unit = item.texts[JournalField.UNIT]
    val network = networkKeyOf(item, record)
    val bare = AmountReading(raw, null, null, null)
    if (unit == UNIT_NATIVE) return readAmount(network, AmountUnit.NATIVE, raw) ?: bare
    if (unit == UNIT_NATIVE_ALL) return readAmount(network, AmountUnit.NATIVE, raw)?.copy(name = null) ?: bare
    val word = unit?.substringBefore('/') ?: return bare
    val stated = when {
        '/' !in unit -> -1
        else -> unit.substringAfter('/').toIntOrNull()?.takeIf { it in 0..MAX_STATED_SCALE } ?: return bare
    }
    val token = when (word) {
        UNIT_TOKEN -> item.texts[JournalField.CONTRACT]
        UNIT_TOKEN_SWAP -> null
        else -> return bare
    }
    return readAmount(network, AmountUnit.TOKEN, raw, stated, token) ?: bare
}

// The network key an item names, else its entry's.
private fun networkKeyOf(item: JournalItem, record: JournalRecord): String =
    item.texts[JournalField.NETWORK] ?: record.texts[JournalField.NETWORK].orEmpty()

/** The entry's own page: the desktop and how it was reached, how the operation ended, what it was about, each item
 * the device derived, and the desktop's report of the broadcast. */
fun detailOf(line: JournalLine): JournalDetail {
    val r = line.entry.record
    val t = r.texts
    val n = r.numbers
    val wallet = t[JournalField.WALLET_NAME]?.let { name ->
        if (line.greyed) UiMessage.of(R.string.journal_wallet_deleted_mark, name) else UiMessage.Verbatim(name)
    }
    val rows = buildList {
        val recorded = t[JournalField.PEER_NAME]?.takeIf { it.isNotBlank() }
        val shown = line.peerName ?: recorded
        shown?.let { add(words(R.string.journal_field_desktop, it)) }
        if (recorded != null && shown?.trim() != recorded.trim()) add(words(R.string.journal_field_recorded_as, recorded))
        transportOf(r)?.let { add(JournalDetailRow(R.string.journal_field_transport, JournalValue.Words(UiMessage.of(it)))) }
        endOf(r)?.let { add(JournalDetailRow(R.string.journal_field_outcome, JournalValue.Words(it))) }
        if (JournalField.NETWORK_TITLE in t) add(words(R.string.journal_field_network, networkOf(r)))
        t[JournalField.ADDRESS]?.let { add(JournalDetailRow(R.string.journal_field_address, JournalValue.Address(it, t[JournalField.NETWORK]))) }
        t[JournalField.URN]?.let { add(protocol(R.string.journal_field_path, it)) }
        t[JournalField.CONTRACT_VERSION]?.let { add(protocol(R.string.journal_field_contract_version, it)) }
        t[JournalField.MESSAGE_KIND]?.let { add(protocol(R.string.journal_field_message_kind, it)) }
        n[JournalField.MESSAGE_BYTES]?.let { add(protocol(R.string.journal_field_message_bytes, it.toString())) }
        t[JournalField.MESSAGE_SHA256]?.let { add(protocol(R.string.journal_field_message_sha256, it)) }
        t[JournalField.MESSAGE_EXCERPT]?.let { add(protocol(R.string.journal_field_message, it)) }
        t[JournalField.OLD_NAME]?.let { add(words(R.string.journal_field_old_name, it)) }
        t[JournalField.NEW_NAME]?.let { add(words(R.string.journal_field_new_name, it)) }
        t[JournalField.SEED_MODE]?.let { add(protocol(R.string.journal_field_seed, it)) }
        n[JournalField.FAILURES]?.let { add(protocol(R.string.journal_field_failures, it.toString())) }
        if (n[JournalField.WAIT_MS] != null) add(protocol(R.string.journal_field_wait, waitOf(r)))
        n[JournalField.EPOCH_FOUND]?.let { add(protocol(R.string.journal_field_epoch_found, it.toString())) }
        n[JournalField.EPOCH_WRITTEN]?.let { add(protocol(R.string.journal_field_epoch_written, it.toString())) }
        n[JournalField.COUNT]?.let { add(protocol(R.string.journal_field_count, it.toString())) }
        r.items.forEach { addAll(itemRows(it, r)) }
        n[JournalField.ITEMS_TOTAL]?.let { add(protocol(R.string.journal_field_items_total, it.toString())) }
        if (r.kind == JournalKind.TX_BROADCAST) t[JournalField.TX_HASH]?.let { add(protocol(R.string.journal_field_tx_hash, it)) }
        line.broadcast?.let { b ->
            add(JournalDetailRow(R.string.journal_field_broadcast, JournalValue.Words(UiMessage.of(R.string.journal_broadcast_reported))))
            b.record.texts[JournalField.TX_HASH]?.let { add(protocol(R.string.journal_field_tx_hash, it)) }
        }
        t[JournalField.PEER_ID]?.let { add(protocol(R.string.journal_field_fingerprint, it)) }
    }
    return JournalDetail(line.entry.seq, r.atMs, wallet, titleOf(r, line.peerName), rows)
}

/** How a signature, a verification or a refusal ended, in a sentence; null where the title says it all. */
fun endOf(record: JournalRecord): UiMessage? = when (record.outcome) {
    JournalOutcome.DECLINED -> UiMessage.of(R.string.journal_end_user)
    JournalOutcome.CANCELLED -> UiMessage.of(R.string.journal_end_user_cancelled)
    JournalOutcome.TIMED_OUT, JournalOutcome.HELD_EXPIRED -> UiMessage.of(R.string.journal_end_window)
    JournalOutcome.WITHDRAWN -> UiMessage.of(R.string.journal_end_withdrawn)
    JournalOutcome.LINK_CLOSED -> UiMessage.of(R.string.journal_end_link)
    JournalOutcome.APP_LOCKED -> UiMessage.of(R.string.journal_end_lock)
    JournalOutcome.ABANDONED -> UiMessage.of(R.string.journal_end_abandoned)
    JournalOutcome.DECLINED_BY_RULE ->
        UiMessage.of(R.string.journal_end_rule, record.texts[JournalField.RULE_TEXT].orEmpty())
    JournalOutcome.JOURNAL_REFUSED -> UiMessage.of(
        when (record.numbers[JournalField.JOURNAL_FAULT]) {
            DurableResult.Cause.STORAGE.code -> R.string.journal_refused_storage
            DurableResult.Cause.KEY_NOT_HELD.code -> R.string.journal_refused_locked
            else -> R.string.journal_refused_fault
        },
    )
    else -> null
}

// An item's lines: its addresses as blocks, its amount and fee, and its own path, network and wallet contract, the last
// two only where they differ from the entry's.
private fun itemRows(item: JournalItem, record: JournalRecord): List<JournalDetailRow> = buildList {
    val t = item.texts
    val network = networkKeyOf(item, record).takeIf { it.isNotEmpty() }
    t[JournalField.TO]?.let { add(JournalDetailRow(R.string.journal_field_to, JournalValue.Address(it, network))) }
    amountValueOf(item, record)?.let { add(JournalDetailRow(R.string.journal_field_amount, it)) }
    t[JournalField.CONTRACT]?.let { add(protocol(R.string.journal_field_contract, it)) }
    feeValueOf(item, record)?.let { add(JournalDetailRow(R.string.journal_field_fee, it)) }
    t[JournalField.FROM]?.let { add(JournalDetailRow(R.string.journal_field_from, JournalValue.Address(it, network))) }
    t[JournalField.URN]?.let { add(protocol(R.string.journal_field_path, it)) }
    t[JournalField.NETWORK]?.takeIf { it != record.texts[JournalField.NETWORK] }?.let {
        add(words(R.string.journal_field_network, NetworkNames.inSentence(it)))
    }
    t[JournalField.CONTRACT_VERSION]?.takeIf { it != record.texts[JournalField.CONTRACT_VERSION] }?.let {
        add(protocol(R.string.journal_field_contract_version, it))
    }
    t[JournalField.WALLET_NAME]?.let { add(words(R.string.journal_field_wallet, it)) }
    t[JournalField.DIGEST]?.let { add(protocol(R.string.journal_field_digest, it)) }
    t[JournalField.FINDINGS]?.let { add(protocol(R.string.journal_field_findings, it)) }
}

private fun words(@StringRes label: Int, value: String) = JournalDetailRow(label, JournalValue.Words(UiMessage.Verbatim(value)))

private fun protocol(@StringRes label: Int, value: String) = JournalDetailRow(label, JournalValue.Protocol(value))

// A name as the entry kept it; the journal never stores an empty one, but a record from a writer that did reads as "".
private fun name(value: String?): String = value.orEmpty()

private fun peerOf(record: JournalRecord, peerName: String?): String =
    peerName?.takeIf { it.isNotBlank() }
        ?: record.texts[JournalField.PEER_NAME]?.takeIf { it.isNotBlank() }
        ?: ProtocolText.of(record.texts[JournalField.PEER_ID].orEmpty())

// The recorded key's name first, so a row reads with the name the dictionary gives it today; the title recorded at
// signing only for a row without a key.
private fun networkOf(record: JournalRecord): String =
    record.texts[JournalField.NETWORK]?.let(NetworkNames::inSentence)
        ?: ProtocolText.caption(record.texts[JournalField.NETWORK_TITLE].orEmpty())

@StringRes
private fun transportOf(record: JournalRecord): Int? = when (record.numbers[JournalField.TRANSPORT]?.toInt()) {
    SapSession.Transport.BLE.code -> R.string.journal_over_ble
    SapSession.Transport.QR.code -> R.string.journal_over_qr
    SapSession.Transport.NFC.code -> R.string.journal_over_nfc
    else -> null
}

// A lockout's wait as minutes and seconds, ASCII digits, isolated.
private fun waitOf(record: JournalRecord): String {
    val s = (record.numbers[JournalField.WAIT_MS] ?: 0L).coerceAtLeast(0L) / 1000L
    return ProtocolText.of("%d:%02d".format(java.util.Locale.ROOT, s / 60, s % 60))
}

private const val UNIT_NATIVE = "native"
private const val UNIT_NATIVE_ALL = "native_all"
private const val UNIT_TOKEN = "token"
private const val UNIT_TOKEN_SWAP = "token_swap"

// A stated scale is a byte in the signed bytes (an SPL token's decimals).
private const val MAX_STATED_SCALE = 255
