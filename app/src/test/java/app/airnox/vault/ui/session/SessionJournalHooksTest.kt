package app.airnox.vault.ui.session

import app.airnox.vault.crypto.SeedKeystore
import app.airnox.vault.device.SigningSeam
import app.airnox.vault.device.VerifySeam
import app.airnox.vault.journal.ActionJournal
import app.airnox.vault.journal.DurableResult
import app.airnox.vault.journal.FakeJournalEnvelope
import app.airnox.vault.journal.FakeJournalKey
import app.airnox.vault.journal.CUT_MARK
import app.airnox.vault.journal.JournalEntry
import app.airnox.vault.journal.JournalField
import app.airnox.vault.journal.JournalKeyFile
import app.airnox.vault.journal.JournalKind
import app.airnox.vault.journal.JournalOutcome
import app.airnox.vault.journal.RecordingJournalSink
import app.airnox.vault.transport.SapSession
import app.airnox.vault.transport.SapSession.ScreenedOperation.OperationKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** The journal hooks of the confirm and verify states: every way a held request ends writes exactly one entry
 * naming the session's desktop, an approval reaches the seam only once its entry is on disk, and a refused one is
 * answered busy and never signed. */
class SessionJournalHooksTest {

    private class Seam : SigningSeam, VerifySeam {
        var held: SapSession.PendingSignature? = null
        var look: SapSession.PendingVerify? = null
        var approveOutcome = SapSession.ApproveOutcome.SIGNED
        var approveThrows: Throwable? = null
        var rejectAccepted = true
        var closed = false
        var receipt: SapSession.BroadcastReceipt? = null
        var withdrawn = 0L
        var acknowledgeAccepted = true

        /** Runs inside [approve] before it answers: a case reads the journal there. */
        var onApprove: () -> Unit = {}
        val approved = mutableListOf<Long>()
        val rejected = mutableListOf<SapSession.RejectReason>()
        val failed = mutableListOf<Pair<Long, SapSession.FailReason>>()

        private fun open() {
            if (closed) throw IllegalStateException("session is closed")
        }

        override fun pendingSignature(): SapSession.PendingSignature? = held.also { open() }

        override fun broadcastReceipt(): SapSession.BroadcastReceipt? = receipt

        override fun withdrawnToken(): Long = withdrawn

        override fun approve(token: Long): SapSession.ApproveOutcome {
            open()
            onApprove()
            approveThrows?.let { throw it }
            approved += token
            held = null
            return approveOutcome
        }

        override fun reject(token: Long, reason: SapSession.RejectReason): Boolean {
            open()
            rejected += reason
            if (rejectAccepted) held = null
            return rejectAccepted
        }

        override fun abandonPending(reason: SapSession.FailReason): Boolean {
            if (closed) return false
            val had = held
            held = null
            had?.let { failed += it.token to reason }
            return had != null
        }

        override fun pendingVerify(): SapSession.PendingVerify? = look.also { open() }

        override fun acknowledgeVerify(token: Long): Boolean {
            open()
            look = null
            return acknowledgeAccepted
        }

        override fun abandonPendingVerify(reason: SapSession.FailReason): Boolean {
            if (closed) return false
            val had = look != null
            look = null
            return had
        }
    }

    private val sink = RecordingJournalSink()
    private val party = JournalParty("0123456789abcdef0123456789abcdef", "Office desktop", SapSession.Transport.BLE)
    private val journal = SessionJournal(party, { sink }, { id -> if (id == WI) "Main" else null }, { 1_700_000_000_000L })
    private val seam = Seam()
    private val confirm = DeviceConfirmState(seam, journal, log = {})
    private val verify = DeviceVerifyState(seam, journal, log = {}, nowMs = { 0L })

    private fun hold(token: Long = 1L, pending: SapSession.PendingSignature = transfer(token)) {
        seam.held = pending
        assertTrue(confirm.refresh())
    }

    private fun outcomes() = sink.outcomes

    private fun only(): JournalEntry = sink.entries.single()

    // ── approval: on disk first, then signed ────────────────────────────────────────────────────────────────────

