package app.airnox.vault.ui.session

import app.airnox.vault.R
import app.airnox.vault.text.RequestText
import app.airnox.vault.text.UiMessage
import app.airnox.vault.transport.SapSession
import app.airnox.vault.ui.address.DeviceChains
import app.airnox.vault.wallet.MhdaUrn
import app.airnox.vault.wallet.WalletStore
import java.util.Locale

/** The DISPLAY projection of [SapSession.PendingSignature], what the confirm screen renders and nothing else. The
 * desktop-attested `meta` is not here (the core does not parse it), and the screen must keep a derived amount and
 * a claimed one apart. */
data class DeviceSignRequest(
    val token: Long,
    val kind: SapSession.PendingSignature.Kind,
    val walletId: String,
    val items: List<Item>,
    /** What the device worked out about the WHOLE transaction, rendered ONCE above the per-item cards. */
    val transaction: SapSession.ScreenedTransaction?,
    val messageKind: String,
    /** The body when it is honestly text ([printableText]), else null; a permission's reading of its members. */
    val messageText: String?,
    /** The body as hex, always there: the floor, not a debug aid. Empty only for a token permission ([isPermit]),
     * whose text is the device's own reading of the typed data and not the bytes the request carried. */
    val messageHex: String,
    val undisplayable: Undisplayable?,
    /** The system rules' verdict: with [policyBlocked] the screen offers only Decline, [policyRefusal] is the
     * rule's sentence, and [policyFindings] are all its findings. */
    val policyBlocked: Boolean = false,
    val policyRefusal: String = "",
    val policyFindings: List<SapSession.ScreenedOperation.Finding> = emptyList(),
    /** The TON wallet contract the request states, as the core checked it against the signed body ("v4r2"); empty
     * when it states none. */
    val walletVersion: String = "",
    /** The name this device keeps for the wallet [walletId] names; empty when it holds none under that id. */
    val walletName: String = "",
) {
    /** [walletVersion] the way the desktop names the contract ("V4R2"); empty when none is stated. */
    val contractLabel: String get() = contractLabel(walletVersion)

    /** Why a request cannot be shown, as the message of the screen's refusal. */
    data class Undisplayable(val reason: UiMessage)

    /** One signature this approval would produce. Approving a transaction is all-or-nothing over every item. */
    data class Item(
        val urn: String,
        val chainKey: String,
        val chainTitle: String,
        /** A test network, which the confirm screen marks as one. */
        val testnet: Boolean = false,
        /** The digest as hex; empty for a message kind whose digest IS its body ([digestIsBody]), shown once below. */
        val digestHex: String,
        val digestProfileId: String,
        /** What the device worked out about THIS item, or null for a message other than a token permission (there
         * is no operation to read). */
        val screening: SapSession.ScreenedOperation?,
        /** The account the funds leave under the stated contract, derived on this device; empty when none is stated. */
        val fromAddress: String = "",
    ) {
        /** The `dp:` segment of the URN — the derivation path, the most human-legible part of it. */
        val derivationPath: String get() = segment("dp") ?: ""

        /** The `dt:` segment — the derivation scheme (bip44 / bip84 / slip10 / root). */
        val derivationType: String get() = segment("dt") ?: ""

        // One reader for the whole app (see [MhdaUrn]); display-only either way, the digest is what signs.
        private fun segment(label: String): String? = MhdaUrn.segment(urn, label)
    }

    /** Whether every item is on a test network, so the request as a whole is marked as one, above what it does. All of
     * them are asked, so that a real network could not stand under the mark. */
    val onTestNetwork: Boolean get() = items.isNotEmpty() && items.all { it.testnet }

    /** Whether this is a whole-transaction approval (all items at once) rather than a single message. */
    val isTransaction: Boolean get() = kind == SapSession.PendingSignature.Kind.TRANSACTION

    /** Whether this is a signed token permission (EIP-712: Permit, Permit2): a message whose one item carries the
     * allowance the device read from it. */
    val isPermit: Boolean get() = !isTransaction && isPermitKind(messageKind)

    /** Whether the device read the whole transaction, so that what it does is shown once above the items. An item it
     * could not read is then one input of a transaction that was read. */
    val describedAbove: Boolean
        get() = transaction?.derivation == SapSession.ScreenedOperation.Derivation.DERIVED

    /** Whether some item signed as an operation (a transaction, a token permission) is one the device could not read
     * ([isRead]) and no transaction above describes. A call it read but does not recognise is not unread: it is shown
     * with its warning. */
    val hasUnreadItem: Boolean
        get() = (isTransaction || isPermit) && !describedAbove && items.any { !isRead(it.screening) }

    /** Whether a finding, of an item, of the transaction or of the filter, demands the acknowledgement. */
    private val findingRequiresAcknowledgement: Boolean
        get() = items.any { it.screening?.requiresAcknowledgement == true } ||
            transaction?.requiresAcknowledgement == true ||
            policyFindings.any { it.severity == SapSession.ScreenedOperation.Severity.MUST_ACKNOWLEDGE }

    /** Whether the user must acknowledge something explicitly before this may be accepted: a finding that demands it,
     * or an item the device could not read ([hasUnreadItem]). ONE such item makes the whole request demand it. A screen
     * must not add conditions of its own, and must not offer an enabled Accept while it holds. */
    val requiresAcknowledgement: Boolean
        get() = findingRequiresAcknowledgement || hasUnreadItem

    /** Whether the acknowledgement is for an unread item alone, so the tick says the device cannot show what this does.
     * When a finding demands it too, the tick keeps the danger wording. */
    val acknowledgesUnreadItemOnly: Boolean
        get() = hasUnreadItem && !findingRequiresAcknowledgement

    companion object {

        /** The largest message body this screen will render. Generous for every human-readable signing domain this
         * build serves (eip191 / tron_msg_v2 / sui_msg / solana_msg are sign-in strings and short payloads) and
         * far below the wire's `maxMessageSize`, which is sized for meta pages, not for one text node. */
        const val MAX_DISPLAY_BODY_BYTES: Int = 4096

        /** The largest reading of a token permission this screen will render, every signed member on its line. */
        const val MAX_DISPLAY_PERMIT_BYTES: Int = 16384

        /** The most bytes of a [messageKind] body this screen will render; a larger one is refused. */
        fun displayLimit(messageKind: String): Int =
            if (isPermitKind(messageKind)) MAX_DISPLAY_PERMIT_BYTES else MAX_DISPLAY_BODY_BYTES

        private fun isPermitKind(messageKind: String): Boolean = messageKind == EIP712

        /** Whether a message kind's digest is its body verbatim (solana_msg: PureEdDSA over the raw bytes). Such a
         * digest is not hex-encoded into [Item.digestHex] nor journalled as one: the body is shown once, as the
         * message, and an oversized one is never encoded at all. */
        fun digestIsBody(messageKind: String): Boolean = messageKind == SOLANA_MSG

        private const val SOLANA_MSG = "solana_msg"
        private const val EIP712 = "eip712"

        /** The name a screen shows for [chainKey]: [DeviceChains.nameOf]'s title. */
        fun chainTitle(chainKey: String): String = DeviceChains.nameOf(chainKey).title

        /** A TON contract word ("v4r2") as the desktop names it ("V4R2"); a protocol value, never localised. */
        fun contractLabel(word: String): String = word.uppercase(Locale.ROOT)

        /** Project a pending request for display. Pure: no native call, no I/O — safe on any thread. */
        fun of(pending: SapSession.PendingSignature): DeviceSignRequest {
            val n = pending.urns.size
            val isMessage = pending.kind == SapSession.PendingSignature.Kind.MESSAGE
            val isPermit = isMessage && isPermitKind(pending.messageKind)
            // A MESSAGE carries no screening (there is no operation to read) unless it is a token permission, which
            // carries the one allowance it grants; a TRANSACTION carries one entry per item, ALWAYS — an item whose
            // family this build cannot decode is present and says so rather than being omitted.
            val stated = pending.walletVersion.isNotEmpty()
            val aligned = n > 0 &&
                pending.chainKeys.size == n &&
                pending.digests.size == n &&
                pending.digestProfileIds.size == n &&
                pending.screening.size == (if (isMessage && !isPermit) 0 else n) &&
                (!isPermit || isReadPermit(pending)) &&
                pending.fromAddresses.size == (if (stated) n else 0) &&
                !(isMessage && stated)
            val oversized = isMessage && pending.messageBody.size > displayLimit(pending.messageKind)
            val bodyIsDigest = isMessage && digestIsBody(pending.messageKind)
            // Do not decode or hex-encode a body we have already refused: that work is the denial of service.
            val body = if (oversized) ByteArray(0) else pending.messageBody
            val text = if (isPermit) utf8Text(body) else printableText(body)
            val reason = when {
                !aligned -> Undisplayable(UiMessage.of(R.string.session_undisplayable_ragged))
                oversized -> Undisplayable(
                    UiMessage.counted(R.plurals.session_undisplayable_oversized, pending.messageBody.size),
                )
                isPermit && text == null -> Undisplayable(UiMessage.of(R.string.session_undisplayable_ragged))
                else -> null
            }
            val items = if (!aligned) {
                emptyList()
            } else {
                (0 until n).map { i ->
                    val name = DeviceChains.nameOf(pending.chainKeys[i])
                    Item(
                        urn = pending.urns[i],
                        chainKey = pending.chainKeys[i],
                        chainTitle = name.title,
                        testnet = name.testnet,
                        digestHex = if (bodyIsDigest) "" else hex(pending.digests[i]),
                        digestProfileId = pending.digestProfileIds[i],
                        screening = pending.screening.getOrNull(i),
                        fromAddress = pending.fromAddresses.getOrElse(i) { "" },
                    )
                }
            }
            return DeviceSignRequest(
                token = pending.token,
                kind = pending.kind,
                walletId = pending.wi,
                items = items,
                // Dropped along with the items when the snapshot is ragged: a request this screen refuses to
                // show must not leak a description of itself through a second surface.
                transaction = if (aligned && !isMessage) pending.transaction else null,
                messageKind = pending.messageKind,
                messageText = text,
                messageHex = if (isPermit) "" else hex(body),
                undisplayable = reason,
                policyBlocked = pending.policyBlocked,
                policyRefusal = pending.policyRefusal,
                policyFindings = pending.policyFindings,
                walletVersion = if (aligned) pending.walletVersion else "",
                walletName = WalletStore.wallets.firstOrNull { it.id == pending.wi }?.name.orEmpty(),
            )
        }

        /** Whether a token permission arrived whole: one operation, an allowance the device read, with its token,
         * spender and amount. Anything less is refused, never shown in part. */
        private fun isReadPermit(pending: SapSession.PendingSignature): Boolean {
            val op = pending.screening.singleOrNull() ?: return false
            return op.derivation == SapSession.ScreenedOperation.Derivation.DERIVED &&
                op.kind == SapSession.ScreenedOperation.OperationKind.ALLOWANCE &&
                op.amountUnit == SapSession.ScreenedOperation.AmountUnit.TOKEN &&
                op.counterparty.isNotEmpty() && op.spender.isNotEmpty() && op.amount.isNotEmpty()
        }

        /** [body] as UTF-8 text, or null when it is empty or not UTF-8. It may hold characters that draw nothing,
         * so it is shown only through [RequestText.shownLines], which writes each of those as its code point. */
        private fun utf8Text(body: ByteArray): String? =
            String(body, Charsets.UTF_8).takeIf { it.isNotEmpty() && it.toByteArray(Charsets.UTF_8).contentEquals(body) }

        private const val HEX = "0123456789abcdef"

        fun hex(bytes: ByteArray): String {
            val sb = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                val v = b.toInt() and 0xff
                sb.append(HEX[v ushr 4]).append(HEX[v and 0x0f])
            }
            return sb.toString()
        }

        /** The body as text, or null when it is not text. A control, format, separator, surrogate, private-use or
         * unassigned code point makes it not text, so nothing invisible can hide in what the user reads. */
        fun printableText(body: ByteArray): String? {
            if (body.isEmpty()) return null
            val text = String(body, Charsets.UTF_8)
            if (!text.toByteArray(Charsets.UTF_8).contentEquals(body)) return null
            var i = 0
            while (i < text.length) {
                val cp = text.codePointAt(i)
                if (cp != '\n'.code && isDisguising(cp)) return null
                i += Character.charCount(cp)
            }
            return text
        }

        private fun isDisguising(cp: Int): Boolean =
            when (Character.getType(cp).toByte()) {
                Character.CONTROL,
                Character.FORMAT,
                Character.SURROGATE,
                Character.PRIVATE_USE,
                Character.UNASSIGNED,
                Character.LINE_SEPARATOR,
                Character.PARAGRAPH_SEPARATOR,
                -> true
                else -> cp in BLANK_LETTERS
            }

        /** The one place a NAMED set is the right tool rather than the wrong one. */
        private val BLANK_LETTERS = setOf(
            0x115F, // HANGUL CHOSEONG FILLER
            0x1160, // HANGUL JUNGSEONG FILLER
            0x3164, // HANGUL FILLER
            0xFFA0, // HALFWIDTH HANGUL FILLER
        )
    }
}
