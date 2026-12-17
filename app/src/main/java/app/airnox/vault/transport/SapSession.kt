package app.airnox.vault.transport

import android.os.Build
import app.airnox.vault.BuildConfig

/** An operational session with an already paired desktop: the responder's endpoint on the device's sealed
 * identity. The caller drives the transport and resolves what is held for a human. Not thread-safe. */
class SapSession private constructor(@Volatile private var handle: Long) : AutoCloseable, QrLink {

    /** The transport the handshake binds; both peers must agree on it. */
    enum class Transport(val code: Int) { LOOPBACK(0), BLE(1), QR(2), NFC(4) }

    /** The session phase (the native library's values, by ordinal). */
    enum class Phase {
        SETUP, OPERATIONAL, CLOSED, UNPAIRED, FAILED;

        /** Whether the session is SPENT — it will never serve another request. The endpoint has dropped its secure
         * channel, so a terminal session authorizes nothing: `pump()` only drains, and every send throws. */
        fun isTerminal(): Boolean = this == CLOSED || this == UNPAIRED || this == FAILED

    

    companion object {
            fun fromNative(code: Int): Phase {
                require(code in entries.indices) { "unknown phase ordinal $code" }
                return entries[code]
            }
        }
    }

    /** Push one link-received frame for the endpoint to consume on the next [pump]. */
    fun deliverInbound(frame: ByteArray) = nativeDeliverInbound(handle, frame)

    /** Take the next frame to transmit over the link, or null when none is queued. */
    fun takeOutbound(): ByteArray? = nativeTakeOutbound(handle)

    /** Consume ONE whole queued inbound message and advance the session; returns the number consumed (0 = nothing
     * was ready). It is deliberately a SINGLE step, matching the core endpoint: the DRAINING loop belongs to
     * whoever drives the transport, which per the core contract must `while (pump() > 0)` on each readable signal. */
    fun pump(): Int = nativePump(handle)

    /** The transport's inbound queue depth, which the BLE driver reads to refuse a write when the queue is backed
     * up. */
    fun inboundSize(): Int = nativeInboundSize(handle)

    /** The current session phase. */
    fun phase(): Phase = Phase.fromNative(nativePhase(handle))

    /** Whether the session has reached [Phase.OPERATIONAL]. */
    fun isOperational(): Boolean = phase() == Phase.OPERATIONAL

    /** Whether the session's setup failed in its KK handshake: on a pairing's first message, which a desktop that
     * no longer holds this phone sends and only a Scan on this phone can serve, or on a fourth handshake message
     * it could not read (the first three are dropped). */
    fun handshakeRefused(): Boolean = nativeHandshakeRefused(handle)

    /** Whether both ends advertised compression and the session is [Phase.OPERATIONAL]: its records are deflated. */
    fun negotiatedDeflate(): Boolean = nativeNegotiatedDeflate(handle)

    /** The desktop's advertised identity, or null before it arrives. Untrusted and display only: the desktop can
     * claim anything. Render it as plain text, never as markup. */
    fun peerDeviceInfo(): PeerDeviceInfo? {
        val parts = nativePeerDeviceInfo(handle)
        val os = parts.getOrNull(0).orEmpty()
        val model = parts.getOrNull(1).orEmpty()
        val appVersion = parts.getOrNull(2).orEmpty()
        if (os.isEmpty() && model.isEmpty() && appVersion.isEmpty()) return null
        return PeerDeviceInfo(os = os, model = model, appVersion = appVersion)
    }

    /** See [peerDeviceInfo]. Plain strings, already bounded by the wire parser (<=64 printable ASCII). */
    data class PeerDeviceInfo(val os: String, val model: String, val appVersion: String)

    /** This session's native handle, for tests. Not public: a raw handle never leaves the module. */
    internal fun nativeHandle(): Long = handle

    /** The highest request counter this session has accepted, or null when it has accepted none. The driver writes
     * it to the peer's durable replay floor, so a replayed request is refused in a later session too. */
    fun persistedRequestCounter(): ULong? = nativePersistedRequestCounter(handle)?.toULong()