    @Test
    fun theApprovalIsOnDiskBeforeTheSeamSignsAndTheResultNamesIt() {
        hold()
        var seenAtSigning: List<JournalOutcome>? = null
        seam.onApprove = { seenAtSigning = outcomes() }

        confirm.approve(1L)

        assertEquals(listOf(JournalOutcome.APPROVED), seenAtSigning)
        assertEquals(listOf(JournalOutcome.APPROVED, JournalOutcome.SIGNED), outcomes())
        val (approval, result) = sink.entries
        assertEquals(JournalKind.TX_SIGN, approval.record.kind)
        assertEquals(approval.seq, result.record.numbers[JournalField.REF_SEQ])
        assertNull("the approval names nothing before it", approval.record.numbers[JournalField.REF_SEQ])
        assertEquals(DeviceConfirmState.Decision.SIGNED, confirm.decision)
    }

    @Test
    fun anApprovalTheJournalRefusesIsAnsweredBusyAndNeverSigned() {
        for (cause in DurableResult.Cause.entries) {
            val sink = RecordingJournalSink(refuse = cause)
            val seam = Seam().apply { held = transfer(4L) }
            val state = DeviceConfirmState(seam, SessionJournal(party, { sink }), log = {})
            state.refresh()

            state.approve(4L)

            assertEquals("$cause: nothing signed", emptyList<Long>(), seam.approved)
            assertEquals("$cause: answered busy", listOf(4L to SapSession.FailReason.BUSY), seam.failed)
            assertEquals("$cause: never declined", emptyList<SapSession.RejectReason>(), seam.rejected)
            assertEquals(DeviceConfirmState.Decision.JOURNAL_REFUSED, state.decision)
            assertEquals(cause, state.refusal)
            assertNull(state.request)
            val entry = sink.entries.single()
            assertEquals(JournalOutcome.JOURNAL_REFUSED, entry.record.outcome)
            assertEquals(cause.code, entry.record.numbers[JournalField.JOURNAL_FAULT])
            assertNull(entry.record.numbers[JournalField.REF_SEQ])
        }
    }

    @Test
    fun noJournalAtAllRefusesTheApprovalToo() {
        val seam = Seam().apply { held = transfer(2L) }
        val state = DeviceConfirmState(seam, SessionJournal(party, { null }), log = {})
        state.refresh()

        state.approve(2L)

        assertEquals(emptyList<Long>(), seam.approved)
        assertEquals(listOf(2L to SapSession.FailReason.BUSY), seam.failed)
        assertEquals(DeviceConfirmState.Decision.JOURNAL_REFUSED, state.decision)
    }

