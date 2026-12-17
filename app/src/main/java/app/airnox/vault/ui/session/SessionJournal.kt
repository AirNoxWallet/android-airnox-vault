package app.airnox.vault.ui.session

import app.airnox.vault.device.SigningSeam
import app.airnox.vault.device.VerifySeam
import app.airnox.vault.journal.ActionJournals
import app.airnox.vault.journal.DurableResult
import app.airnox.vault.journal.JournalField
import app.airnox.vault.journal.JournalItem
import app.airnox.vault.journal.JournalKind
import app.airnox.vault.journal.JournalOutcome
import app.airnox.vault.journal.JournalRecord
import app.airnox.vault.journal.JournalSink
import app.airnox.vault.text.RequestText
import app.airnox.vault.transport.SapSession
import app.airnox.vault.transport.SapSession.ScreenedOperation.AmountUnit
import app.airnox.vault.transport.SapSession.ScreenedOperation.Derivation
import app.airnox.vault.transport.SapSession.ScreenedOperation.OperationKind
import app.airnox.vault.wallet.WalletStore
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** The desktop a session serves, as its journal entries name it: the fingerprint of its static ([peerId]), its
 * roster name ([peerName], updated when the session stamps the desktop's advertised name) and the [transport]. */
class JournalParty(val peerId: String, peerName: String, val transport: SapSession.Transport) {
    @Volatile
    var peerName: String = peerName
}

/** One session's journal hooks: they turn what the person was shown into entries. Never a signature, a preimage or
 * anything the desktop only claims: only what the device derived and showed. */
class SessionJournal(
    val party: JournalParty?,
    private val sink: () -> JournalSink? = { ActionJournals.journal },
    private val walletName: (String) -> String? = { id -> WalletStore.walletsState.value.find { it.id == id }?.name },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val signings = ConcurrentHashMap.newKeySet<Long>()
    private val verifications = ConcurrentHashMap.newKeySet<Long>()

    /** Claim [request]'s token and write its APPROVED entry durably, before anything is signed. Returns what the
     * sink said; [DurableResult.Refused] (also with no journal at all, or a token already ended) means nothing may
     * be signed. */
    fun approval(request: DeviceSignRequest): DurableResult {
        if (!signings.add(request.token)) return DurableResult.Refused(DurableResult.Cause.FAULT)
        val target = sink() ?: return DurableResult.Refused(DurableResult.Cause.FAULT)
        return runCatching { target.recordDurably(signRecord(request, JournalOutcome.APPROVED)) }
            .getOrElse { DurableResult.Refused(DurableResult.Cause.FAULT) }
    }

    /** What came of an approval: [outcome] for [request], naming the approval's [approvalSeq], or, for a refused
     * one ([JournalOutcome.JOURNAL_REFUSED]), its [refusal] and no seq. */
    fun result(
        request: DeviceSignRequest,
        outcome: JournalOutcome,
        approvalSeq: Long?,
        refusal: DurableResult.Cause? = null,
    ) {
        val numbers = buildMap {
            approvalSeq?.let { put(JournalField.REF_SEQ, it) }
            refusal?.let { put(JournalField.JOURNAL_FAULT, it.code) }
        }
        write { signRecord(request, outcome, numbers) }
    }

    /** [request] ended unsigned with [outcome]; dropped when its token already has an entry. Best effort. */
    fun signingEnded(request: DeviceSignRequest, outcome: JournalOutcome) {
        if (signings.add(request.token)) write { signRecord(request, outcome) }
    }

    /** The desktop reported [receipt] for the signature whose approval is [approvalSeq]. Best effort. */
    fun broadcast(receipt: SapSession.BroadcastReceipt, approvalSeq: Long) {
        write {
            JournalRecord.of(
                clock(), JournalKind.TX_BROADCAST, JournalOutcome.REPORTED,
                texts = peerTexts() + mapOf(JournalField.NETWORK to receipt.chainKey, JournalField.TX_HASH to receipt.txHash),
                numbers = transportNumbers() + mapOf(JournalField.REF_SEQ to approvalSeq, JournalField.REQ_ID to receipt.reqId),
            )
        }
    }

    /** [request] ended with [outcome]; dropped when its token already has an entry. Best effort. */
    fun verificationEnded(request: DeviceVerifyRequest, outcome: JournalOutcome) {
        if (!verifications.add(request.token)) return
        write {
            val texts = buildMap {
                putAll(walletTexts(request.walletId))
                putAll(peerTexts())
                put(JournalField.NETWORK, request.chainKey)
                put(JournalField.NETWORK_TITLE, request.chainTitle)
                put(JournalField.ADDRESS, request.address)
                put(JournalField.URN, request.urn)
                if (request.walletVersion.isNotEmpty()) put(JournalField.CONTRACT_VERSION, request.walletVersion)
            }
            JournalRecord.of(clock(), JournalKind.ADDRESS_VERIFY, outcome, texts, transportNumbers())
        }
    }

    /** Whatever [signing] and [verifying] hold ends with [outcome], read BEFORE the caller answers it: the lock's
     * sweep ([JournalOutcome.APP_LOCKED]) and a held request refused for want of a person
     * ([JournalOutcome.ABANDONED]). */
    fun heldEnded(signing: SigningSeam, verifying: VerifySeam, outcome: JournalOutcome) {
        runCatching { signing.pendingSignature() }.getOrNull()
            ?.let { runCatching { DeviceSignRequest.of(it) }.getOrNull() }
            ?.let { signingEnded(it, outcome) }
        runCatching { verifying.pendingVerify() }.getOrNull()
            ?.let { verificationEnded(DeviceVerifyRequest.of(it), outcome) }
    }

    private fun write(build: () -> JournalRecord) {
        runCatching { sink()?.record(build()) }
    }

    private fun signRecord(
        r: DeviceSignRequest,
        outcome: JournalOutcome,
        extra: Map<JournalField, Long> = emptyMap(),
    ): JournalRecord {
        val first = r.items.firstOrNull()
        val texts = buildMap {
            putAll(walletTexts(r.walletId))
            putAll(peerTexts())
            first?.let {
                put(JournalField.NETWORK, it.chainKey)
                put(JournalField.NETWORK_TITLE, it.chainTitle)
            }
            if (r.policyBlocked && r.policyRefusal.isNotEmpty()) put(JournalField.RULE_TEXT, r.policyRefusal)
            if (!r.isTransaction) putAll(messageTexts(r))
        }
        val numbers = transportNumbers() + extra + messageNumbers(r)
        val items = outputItems(r) + r.items.map { signedItem(it, r.walletVersion) }
        val kind = if (r.isTransaction) JournalKind.TX_SIGN else JournalKind.MSG_SIGN
        return JournalRecord.of(clock(), kind, outcome, texts, numbers, items)
    }

    // One signed item: what the device derived from the bytes it hashed, never the desktop's claim.
    private fun signedItem(item: DeviceSignRequest.Item, walletVersion: String): JournalItem {
        val texts = buildMap {
            put(JournalField.NETWORK, item.chainKey)
            put(JournalField.URN, item.urn)
            // Empty when the digest IS the message body: the record keeps that body's SHA-256, never the body again.
            if (item.digestHex.isNotEmpty()) put(JournalField.DIGEST, item.digestHex)
            if (item.fromAddress.isNotEmpty()) put(JournalField.FROM, item.fromAddress)
            if (walletVersion.isNotEmpty()) put(JournalField.CONTRACT_VERSION, walletVersion)
            item.screening?.takeIf { it.derivation == Derivation.DERIVED }?.let { putAll(screenedTexts(it)) }
        }
        return JournalItem(texts)
    }

    private fun screenedTexts(op: SapSession.ScreenedOperation): Map<JournalField, String> = buildMap {
        val payee = when (op.kind) {
            OperationKind.NATIVE_TRANSFER, OperationKind.MESSAGE -> op.counterparty
            else -> op.recipient
        }
        if (payee.isNotEmpty()) put(JournalField.TO, payee)
        val called = op.kind != OperationKind.NATIVE_TRANSFER && op.kind != OperationKind.MESSAGE
        if (called && op.counterparty.isNotEmpty()) put(JournalField.CONTRACT, op.counterparty)
        unitSpelling(op)?.let { unit ->
            put(JournalField.UNIT, unit)
            if (op.amount.isNotEmpty()) put(JournalField.AMOUNT, op.amount)
        }
        if (op.feeCap.isNotEmpty()) put(JournalField.FEE, op.feeCap)
        if (op.findings.isNotEmpty()) put(JournalField.FINDINGS, op.findings.joinToString(",") { it.code.name })
    }

    // A UTXO transaction's outputs, change left out: the only place its recipients exist. The fee rides the first.
    private fun outputItems(r: DeviceSignRequest): List<JournalItem> {
        val tx = r.transaction?.takeIf { it.derivation == Derivation.DERIVED } ?: return emptyList()
        val network = r.items.firstOrNull()?.chainKey
        return tx.outputs.filter { !it.returnsToSender }.mapIndexed { i, out ->
            JournalItem(
                buildMap {
                    network?.let { put(JournalField.NETWORK, it) }
                    put(JournalField.TO, out.address)
                    put(JournalField.AMOUNT, out.value)
                    put(JournalField.UNIT, UNIT_NATIVE)
                    if (i == 0 && tx.fee.isNotEmpty()) put(JournalField.FEE, tx.fee)
                },
            )
        }
    }

    private fun messageTexts(r: DeviceSignRequest): Map<JournalField, String> = buildMap {
        put(JournalField.MESSAGE_KIND, r.messageKind)
        if (r.isPermit) {
            // The device's reading, not the signed bytes: no size and no hash of it, which would name neither.
            r.messageText?.let { put(JournalField.MESSAGE_EXCERPT, RequestText.shownLines(it)) }
            return@buildMap
        }
        val body = unhex(r.messageHex)
        if (body.isEmpty()) return@buildMap
        put(JournalField.MESSAGE_SHA256, DeviceSignRequest.hex(MessageDigest.getInstance("SHA-256").digest(body)))
        put(JournalField.MESSAGE_EXCERPT, r.messageText ?: r.messageHex.take(EXCERPT_HEX_CHARS))
    }

    private fun messageNumbers(r: DeviceSignRequest): Map<JournalField, Long> =
        if (r.isTransaction || r.messageHex.isEmpty()) emptyMap()
        else mapOf(JournalField.MESSAGE_BYTES to (r.messageHex.length / 2).toLong())

    private fun walletTexts(walletId: String): Map<JournalField, String> = buildMap {
        if (walletId.isEmpty()) return@buildMap
        put(JournalField.WALLET_ID, walletId)
        runCatching { walletName(walletId) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { put(JournalField.WALLET_NAME, it) }
    }

    private fun peerTexts(): Map<JournalField, String> = buildMap {
        val p = party ?: return@buildMap
        put(JournalField.PEER_ID, p.peerId)
        if (p.peerName.isNotEmpty()) put(JournalField.PEER_NAME, p.peerName)
    }

    private fun transportNumbers(): Map<JournalField, Long> =
        party?.let { mapOf(JournalField.TRANSPORT to it.transport.code.toLong()) } ?: emptyMap()

    companion object {
        /** [request] as the journal records it, without a wallet name, a desktop or a time: what its line in the
         * journal names (the network, the first payee and its amount), for a notice that must say the same. */
        fun summaryOf(request: DeviceSignRequest): JournalRecord =
            SessionJournal(null, { null }, { null }, { 0L }).signRecord(request, JournalOutcome.SIGNED)

        /** How a native amount's unit is spelled in [JournalField.UNIT]. */
        const val UNIT_NATIVE = "native"

        // 256 bytes of a body that is not text, as hex.
        private const val EXCERPT_HEX_CHARS = 512

        /** [op]'s unit as [JournalField.UNIT] spells it. `token_swap` marks an amount whose contract is the
         * router, so nothing may name the token by that contract. Null when the device derived no amount. */
        fun unitSpelling(op: SapSession.ScreenedOperation): String? = when (op.amountUnit) {
            AmountUnit.NONE -> null
            AmountUnit.NATIVE -> UNIT_NATIVE
            AmountUnit.NATIVE_ALL -> "native_all"
            AmountUnit.TOKEN -> {
                val word = if (countsInCounterparty(op.kind)) "token" else "token_swap"
                if (op.amountDecimals >= 0) "$word/${op.amountDecimals}" else word
            }
        }

        private fun unhex(hex: String): ByteArray =
            if (hex.length % 2 != 0) ByteArray(0)
            else ByteArray(hex.length / 2) { i -> hex.substring(2 * i, 2 * i + 2).toInt(16).toByte() }
    }
}