    /** The wallets the desktop asked this session to stop sharing with it (PEER_UNBIND_WALLET) since the last
     * call, each once. The handler has already answered; the durable roster write is the caller's
     * ([app.airnox.vault.device.SapSessionDriver.pump]), because the roster must not be taken inside a handler. */
    fun drainUnbinds(): List<String> = nativeDrainUnbinds(handle).toList()

    /** The wallets this session answered wallet_locked for since the last call, each once: granted and held, but
     * their seed is not open, so their addresses did not go. [app.airnox.vault.device.SapSessionDriver.pump] hands
     * them to [app.airnox.vault.device.LockedWalletAsks], which the phone names after the sync. */
    fun drainLockedAsks(): List<String> = nativeDrainLockedAsks(handle).toList()

    /** Whether the desktop has asked this session a META_PULL of a wallet it is bound to: the address-book read a
     * desktop sync makes as its last step, once its addresses have landed. */
    fun servedAddressBookRead(): Boolean = nativeServedAddressBookRead(handle)

    /** What the peer asks this device to sign, as one atomic snapshot: fields read through separate calls could
     * mix two requests on one screen. Every field is verified by the device, so a confirm screen may show any of
     * it as fact. */
    class PendingSignature(
        /** Names this request: pass it back with the decision, and a decision whose token no longer names the held
         * request does nothing. It orders decisions and is no secret. */
        val token: Long,
        kindCode: Int,
        val wi: String,
        /** The addresses that WILL be signed; for a transaction the whole set (approving is all-or-nothing). */
        val urns: Array<String>,
        /** The chain of each signed URN, index-aligned with [urns], read from the URN the device parsed. */
        val chainKeys: Array<String>,
        /** What the DEVICE recomputed and will sign, index-aligned with [urns]; the authority on what is signed. */
        val digests: Array<ByteArray>,
        /** The digest profile of each signed item, index-aligned with [urns]. */
        val digestProfileIds: Array<String>,
        val messageKind: String,
        /** The raw message for [Kind.MESSAGE]; for `eip712` the device's own reading of the typed data; empty for
         * a transaction, where [digests] are what gets signed. */
        val messageBody: ByteArray,
        /** What the DEVICE worked out about each item, index-aligned with [urns]; empty for a message, except the
         * one allowance of an `eip712`. */
        val screening: Array<ScreenedOperation>,
        /** What the device worked out about the whole request. Empty where the item is the transaction; on a UTXO
         * family it is the only place the outputs exist. */
        val transaction: ScreenedTransaction = ScreenedTransaction.EMPTY,
        /** The system rules' verdict on this request, evaluated on this device. [policyBlocked] means a rule
         * refused it: it is never signed, and there is no Accept button. [policyRefusal] is the rule's sentence. */
        val policyBlocked: Boolean = false,
        val policyRefusal: String = "",
        policyCodes: IntArray = IntArray(0),
        policySeverities: IntArray = IntArray(0),
        policySubjects: Array<String> = emptyArray(),
        /** THE TON WALLET CONTRACT the request states ("v3r2", "v4r2", "v5r1"), which the core checked against the
         * signed body's own layout; empty when the request states none, and always for a message. */
        val walletVersion: String = "",
        val fromAddresses: Array<String> = emptyArray(),
    ) {
        /** The verdict's findings: a WARN row is shown, a BLOCK row is the refusal. Ragged input is fatal. */
        val policyFindings: List<ScreenedOperation.Finding> =
            ScreenedOperation.findingsOf(policyCodes, policySeverities, policySubjects)

        /** Which interactive signing op is pending. */
        enum class Kind { TRANSACTION, MESSAGE }

        // FAIL LOUD on an unknown code, like Phase.fromNative: mapping an unrecognised kind onto TRANSACTION
        // would render a future op (typed data, say) on a transaction confirm screen — describing to the
        // user an operation class other than the one being signed.
        val kind: Kind = when (kindCode) {
            1 -> Kind.TRANSACTION
            2 -> Kind.MESSAGE
            else -> error("unknown pending-signature kind $kindCode")
        }
    }