    @Test
    fun theLargestRequestIsWrittenAndSignedNotRefused() {
        val dir = File.createTempFile("journal-hooks", "").apply { delete(); mkdirs() }
        val key = FakeJournalKey()
        val envelope = FakeJournalEnvelope()
        val keyFile = JournalKeyFile(dir, envelope, key) { SeedKeystore.KdfCost(2, 64L shl 20) }
        val store = ActionJournal(dir, key, keyFile, envelope)
        try {
            store.openKey("a test password".toCharArray())
            val seam = Seam().apply { held = largest(5L) }
            val state = DeviceConfirmState(seam, SessionJournal(party, { store }, { "钱包".repeat(40) }), log = {})
            state.refresh()

            state.approve(5L)

            assertEquals("signed", listOf(5L), seam.approved)
            assertEquals(emptyList<Pair<Long, SapSession.FailReason>>(), seam.failed)
            assertEquals(DeviceConfirmState.Decision.SIGNED, state.decision)
            val (approval, result) = store.page(null, 10).entries.reversed()
            assertEquals(JournalOutcome.APPROVED, approval.record.outcome)
            assertEquals(JournalOutcome.SIGNED, result.record.outcome)
            assertEquals(16, approval.record.items.size)
            assertEquals("its amounts whole", List(16) { "250000" }, approval.record.items.map { it.texts[JournalField.AMOUNT] })
            assertTrue("cut, and marked", approval.record.items.all { it.texts.getValue(JournalField.URN).last() == CUT_MARK })
        } finally {
            key.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun eachResultOfAnApprovalIsWrittenAfterIt() {
        val cases = listOf(
            JournalOutcome.SIGN_FAILED to { s: Seam -> s.approveOutcome = SapSession.ApproveOutcome.SIGN_FAILED },
            JournalOutcome.LATE to { s: Seam -> s.approveOutcome = SapSession.ApproveOutcome.STALE },
            JournalOutcome.DEVICE_FAULT to { s: Seam -> s.approveThrows = IllegalArgumentException("unknown token") },
            JournalOutcome.LINK_CLOSED to { s: Seam -> s.onApprove = { s.closed = true; throw IllegalStateException() } },
        )
        for ((expected, script) in cases) {
            val sink = RecordingJournalSink()
            val seam = Seam().apply { held = transfer(3L) }
            val state = DeviceConfirmState(seam, SessionJournal(party, { sink }), log = {})
            state.refresh()
            script(seam)

            state.approve(3L)

            assertEquals("$expected", listOf(JournalOutcome.APPROVED, expected), sink.outcomes)
            assertEquals("$expected", sink.entries[0].seq, sink.entries[1].record.numbers[JournalField.REF_SEQ])
        }
    }

    // ── every other end: exactly one entry ───────────────────────────────────────────────────────────────────────

    @Test
    fun aDeclineATimeoutAndAnUnopenedExpiryEachWriteOneEntry() {
        hold(1L)
        confirm.reject(1L)
        hold(2L)
        confirm.expire(2L)
        hold(3L)
        confirm.expireUnopened(3L)
        hold(4L, transfer(4L, blocked = true))
        confirm.reject(4L)
        hold(5L)
        seam.rejectAccepted = false
        confirm.reject(5L)

        assertEquals(
            listOf(
                JournalOutcome.DECLINED, JournalOutcome.TIMED_OUT, JournalOutcome.HELD_EXPIRED,
                JournalOutcome.DECLINED_BY_RULE, JournalOutcome.LATE,
            ),
            outcomes(),
        )
        assertEquals("Sends to a system address", sink.entries[3].record.texts[JournalField.RULE_TEXT])
    }

    @Test
    fun aWithdrawalALostLinkAndAnAbandonEachWriteOneEntry() {
        hold(1L)
        seam.held = null
        seam.withdrawn = 1L
        confirm.refresh()
        hold(2L)
        confirm.linkLost()
        hold(3L)
        assertTrue(confirm.abandon())

        assertEquals(listOf(JournalOutcome.WITHDRAWN, JournalOutcome.LINK_CLOSED, JournalOutcome.ABANDONED), outcomes())
    }

    @Test
    fun aSecondEndOfTheSameTokenAddsNothing() {
        hold(1L)
        confirm.approve(1L)
        confirm.linkLost()
        confirm.reject(1L)
        confirm.approve(1L)
        assertEquals(listOf(JournalOutcome.APPROVED, JournalOutcome.SIGNED), outcomes())

        hold(2L)
        journal.heldEnded(seam, seam, JournalOutcome.APP_LOCKED) // the lock's sweep reports it first
        seam.held = null
        confirm.linkLost()
        assertEquals(listOf(JournalOutcome.APPROVED, JournalOutcome.SIGNED, JournalOutcome.APP_LOCKED), outcomes())
    }

    @Test
    fun aStaleTokenAddsNothing() {
        hold(1L)
        confirm.approve(9L)
        confirm.reject(9L)
        confirm.expire(9L)
        assertEquals(emptyList<JournalOutcome>(), outcomes())
        assertEquals(emptyList<Long>(), seam.approved)
    }

    @Test
    fun aDeclineWhileTheApprovalIsBeingWrittenIsIgnored() {
        hold(1L)
        sink.beforeDurable = { confirm.reject(1L) }

        confirm.approve(1L)

        assertEquals(emptyList<SapSession.RejectReason>(), seam.rejected)
        assertEquals(listOf(JournalOutcome.APPROVED, JournalOutcome.SIGNED), outcomes())
    }

    @Test
    fun aSecondApprovalOfTheSameTokenWhileTheFirstIsBeingWrittenDoesNothing() {
        hold(1L)
        val writing = CountDownLatch(1)
        val written = CountDownLatch(1)
        sink.beforeDurable = {
            sink.beforeDurable = {}
            writing.countDown()
            check(written.await(10, TimeUnit.SECONDS)) { "the second approval never returned" }
        }

        val first = thread { confirm.approve(1L) }
        assertTrue("the first approval never reached its journal entry", writing.await(10, TimeUnit.SECONDS))
        confirm.approve(1L)
        written.countDown()
        first.join(10_000)

        assertFalse("the first approval never finished", first.isAlive)
        assertEquals(listOf(1L), seam.approved)
        assertEquals(emptyList<Pair<Long, SapSession.FailReason>>(), seam.failed)
        assertEquals(listOf(JournalOutcome.APPROVED, JournalOutcome.SIGNED), outcomes())
        assertEquals(DeviceConfirmState.Decision.SIGNED, confirm.decision)
    }

    @Test
    fun theNextRequestIsApprovedOnceTheFirstApprovalHasFinished() {
        hold(1L)
        confirm.approve(1L)
        hold(2L)

        confirm.approve(2L)

        assertEquals(listOf(1L, 2L), seam.approved)
        assertEquals(
            listOf(JournalOutcome.APPROVED, JournalOutcome.SIGNED, JournalOutcome.APPROVED, JournalOutcome.SIGNED),
            outcomes(),
        )
        assertEquals(DeviceConfirmState.Decision.SIGNED, confirm.decision)
    }

    @Test
    fun theLockWritesOneEntryForEachHeldRequest() {
        seam.held = transfer(1L)
        seam.look = look(1L)

        journal.heldEnded(seam, seam, JournalOutcome.APP_LOCKED)

        assertEquals(listOf(JournalKind.TX_SIGN, JournalKind.ADDRESS_VERIFY), sink.entries.map { it.record.kind })
        assertEquals(listOf(JournalOutcome.APP_LOCKED, JournalOutcome.APP_LOCKED), outcomes())
    }

    // ── what an entry keeps ──────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun anEntryNamesTheSessionsDesktopAndTheWallet() {
        hold()
        confirm.reject(1L)
        val r = only().record
        assertEquals(party.peerId, r.texts[JournalField.PEER_ID])
        assertEquals("Office desktop", r.texts[JournalField.PEER_NAME])
        assertEquals(SapSession.Transport.BLE.code.toLong(), r.numbers[JournalField.TRANSPORT])
        assertEquals(WI, r.texts[JournalField.WALLET_ID])
        assertEquals("Main", r.texts[JournalField.WALLET_NAME])
        assertEquals("nt:evm:ci:1", r.texts[JournalField.NETWORK])
        assertEquals("Ethereum", r.texts[JournalField.NETWORK_TITLE])
    }

    @Test
    fun aSignedEntryKeepsWhatTheDeviceDerivedAndNothingElse() {
        hold()
        confirm.approve(1L)
        val signed = sink.entries[1].record
        val item = signed.items.single()
        assertEquals(TO, item.texts[JournalField.TO])
        assertEquals("250000", item.texts[JournalField.AMOUNT])
        assertEquals("token/6", item.texts[JournalField.UNIT])
        assertEquals(TOKEN, item.texts[JournalField.CONTRACT])
        assertEquals("ab".repeat(32), item.texts[JournalField.DIGEST])
        assertEquals("UNVERIFIED_CONTRACT", item.texts[JournalField.FINDINGS])
        assertEquals(
            setOf(
                JournalField.WALLET_ID, JournalField.WALLET_NAME, JournalField.PEER_ID, JournalField.PEER_NAME,
                JournalField.NETWORK, JournalField.NETWORK_TITLE,
            ),
            signed.texts.keys,
        )
        assertEquals(setOf(JournalField.TRANSPORT, JournalField.REF_SEQ), signed.numbers.keys)
    }

    @Test
    fun anItemTheDeviceCouldNotReadKeepsNoRecipient() {
        hold(1L, transfer(1L, derived = false))
        confirm.approve(1L)
        val item = sink.entries[1].record.items.single()
        assertNull(item.texts[JournalField.TO])
        assertNull(item.texts[JournalField.AMOUNT])
        assertEquals("ab".repeat(32), item.texts[JournalField.DIGEST])
    }

    @Test
    fun aMessageEntryKeepsItsKindSizeHashAndExcerpt() {
        val body = "Sign in to example.org".toByteArray()
        hold(1L, message(1L, body))
        confirm.approve(1L)
        val r = sink.entries[1].record
        assertEquals(JournalKind.MSG_SIGN, r.kind)
        assertEquals("eip191", r.texts[JournalField.MESSAGE_KIND])
        assertEquals(body.size.toLong(), r.numbers[JournalField.MESSAGE_BYTES])
        assertEquals(
            DeviceSignRequest.hex(MessageDigest.getInstance("SHA-256").digest(body)),
            r.texts[JournalField.MESSAGE_SHA256],
        )
        assertEquals("Sign in to example.org", r.texts[JournalField.MESSAGE_EXCERPT])
    }

    @Test
    fun aSolanaMessageEntryKeepsTheBodysHashButNotTheBodyAsADigest() {
        // solana_msg's digest IS the body: the item records no DIGEST, so the record never holds the body twice
        // (the excerpt stays bounded) and the hash still names what was signed.
        val body = "Sign in to example.org".toByteArray()
        hold(1L, solanaMessage(1L, body))
        confirm.approve(1L)
        val r = sink.entries[1].record
        assertEquals("solana_msg", r.texts[JournalField.MESSAGE_KIND])
        assertNull(r.items.single().texts[JournalField.DIGEST])
        assertEquals(
            DeviceSignRequest.hex(MessageDigest.getInstance("SHA-256").digest(body)),
            r.texts[JournalField.MESSAGE_SHA256],
        )
    }

    @Test
    fun aHashedMessageEntryKeepsItsDigest() {
        hold(1L, message(1L, "hi".toByteArray()))
        confirm.approve(1L)
        assertEquals("00".repeat(32), sink.entries[1].record.items.single().texts[JournalField.DIGEST])
    }

    // ── the receipt ──────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun aReceiptAfterASignatureWritesOneBroadcastNamingTheApproval() {
        hold()
        confirm.approve(1L)
        seam.receipt = SapSession.BroadcastReceipt(77L, "nt:evm:ci:1", "0xfeed")
        confirm.refresh()
        confirm.refresh()

        assertEquals(listOf(JournalOutcome.APPROVED, JournalOutcome.SIGNED, JournalOutcome.REPORTED), outcomes())
        val broadcast = sink.entries[2].record
        assertEquals(JournalKind.TX_BROADCAST, broadcast.kind)
        assertEquals(sink.entries[0].seq, broadcast.numbers[JournalField.REF_SEQ])
        assertEquals(77L, broadcast.numbers[JournalField.REQ_ID])
        assertEquals("0xfeed", broadcast.texts[JournalField.TX_HASH])
        assertEquals(party.peerId, broadcast.texts[JournalField.PEER_ID])
    }

    @Test
    fun aReceiptAfterADeclineWritesNothing() {
        hold()
        confirm.reject(1L)
        seam.receipt = SapSession.BroadcastReceipt(77L, "nt:evm:ci:1", "0xfeed")
        confirm.refresh()
        assertEquals(listOf(JournalOutcome.DECLINED), outcomes())
    }

    @Test
    fun aReceiptAfterAnApprovalThatDidNotSignWritesNothing() {
        hold()
        seam.approveOutcome = SapSession.ApproveOutcome.SIGN_FAILED
        confirm.approve(1L)
        seam.receipt = SapSession.BroadcastReceipt(77L, "nt:evm:ci:1", "0xfeed")
        confirm.refresh()
        assertEquals(listOf(JournalOutcome.APPROVED, JournalOutcome.SIGN_FAILED), outcomes())
    }

    // ── the address verification ─────────────────────────────────────────────────────────────────────────────────

    @Test
    fun eachEndOfAHeldAddressWritesOneEntry() {
        val ends = listOf<Pair<JournalOutcome, (Long) -> Unit>>(
            JournalOutcome.CONFIRMED to { t -> verify.acknowledge(t) },
            JournalOutcome.CANCELLED to { _ -> verify.abandon(VerifyExit.CANCEL.reason) },
            JournalOutcome.TIMED_OUT to { _ -> verify.abandon(VerifyExit.DEADLINE.reason) },
            JournalOutcome.ABANDONED to { _ -> verify.abandon(SapSession.FailReason.BUSY) },
            JournalOutcome.LINK_CLOSED to { _ -> verify.linkLost() },
        )
        ends.forEachIndexed { i, (_, end) ->
            val token = i + 1L
            seam.look = look(token)
            assertTrue(verify.refresh())
            end(token)
            end(token)
        }
        assertEquals(ends.map { it.first }, outcomes())
        val r = sink.entries[0].record
        assertEquals(JournalKind.ADDRESS_VERIFY, r.kind)
        assertEquals(ADDRESS, r.texts[JournalField.ADDRESS])
        assertEquals(party.peerId, r.texts[JournalField.PEER_ID])
        assertEquals("Main", r.texts[JournalField.WALLET_NAME])
    }