    /** WHAT THE DEVICE WORKED OUT about one item of a held transaction, the derived half of the review screen:
     * every field came out of the preimage this device is about to hash, unlike the desktop's `meta`, a claim (a
     * compromised desktop can display one operation and submit another). */
    class ScreenedOperation(
        derivationCode: Int,
        kindCode: Int,
        val counterparty: String,
        val recipient: String,
        val spender: String,
        val amount: String,
        amountUnitCode: Int,
        // The token's scale when the signed bytes state it, else -1. Never a lookup: without it the screen says
        // "smallest units".
        val amountDecimals: Int = -1,
        val nativeValue: String,
        val gasLimit: Long,
        findingCodes: IntArray,
        findingSeverities: IntArray,
        findingSubjects: Array<String>,
        // The EVM NONCE and the FEE CAP — the most this transaction may pay for execution, in wei — read out of the
        // preimage; empty unless derived.
        val nonce: String = "",
        val feeCap: String = "",
        val messageBytes: ByteArray = ByteArray(0),
        // The first byte of the preimage this item's digest is taken over, 0..255, or -1 for an empty one: on EVM it
        // names the transaction's envelope. A fact about those bytes whatever the derivation; a reader trusts it as
        // the envelope only on a DERIVED item. Defaulted to -1, "no byte", for the fakes.
        val leadingByte: Int = -1,
    ) {
        /** [messageBytes] decoded as UTF-8: a MESSAGE's text, or a Solana memo beside the operation it travels
         * with; else empty. */
        val message: String = String(messageBytes, Charsets.UTF_8)

        /** Whether the facts here were read off the preimage, or are simply not available on this device. */
        enum class Derivation { NOT_AVAILABLE, DERIVED }

        /** What the bytes say the operation does — never what anything claims. */
        enum class OperationKind {
            UNKNOWN, NATIVE_TRANSFER, CONTRACT_CREATION, TOKEN_TRANSFER, ALLOWANCE, SWAP,
            // A text sent to an account in the call data.
            MESSAGE,
        }

        /** What [amount] counts, so a screen can never label the wrong unit. */
        // NATIVE_ALL: all of the native coin the transaction pays its gas with, less the fee (a Sui send of everything);
        // the figure is chain state, so `amount` is empty.
        enum class AmountUnit { NONE, NATIVE, TOKEN, NATIVE_ALL }

        /** One screening finding; its wording belongs to the UI. Append only, in the native library's order: these
         * are mapped back by ordinal, and a value inserted in the middle would relabel what a user is shown. */
        enum class Code {
            KNOWN_GOOD_CONTRACT,
            UNVERIFIED_CONTRACT,
            ALLOWANCE,
            UNLIMITED_ALLOWANCE,
            IMPLAUSIBLE_GAS_FOR_TRANSFER,
            UNRECOGNISED_CALL,

            // The three a MESSAGE-shaped family needs. EVM signs one call to one contract, so "what does
            // this do" and "to what" have single answers; a Solana message is a LIST of instructions over a
            // table of accounts, and each of these names a way that list can fail to reduce to one statement.
            UNNAMED_TOKEN,
            UNRESOLVED_ACCOUNT,
            MULTIPLE_TRANSFERS,

            // The two that belong to the REQUEST rather than to any item, and therefore only ever arrive on
            // [ScreenedTransaction].
            TRANSACTION_NOT_SUPPLIED,
            TRANSACTION_NOT_BOUND,

            // A system rule matched: value lost, stranded or diverted. On a message: its text becomes a call if the
            // recipient runs code.
            SYSTEM_ADDRESS,
            TEXT_MAY_CALL,

            // How a Solana wallet is drained with nothing leaving at signing time — a durable nonce
            // (the signature never expires), control of an account handed over, a token account closed to any
            // account but the signing key's own, another signer included.
            SIGNATURE_NEVER_EXPIRES,
            CONTROL_HANDED_OVER,
            ACCOUNT_CLOSED_TO_OTHER,

            // An increaseAllowance (EVM, TRON): the amount shown is added to what the spender already holds.
            ALLOWANCE_ADDITIVE,
        }

        /** How hard a finding presses on the user. BLOCK is a refusal: nothing is signed. */
        enum class Severity { NOTE, WARNING, MUST_ACKNOWLEDGE, BLOCK }

        /** One finding and its bare subject — an address, a selector, a number. */
        data class Finding(val code: Code, val severity: Severity, val subject: String)

        val derivation: Derivation = Derivation.entries.getOrNull(derivationCode)
            ?: error("unknown derivation code $derivationCode")
        val kind: OperationKind = OperationKind.entries.getOrNull(kindCode)
            ?: error("unknown operation-kind code $kindCode")
        val amountUnit: AmountUnit = AmountUnit.entries.getOrNull(amountUnitCode)
            ?: error("unknown amount-unit code $amountUnitCode")

        /** The findings, rebuilt from three index-aligned native arrays. Ragged input is fatal: zipping to the
         * shortest could show a warning about the wrong address. */
        val findings: List<Finding> = findingsOf(findingCodes, findingSeverities, findingSubjects)

        companion object {
            /** Three index-aligned native arrays as findings; ragged input and an unknown code are fatal. */
            fun findingsOf(codes: IntArray, severities: IntArray, subjects: Array<String>): List<Finding> {
                require(codes.size == severities.size && codes.size == subjects.size) {
                    "ragged screening findings: ${codes.size}/${severities.size}/${subjects.size}"
                }
                return codes.indices.map { i ->
                    Finding(
                        code = Code.entries.getOrNull(codes[i]) ?: error("unknown finding code ${codes[i]}"),
                        severity = Severity.entries.getOrNull(severities[i])
                            ?: error("unknown finding severity ${severities[i]}"),
                        subject = subjects[i],
                    )
                }
            }
        }

        /** Whether some finding demands an explicit acknowledgement before this may be accepted. A screen must not
         * accept while it holds. */
        val requiresAcknowledgement: Boolean get() = findings.any { it.severity == Severity.MUST_ACKNOWLEDGE }
    }