    @Test
    fun aLateAcknowledgeWritesNothing() {
        seam.look = look(1L)
        verify.refresh()
        seam.acknowledgeAccepted = false
        verify.acknowledge(1L)
        verify.acknowledge(2L)
        assertEquals(emptyList<JournalOutcome>(), outcomes())
    }

    @Test
    fun aTokenAmountIsSpelledByWhatItIsCountedIn() {
        fun op(kind: OperationKind, decimals: Int = -1, counterparty: String = TOKEN) =
            SapSession.ScreenedOperation(
                derivationCode = 1, kindCode = kind.ordinal, counterparty = counterparty, recipient = TO, spender = "",
                amount = "250000", amountUnitCode = SapSession.ScreenedOperation.AmountUnit.TOKEN.ordinal,
                amountDecimals = decimals, nativeValue = "0", gasLimit = 0L,
                findingCodes = IntArray(0), findingSeverities = IntArray(0), findingSubjects = emptyArray(),
            )
        fun spelling(op: SapSession.ScreenedOperation) = SessionJournal.unitSpelling(op)
        assertEquals("token", spelling(op(OperationKind.TOKEN_TRANSFER)))
        assertEquals("token/6", spelling(op(OperationKind.ALLOWANCE, 6)))
        assertEquals("a transfer with no contract recorded", "token", spelling(op(OperationKind.TOKEN_TRANSFER, counterparty = "")))
        assertEquals("a swap: its contract is its router", "token_swap", spelling(op(OperationKind.SWAP)))
        assertEquals("token_swap/9", spelling(op(OperationKind.SWAP, 9)))
        assertEquals("token_swap", spelling(op(OperationKind.UNKNOWN)))
    }

    // ── fixtures ─────────────────────────────────────────────────────────────────────────────────────────────────

    private fun screened(derived: Boolean) = SapSession.ScreenedOperation(
        derivationCode = if (derived) 1 else 0,
        kindCode = if (derived) SapSession.ScreenedOperation.OperationKind.TOKEN_TRANSFER.ordinal else 0,
        counterparty = if (derived) TOKEN else "",
        recipient = if (derived) TO else "",
        spender = "",
        amount = if (derived) "250000" else "",
        amountUnitCode = if (derived) SapSession.ScreenedOperation.AmountUnit.TOKEN.ordinal else 0,
        amountDecimals = if (derived) 6 else -1,
        nativeValue = "0",
        gasLimit = 65_000L,
        findingCodes = if (derived) intArrayOf(SapSession.ScreenedOperation.Code.UNVERIFIED_CONTRACT.ordinal) else IntArray(0),
        findingSeverities = if (derived) intArrayOf(SapSession.ScreenedOperation.Severity.NOTE.ordinal) else IntArray(0),
        findingSubjects = if (derived) arrayOf(TOKEN) else emptyArray(),
    )

    private fun transfer(token: Long, blocked: Boolean = false, derived: Boolean = true) = SapSession.PendingSignature(
        token, 1, WI, arrayOf(URN), arrayOf("nt:evm:ci:1"), arrayOf(ByteArray(32) { 0xab.toByte() }),
        arrayOf("evm-keccak256"), "", ByteArray(0), arrayOf(screened(derived)),
        policyBlocked = blocked,
        policyRefusal = if (blocked) "Sends to a system address" else "",
    )