    /** What the device worked out about the whole transaction. On Bitcoin it is answered only once every input is
     * bound to the same outputs; [inputsValue] and [fee] come only from what the signatures commit to. */
    class ScreenedTransaction(
        derivationCode: Int,
        /** Smallest units, decimal: the outputs that do NOT come back. Empty when nothing was derived. */
        val totalLeaving: String,
        /** Smallest units, decimal — read from the previous transactions; empty when they did not vouch for it. */
        val inputsValue: String,
        /** Smallest units, decimal — inputs minus outputs, read as [inputsValue] is. */
        val fee: String,
        outputAddresses: Array<String>,
        outputValues: Array<String>,
        outputReturnsToSender: BooleanArray,
        findingCodes: IntArray,
        findingSeverities: IntArray,
        findingSubjects: Array<String>,
    ) {
        /** One output, as read off the bytes. [address] is empty for a script this build does not name. False for
         * "ours" does not mean it leaves the wallet: show it as a payee the device cannot vouch for. */
        data class Output(val address: String, val value: String, val returnsToSender: Boolean)

        val derivation: ScreenedOperation.Derivation =
            ScreenedOperation.Derivation.entries.getOrNull(derivationCode)
                ?: error("unknown derivation code $derivationCode")

        /** The outputs, rebuilt from three index-aligned native arrays. */
        val outputs: List<Output> = run {
            require(
                outputAddresses.size == outputValues.size &&
                    outputAddresses.size == outputReturnsToSender.size
            ) {
                "ragged screened outputs: ${outputAddresses.size}/${outputValues.size}/" +
                    "${outputReturnsToSender.size}"
            }
            outputAddresses.indices.map { i ->
                Output(outputAddresses[i], outputValues[i], outputReturnsToSender[i])
            }
        }

        /** The findings about the transaction as a whole. Ragged input is fatal. */
        val findings: List<ScreenedOperation.Finding> =
            ScreenedOperation.findingsOf(findingCodes, findingSeverities, findingSubjects)

        /** Whether some finding about the whole transaction demands an explicit acknowledgement, asked once. A
         * screen must combine it with the per-item ones. */
        val requiresAcknowledgement: Boolean
            get() = findings.any { it.severity == ScreenedOperation.Severity.MUST_ACKNOWLEDGE }

        /** Whether there is anything at all to render here. */
        val hasAnything: Boolean get() = outputs.isNotEmpty() || findings.isNotEmpty()

        companion object {
            /** For a family whose item is its transaction: nothing derived and no finding, because nothing is
             * missing. */
            val EMPTY: ScreenedTransaction = ScreenedTransaction(
                derivationCode = ScreenedOperation.Derivation.NOT_AVAILABLE.ordinal,
                totalLeaving = "",
                inputsValue = "",
                fee = "",
                outputAddresses = emptyArray(),
                outputValues = emptyArray(),
                outputReturnsToSender = BooleanArray(0),
                findingCodes = IntArray(0),
                findingSeverities = IntArray(0),
                findingSubjects = emptyArray(),
            )
        }
    }