    // Sixteen items whose every text the desktop or the core can name is at its bound in a three-byte character.
    private fun largest(token: Long): SapSession.PendingSignature {
        val wide = { bound: Int -> "中".repeat(bound) }
        val op = SapSession.ScreenedOperation(
            derivationCode = 1,
            kindCode = OperationKind.TOKEN_TRANSFER.ordinal,
            counterparty = wide(JournalField.CONTRACT.bound),
            recipient = wide(JournalField.TO.bound),
            spender = "",
            amount = "250000",
            amountUnitCode = SapSession.ScreenedOperation.AmountUnit.TOKEN.ordinal,
            amountDecimals = 6,
            nativeValue = "0",
            gasLimit = 65_000L,
            findingCodes = IntArray(0),
            findingSeverities = IntArray(0),
            findingSubjects = emptyArray(),
        )
        return SapSession.PendingSignature(
            token, 1, WI, Array(16) { wide(JournalField.URN.bound) }, Array(16) { wide(JournalField.NETWORK.bound) },
            Array(16) { ByteArray(32) { 0xab.toByte() } }, Array(16) { "evm-keccak256" }, "", ByteArray(0), Array(16) { op },
        )
    }

    private fun message(token: Long, body: ByteArray) = SapSession.PendingSignature(
        token, 2, WI, arrayOf(URN), arrayOf("nt:evm:ci:1"), arrayOf(ByteArray(32)), arrayOf("evm-eip191"),
        "eip191", body, emptyArray(),
    )

    private fun solanaMessage(token: Long, body: ByteArray) = SapSession.PendingSignature(
        token, 2, WI, arrayOf("urn:mhda:nt:solana:ci:mainnet:dt:slip10:dp:m/44'/501'/0'/0':wi:$WI"),
        arrayOf("nt:solana:ci:mainnet"), arrayOf(body.copyOf()), arrayOf("solana-raw"), "solana_msg", body,
        emptyArray(),
    )

    private fun look(token: Long) = SapSession.PendingVerify(token, 40L + token, URN, ADDRESS, WI, "nt:evm:ci:1")

    private companion object {
        const val WI = "73c5da0a03d2d080"
        const val URN = "urn:mhda:nt:evm:ci:1:dt:bip44:dp:m/44'/60'/0'/0/0:wi:$WI"
        const val ADDRESS = "0x71C7656EC7ab88b098defB751B7401B5f6d8976F"
        const val TO = "0x1111111111111111111111111111111111111111"
        const val TOKEN = "0xdAC17F958D2ee523a2206206994597C13D831ec7"
    }

    private fun permit(token: Long, text: String) = SapSession.PendingSignature(
        token, 2, WI, arrayOf(URN), arrayOf("nt:evm:ci:1"), arrayOf(ByteArray(32) { 0xab.toByte() }), arrayOf("evm-keccak256"),
        "eip712", text.toByteArray(),
        arrayOf(
            SapSession.ScreenedOperation(
                derivationCode = 1, kindCode = OperationKind.ALLOWANCE.ordinal, counterparty = TOKEN, recipient = "", spender = TO,
                amount = "250000", amountUnitCode = SapSession.ScreenedOperation.AmountUnit.TOKEN.ordinal, nativeValue = "0",
                gasLimit = 0L, findingCodes = intArrayOf(SapSession.ScreenedOperation.Code.ALLOWANCE.ordinal),
                findingSeverities = intArrayOf(SapSession.ScreenedOperation.Severity.WARNING.ordinal), findingSubjects = arrayOf(TO),
            ),
        ),
    )

    @Test
    fun aTokenPermissionKeepsItsKindDigestAndAllowanceButNoHashOfTheDevicesReading() {
        hold(1L, permit(1L, "Permit\n  name: \"A\u202EB\""))
        confirm.approve(1L)
        val r = sink.entries[1].record
        assertEquals(JournalKind.MSG_SIGN, r.kind)
        assertEquals("eip712", r.texts[JournalField.MESSAGE_KIND])
        // What draws nothing or reorders is written out: the journal's page shows this text as it is.
        assertEquals("Permit\n  name: \"A‹U+202E›B\"", r.texts[JournalField.MESSAGE_EXCERPT])
        assertNull("the reading is not what was signed, so its hash names nothing", r.texts[JournalField.MESSAGE_SHA256])
        assertNull(r.numbers[JournalField.MESSAGE_BYTES])
        val item = r.items.single()
        assertEquals("ab".repeat(32), item.texts[JournalField.DIGEST])
        assertEquals(TOKEN, item.texts[JournalField.CONTRACT])
        assertEquals("250000", item.texts[JournalField.AMOUNT])
        assertEquals("token", item.texts[JournalField.UNIT])
        assertEquals("ALLOWANCE", item.texts[JournalField.FINDINGS])
    }
}