    /** The desktop's word that a signature this session produced reached the network. Both strings are the peer's:
     * display them, never decide by them. */
    class BroadcastReceipt(val reqId: Long, val chainKey: String, val txHash: String)

    /** The outcome of [approveSignature]. */
    enum class ApproveOutcome {
        /** A real signature was produced and its response sealed + queued for transmission. */
        SIGNED,

        /** Nothing was signed: the wallet is locked or gone and an error was sent instead, or a system rule
         * blocked the request and a rejection went. */
        SIGN_FAILED,

        /** Nothing was done on a live session: the token names a request that is no longer pending. Reported
         * apart, because it must never be taken for a signature or a rejection: the peer received no reply. */
        STALE,
    }

    /** The pending request, or null if there is none. */
    fun pendingSignature(): PendingSignature? = nativePendingSignature(handle)

    /** The broadcast receipt for the last signature this session produced, or null. A receipt for anything else is
     * dropped, and a new signature clears it. */
    fun receiptForOurSignature(): BroadcastReceipt? = nativeReceiptForOurSignature(handle)

    /** The token of the last held request the DESKTOP WITHDREW with a SIGN_WITHDRAW, or 0. A request resolved
     * here, swept by the app lock, or reusing the req_id of an earlier withdrawal never is. */
    fun withdrawnToken(): Long = nativeWithdrawnToken(handle)

    /** Approves the request named by [token]: the moment this device signs. Call it only after an explicit human
     * approval. A token this session never issued throws. */
    fun approveSignature(token: Long): ApproveOutcome = when (val code = nativeApproveSignature(handle, token)) {
        0 -> ApproveOutcome.SIGNED
        1 -> ApproveOutcome.SIGN_FAILED
        2 -> ApproveOutcome.STALE
        // Fail loud rather than take an unknown outcome for STALE: the UI would then tell the user the decision
        // arrived too late while the device had sent a rejection.
        else -> error("unknown approve outcome $code")
    }

    /** Rejects the request named by [token]. False when the token is stale: nothing was sent, and the screen must
     * not claim a rejection. */
    fun rejectSignature(token: Long, reason: RejectReason): Boolean =
        nativeRejectSignature(handle, token, reason.code)

    /** Why a signature was refused, as the SIGN_REJECT's wire reason. */
    enum class RejectReason(val code: Int) { USER(9), POLICY(10), TIMED_OUT(16) }

    /** Abandons the request named by [token] with a protocol error: nobody decided against signing, but this
     * device cannot hold it any longer. */
    fun failPendingSignature(token: Long, reason: FailReason): Boolean =
        nativeFailPendingSignature(handle, token, reason.code)

    /** Why a held request was given up without the answer it asked for, as the error code the peer is told. */
    enum class FailReason(val code: Int) { WALLET_LOCKED(11), BUSY(14), REJECTED_BY_USER(9), TIMED_OUT(16) }

    /** An address verification the desktop asked for and this device holds for its screen. Every field is the
     * device's own: [urn] as it parsed it, [address] as it derived it from its own seed. */
    class PendingVerify(
        val token: Long,
        val reqId: Long,
        val urn: String,
        val address: String,
        val wi: String,
        val chainKey: String,
        /** The TON wallet contract the request named and [address] is derived under; empty when it named none. */
        val walletVersion: String = "",
    )

    /** The held address verification, or null if there is none. */
    fun pendingVerify(): PendingVerify? = nativePendingVerify(handle)

    /** The user has compared the address on this screen: send the derivation back. Call it only from an explicit
     * human act. */
    fun acknowledgeVerify(token: Long): Boolean = nativeAcknowledgeVerify(handle, token)

    /** Abandons the held verification with a protocol error: the screen goes away without the user's comparison. */
    fun failPendingVerify(token: Long, reason: FailReason): Boolean =
        nativeFailPendingVerify(handle, token, reason.code)

    /** Seal an authenticated SESSION_CLOSE into the outbound queue — the goodbye [close] cannot say. [close] is a
     * LOCAL teardown: it zeroizes the endpoint and the peer finds out only by timing out. The caller drains with
     * [takeOutbound], writes the frames over its transport, and only then calls [close]. */
    fun closeSession(): Boolean = nativeCloseSession(handle)

    /** Close the session, zeroizing the endpoint's private. Idempotent. */
    override fun close() {
        val h = handle
        handle = 0
        if (h != 0L) nativeClose(h)
    }

    // ── The animated-QR driver (QrLink) ──────────────────────────────────────────────────────────────────
    // Delegates to the native library; see QrLink for what each call means and what attaching takes
    // over. Nothing here interprets frames — that is the SAP stack's job on the other side of the queue.

    override fun attachQr() = nativeQrAttach(handle)

    override fun detachQr() = nativeQrDetach(handle)

    override fun pumpQr(): Boolean = nativeQrPump(handle)

    override fun ingestQr(frame: ByteArray) = nativeQrIngest(handle, frame)

    override fun qrCarousel(): List<ByteArray> = nativeQrCarousel(handle).asList()

    override fun clearQrCarousel() = nativeQrClearCarousel(handle)

    override fun qrFrameText(): SapQrCodec.FrameText =
        if (negotiatedDeflate()) SapQrCodec.FrameText.BASE45 else SapQrCodec.FrameText.BASE64URL

    companion object {
        init {
            System.loadLibrary("airnox_vault")
        }

        /** Installs the verified tokens, the only list the signing screen checks contracts against. A malformed
         * document throws, because it must not pass as an empty list. */
        fun installTrustedTokens(json: ByteArray): Int = nativeInstallTrustedTokens(json)

        /** Opens a responder session on the [sealedIdentity] under [appPassword], for the peer pinned by its full
         * static. A static with no record in [peerStore] is refused, never served with empty rights. */
        internal fun open(
            appPassword: CharArray,
            sealedIdentity: ByteArray,
            pinnedPeerStatic: ByteArray,
            peerStore: NativePeerStore,
            transport: Transport,
            schemaMin: Int,
            schemaMax: Int,
            maxFramePayload: Int,
            maxMessageSize: Int,
            // The wallet REGISTRY at this moment — every wallet this phone holds, open or not. WALLET_LIST serves it
            // (ACL-filtered) and the SESSION_ACK's wallet_set_digest names it. REQUIRED, never defaulted: a caller
            // that forgot it would serve an empty list, and a desktop applies REMOVALS from that list.
            registry: List<ServedWallet>,
            // Each wallet's address-book document by its id. A wallet with no entry, or a null one, is served no
            // state.
            addressBooks: Map<String, ByteArray?> = emptyMap(),
            // The device's ADVERTISED identity in the session caps (untrusted, display-only on the desktop).
            // Defaults to this build: OS token "android", the device model, and the mobile app version.
            deviceOs: String = "android",
            deviceModel: String = Build.MODEL ?: "",
            deviceAppVersion: String = BuildConfig.VERSION_NAME,
        ): SapSession =
            SapSession(
                nativeOpen(
                    appPassword, sealedIdentity, pinnedPeerStatic, peerStore.nativeHandle(), transport.code,
                    schemaMin, schemaMax, maxFramePayload, maxMessageSize,
                    deviceOs, deviceModel, deviceAppVersion,
                    registry.map { it.wi }.toTypedArray(), registry.map { it.seedMode }.toTypedArray(),
                    registry.map { it.name }.toTypedArray(), registry.map { addressBooks[it.wi] }.toTypedArray(),
                ),
            )

        /** A decoy responder over [transport]: [sealedIdentity] is unsealed exactly as [open] does and wiped at
         * once, then the session runs over a random static pinned to a random peer, with no peer record and no
         * wallet. No first message can complete its handshake. */
        internal fun openDecoy(
            appPassword: CharArray,
            sealedIdentity: ByteArray,
            transport: Transport,
            schemaMin: Int,
            schemaMax: Int,
            maxFramePayload: Int,
            maxMessageSize: Int,
        ): SapSession = SapSession(
            nativeOpenDecoy(
                appPassword, sealedIdentity, transport.code, schemaMin, schemaMax, maxFramePayload, maxMessageSize,
            ),
        )

        @JvmStatic private external fun nativeOpenDecoy(
            appPassword: CharArray,
            sealedIdentity: ByteArray,
            transport: Int,
            schemaMin: Int,
            schemaMax: Int,
            maxFramePayload: Int,
            maxMessageSize: Int,
        ): Long

        @JvmStatic private external fun nativeOpen(
            appPassword: CharArray,
            sealedIdentity: ByteArray,
            pinnedPeerStatic: ByteArray,
            peerStoreHandle: Long,
            transport: Int,
            schemaMin: Int,
            schemaMax: Int,
            maxFramePayload: Int,
            maxMessageSize: Int,
            deviceOs: String,
            deviceModel: String,
            deviceAppVersion: String,
            registryWis: Array<String>,
            registrySeedModes: Array<String>,
            registryNames: Array<String>,
            registryBooks: Array<ByteArray?>,
        ): Long

        @JvmStatic private external fun nativeCloseSession(handle: Long): Boolean
        @JvmStatic private external fun nativeClose(handle: Long)
        @JvmStatic private external fun nativeDeliverInbound(handle: Long, frame: ByteArray)
        @JvmStatic private external fun nativeTakeOutbound(handle: Long): ByteArray?
        @JvmStatic private external fun nativePump(handle: Long): Int
        @JvmStatic private external fun nativeInboundSize(handle: Long): Int
        @JvmStatic private external fun nativePhase(handle: Long): Int
        @JvmStatic private external fun nativePeerDeviceInfo(handle: Long): Array<String>
        @JvmStatic private external fun nativeHandshakeRefused(handle: Long): Boolean
        @JvmStatic private external fun nativeNegotiatedDeflate(handle: Long): Boolean
        // Boxed, so null (accepted none) needs no in-band sentinel; the long carries the counter's raw bits.
        @JvmStatic private external fun nativePersistedRequestCounter(handle: Long): Long?
        @JvmStatic private external fun nativeDrainUnbinds(handle: Long): Array<String>
        @JvmStatic private external fun nativeDrainLockedAsks(handle: Long): Array<String>
        @JvmStatic private external fun nativeServedAddressBookRead(handle: Long): Boolean

        // The signing seam. The snapshot is built natively so the whole pending view is read under ONE lock
        // acquisition; the resolvers each take the snapshot's token (see PendingSignature.token).
        @JvmStatic private external fun nativeInstallTrustedTokens(json: ByteArray): Int
        @JvmStatic private external fun nativePendingSignature(handle: Long): PendingSignature?
        @JvmStatic private external fun nativeApproveSignature(handle: Long, token: Long): Int
        @JvmStatic private external fun nativeRejectSignature(handle: Long, token: Long, reason: Int): Boolean
        @JvmStatic private external fun nativeFailPendingSignature(handle: Long, token: Long, code: Int): Boolean
        @JvmStatic private external fun nativeReceiptForOurSignature(handle: Long): BroadcastReceipt?
        @JvmStatic private external fun nativeWithdrawnToken(handle: Long): Long
        // The VERIFY_ADDR seam: the same one-lock snapshot and token-guarded resolvers.
        @JvmStatic private external fun nativePendingVerify(handle: Long): PendingVerify?
        @JvmStatic private external fun nativeAcknowledgeVerify(handle: Long, token: Long): Boolean
        @JvmStatic private external fun nativeFailPendingVerify(handle: Long, token: Long, code: Int): Boolean
        @JvmStatic private external fun nativeQrAttach(handle: Long)
        @JvmStatic private external fun nativeQrDetach(handle: Long)
        @JvmStatic private external fun nativeQrPump(handle: Long): Boolean
        @JvmStatic private external fun nativeQrIngest(handle: Long, frame: ByteArray)
        @JvmStatic private external fun nativeQrCarousel(handle: Long): Array<ByteArray>
        @JvmStatic private external fun nativeQrClearCarousel(handle: Long)
    }
}
