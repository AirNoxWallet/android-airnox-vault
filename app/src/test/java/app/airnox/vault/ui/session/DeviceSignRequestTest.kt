package app.airnox.vault.ui.session

import app.airnox.vault.chain.PINNED_CHAIN_TICKERS
import app.airnox.vault.chain.PINNED_TEST_NETWORKS
import app.airnox.vault.R
import app.airnox.vault.text.ProtocolText
import app.airnox.vault.text.UiMessage
import app.airnox.vault.transport.SapSession
import app.airnox.vault.wallet.WalletStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure-JVM coverage for the display projection of a held signing request. */
class DeviceSignRequestTest {

    private val evmUrn = "urn:mhda:nt:evm:ci:1:dt:bip44:dp:m/44'/60'/0'/0/0:wi:73c5da0a03d2d080"
    private val btcUrn = "urn:mhda:nt:bitcoin:ci:bitcoin:dt:bip84:dp:m/84'/0'/0'/0/0:wi:73c5da0a03d2d080"

    private fun pending(
        token: Long = 1L,
        kindCode: Int = 1,
        wi: String = "73c5da0a03d2d080",
        urns: Array<String> = arrayOf(evmUrn),
        chainKeys: Array<String> = arrayOf("nt:evm:ci:1"),
        digests: Array<ByteArray> = arrayOf(ByteArray(32) { it.toByte() }),
        profiles: Array<String> = arrayOf("evm-keccak256"),
        messageKind: String = "",
        messageBody: ByteArray = ByteArray(0),
        screening: Array<SapSession.ScreenedOperation> =
            if (kindCode == 1) Array(urns.size) { notDerived() } else emptyArray(),
        transaction: SapSession.ScreenedTransaction = SapSession.ScreenedTransaction.EMPTY,
        walletVersion: String = "",
        fromAddresses: Array<String> = emptyArray(),
    ) = SapSession.PendingSignature(
        token, kindCode, wi, urns, chainKeys, digests, profiles, messageKind, messageBody, screening,
        transaction, walletVersion = walletVersion, fromAddresses = fromAddresses,
    )

    @Test
    fun theNameIsTheSigningWalletsLookedUpByItsId() {
        // Two wallets, the signing one second: a lookup that ignored the id would name the first.
        val other = "0000000000000a11"
        val signer = "73c5da0a03d2d080"
        try {
            WalletStore.add(other, "Alpha", "BIP-39", ByteArray(0), imported = false)
            WalletStore.add(signer, "Beta", "BIP-39", ByteArray(0), imported = false)
            assertEquals("Beta", DeviceSignRequest.of(pending(wi = signer)).walletName)
            // No wallet by that id: no name, and the title falls back to the id.
            assertEquals("", DeviceSignRequest.of(pending(wi = "00000000000000bb")).walletName)
        } finally {
            WalletStore.remove(other)
            WalletStore.remove(signer)
        }
    }

    @Test
    fun aTransactionProjectsEveryDeviceVerifiedField() {
        val r = DeviceSignRequest.of(pending())
        assertTrue(r.undisplayable == null)
        assertTrue(r.isTransaction)
        assertEquals(1L, r.token)
        assertEquals("73c5da0a03d2d080", r.walletId)
        assertEquals(1, r.items.size)
        val item = r.items[0]
        assertEquals(evmUrn, item.urn)
        assertEquals("nt:evm:ci:1", item.chainKey)
        assertEquals("Ethereum", item.chainTitle)
        assertEquals("evm-keccak256", item.digestProfileId)
        assertEquals("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f", item.digestHex)
        assertEquals("m/44'/60'/0'/0/0", item.derivationPath)
        assertEquals("bip44", item.derivationType)
    }

    @Test
    fun aMultiItemTransactionKeepsEveryItemIndexAligned() {
        // UTXO-shaped: one approval, several signatures. Each row must carry ITS OWN chain and digest.
        val r = DeviceSignRequest.of(
            pending(
                urns = arrayOf(evmUrn, btcUrn),
                chainKeys = arrayOf("nt:evm:ci:1", "nt:bitcoin:ci:bitcoin"),
                digests = arrayOf(ByteArray(32) { 0xaa.toByte() }, ByteArray(32) { 0xbb.toByte() }),
                profiles = arrayOf("evm-keccak256", "btc-sighash"),
            ),
        )
        assertTrue(r.undisplayable == null)
        assertEquals(2, r.items.size)
        assertEquals("Ethereum", r.items[0].chainTitle)
        assertEquals("aa".repeat(32), r.items[0].digestHex)
        assertEquals("Bitcoin", r.items[1].chainTitle)
        assertEquals("bb".repeat(32), r.items[1].digestHex)
        assertEquals("bip84", r.items[1].derivationType)
    }

    // Every network of the pinned core's manifest, through the request a desktop would send for it.
    @Test
    fun everyTestNetworkOfTheManifestMarksItsRequestAndNoOtherNetworkDoes() {
        val marked = PINNED_CHAIN_TICKERS.keys.filter { key ->
            DeviceSignRequest.of(pending(urns = arrayOf("urn:mhda:$key:dt:bip44:dp:m/0"), chainKeys = arrayOf(key))).onTestNetwork
        }
        assertEquals(PINNED_TEST_NETWORKS, marked.toSet())
        val families = setOf("evm", "bitcoin", "tron", "solana", "sui", "ton")
        assertEquals("each family has a test network, marked", families, marked.map { it.split(':')[1] }.toSet())
        assertTrue("nt:bitcoin:ci:bitcoin_testnet" in marked)
    }

    @Test
    fun aRequestIsMarkedATestOnlyWhenEveryItemIs() {
        fun over(vararg keys: String) = DeviceSignRequest.of(
            pending(
                urns = Array(keys.size) { "urn:mhda:${keys[it]}:dt:bip84:dp:m/0" },
                chainKeys = arrayOf(*keys),
                digests = Array(keys.size) { ByteArray(32) },
                profiles = Array(keys.size) { "p" },
            ),
        )
        val test = "nt:bitcoin:ci:bitcoin_testnet"
        assertTrue(over(test, test).onTestNetwork)
        val mixed = over(test, "nt:bitcoin:ci:bitcoin")
        assertFalse("a real network never stands under the mark", mixed.onTestNetwork)
        assertEquals(listOf(true, false), mixed.items.map { it.testnet })
        assertFalse("a request that cannot be shown marks nothing", DeviceSignRequest.of(pending(urns = emptyArray())).onTestNetwork)
    }

    @Test
    fun aRaggedSnapshotIsNotDisplayableAndYieldsNoItems() {
        // The core contract is index alignment. If it is ever broken, zipping to the shortest array would
        // draw a row pairing one item's chain with another's digest - a user approving something they did
        // not read. Fail closed: no items, and the screen has no approve path.
        val ragged = DeviceSignRequest.of(
            pending(urns = arrayOf(evmUrn, btcUrn), chainKeys = arrayOf("nt:evm:ci:1")),
        )
        assertFalse(ragged.undisplayable == null)
        assertEquals(
            "the screen must be able to say WHY",
            UiMessage.of(R.string.session_undisplayable_ragged),
            ragged.undisplayable?.reason,
        )
        assertTrue(ragged.items.isEmpty())

        assertFalse(
            DeviceSignRequest.of(pending(digests = arrayOf(ByteArray(32), ByteArray(32)))).undisplayable == null,
        )
        assertFalse(DeviceSignRequest.of(pending(profiles = arrayOf("a", "b"))).undisplayable == null)
    }

    @Test
    fun anEmptyItemSetIsNotDisplayable() {
        val r = DeviceSignRequest.of(
            pending(
                urns = emptyArray(),
                chainKeys = emptyArray(),
                digests = emptyArray(),
                profiles = emptyArray(),
            ),
        )
        assertFalse("nothing to sign is nothing to show", r.undisplayable == null)
    }

    @Test
    fun aChainTheDictionaryDoesNotNameIsShownByItsHalvesInAnIsolate() {
        val r = DeviceSignRequest.of(pending(chainKeys = arrayOf("nt:evm:ci:999999991")))
        assertEquals(ProtocolText.of("evm / 999999991"), r.items[0].chainTitle)
        assertFalse(r.items[0].testnet)
    }

    @Test
    fun aChainKeyThatIsNotOneIsShownAsAQuestionMarkNeverAsItself() {
        val r = DeviceSignRequest.of(pending(chainKeys = arrayOf("Ethereum\u202E")))
        assertEquals(ProtocolText.of("?"), r.items[0].chainTitle)
    }

    @Test
    fun aChainOffTheRosterIsShownByTheDictionarysName() {
        val r = DeviceSignRequest.of(pending(chainKeys = arrayOf("nt:evm:ci:31337")))
        assertEquals("GoChain Testnet", r.items[0].chainTitle)
        assertEquals("GoChain Testnet", DeviceSignRequest.chainTitle("nt:evm:ci:31337"))
        assertFalse("only the manifest marks a test network", r.items[0].testnet)
    }

    @Test
    fun aReadableMessageIsShownAsTextAndAsBytes() {
        val body = "Sign in to example.com".toByteArray(Charsets.UTF_8)
        val r = DeviceSignRequest.of(pending(kindCode = 2, messageKind = "eip191", messageBody = body))
        assertFalse(r.isTransaction)
        assertEquals("eip191", r.messageKind)
        assertEquals("Sign in to example.com", r.messageText)
        assertEquals(DeviceSignRequest.hex(body), r.messageHex)
    }

    private fun solanaMessage(body: ByteArray) = pending(
        kindCode = 2,
        messageKind = "solana_msg",
        messageBody = body,
        urns = arrayOf("urn:mhda:nt:solana:ci:mainnet:dt:slip10:dp:m/44'/501'/0'/0':wi:73c5da0a03d2d080"),
        chainKeys = arrayOf("nt:solana:ci:mainnet"),
        digests = arrayOf(body.copyOf()), // solana_msg: the digest IS the body
        profiles = arrayOf("solana-raw"),
    )

    @Test
    fun aSolanaMessageIsShownAsTextAndAsBytesUnderItsKind() {
        val body = "Sign in to example.com".toByteArray(Charsets.UTF_8)
        val r = DeviceSignRequest.of(solanaMessage(body))
        assertFalse(r.isTransaction)
        assertNull(r.undisplayable)
        assertEquals("solana_msg", r.messageKind)
        assertEquals("nt:solana:ci:mainnet", r.items.single().chainKey)
        assertEquals("Sign in to example.com", r.messageText)
        assertEquals(DeviceSignRequest.hex(body), r.messageHex)
        assertEquals("a digest that IS the body is shown once, as the message", "", r.items.single().digestHex)
    }

    @Test
    fun aCyrillicLedSolanaMessageIsShownAsText() {
        val body = "Привет, example.com".toByteArray(Charsets.UTF_8)
        val r = DeviceSignRequest.of(solanaMessage(body))
        assertEquals("Привет, example.com", r.messageText)
        assertEquals(DeviceSignRequest.hex(body), r.messageHex)
    }

    @Test
    fun aBinarySolanaMessageIsBytesOnly() {
        // What the core signs (a low first byte, not UTF-8 text, not transaction-shaped) and no text gate passes.
        val body = byteArrayOf(0x01, 0xff.toByte(), 0xfe.toByte(), 0x00)
        val r = DeviceSignRequest.of(solanaMessage(body))
        assertNull(r.messageText)
        assertEquals("01fffe00", r.messageHex)
    }

    @Test
    fun anOversizedSolanaMessageEncodesNeitherItsBodyNorItsDigest() {
        val r = DeviceSignRequest.of(solanaMessage(ByteArray(DeviceSignRequest.MAX_DISPLAY_BODY_BYTES + 1) { 0x41 }))
        assertNotNull(r.undisplayable)
        assertEquals("", r.messageHex)
        assertEquals("", r.items.single().digestHex)
    }

    @Test
    fun aHashedMessageKindKeepsItsDigestRow() {
        val r = DeviceSignRequest.of(pending(kindCode = 2, messageKind = "eip191", messageBody = "hi".toByteArray()))
        assertEquals(64, r.items.single().digestHex.length)
    }

    @Test
    fun anUnknownPendingKindFailsLoudly() {
        val e = runCatching { pending(kindCode = 9, messageKind = "solana_msg") }.exceptionOrNull()
        assertTrue("an unknown kind code is an error, not a transaction", e is IllegalStateException)
    }

    @Test
    fun aBinaryMessageIsBytesOnly() {
        // Java's UTF-8 decoder SUBSTITUTES U+FFFD for invalid bytes instead of failing, so "it decoded" is
        // not evidence of text. The round-trip check is what actually rejects this.
        val body = byteArrayOf(0xff.toByte(), 0xfe.toByte(), 0x00, 0x01)
        val r = DeviceSignRequest.of(pending(kindCode = 2, messageKind = "sui_msg", messageBody = body))
        assertNull(r.messageText)
        assertEquals("fffe0001", r.messageHex)
    }

    @Test
    fun anOversizedMessageIsRefusedRatherThanTruncated() {
        // The wire admits 256 KB and the sender is the party this screen defends against: half a million hex
        // characters in one text node is a hang exactly when the user needs to reject. Truncating would be
        // worse than refusing — it would ask for a signature over bytes the screen chose not to show.
        val big = ByteArray(DeviceSignRequest.MAX_DISPLAY_BODY_BYTES + 1) { 'a'.code.toByte() }
        val r = DeviceSignRequest.of(pending(kindCode = 2, messageKind = "eip191", messageBody = big))
        assertFalse(r.undisplayable == null)
        // The refusal names the SIZE, because "too big" without a number is a dead end for anyone trying
        // to work out what to do about it. The sentence it goes into is the screen's.
        assertEquals(
            UiMessage.counted(R.plurals.session_undisplayable_oversized, big.size),
            r.undisplayable?.reason,
        )
        assertEquals("the refused body is never even hex-encoded — that work IS the denial of service", "", r.messageHex)
        assertNull(r.messageText)
    }

    @Test
    fun aMessageAtTheDisplayLimitIsStillShown() {
        val atLimit = ByteArray(DeviceSignRequest.MAX_DISPLAY_BODY_BYTES) { 'a'.code.toByte() }
        val r = DeviceSignRequest.of(pending(kindCode = 2, messageKind = "eip191", messageBody = atLimit))
        assertTrue(r.undisplayable == null)
        assertEquals(DeviceSignRequest.MAX_DISPLAY_BODY_BYTES * 2, r.messageHex.length)
    }

    @Test
    fun anOversizedTransactionIsUnaffectedByTheMessageCap() {
        // The cap is about a body a screen must render whole; a transaction carries no body at all.
        val r = DeviceSignRequest.of(pending(messageBody = ByteArray(0)))
        assertTrue(r.undisplayable == null)
    }

    @Test
    fun controlCharactersAndInvisiblesDisqualifyTheTextRendering() {
        // A body carrying a NUL, a carriage return or a bidi override could RENDER as a message other than
        // the one being signed. Newline alone stays legitimate (multi-line messages are ordinary).
        assertNull("NUL", DeviceSignRequest.printableText("a\u0000b".toByteArray()))
        assertNull("carriage return", DeviceSignRequest.printableText("a\rb".toByteArray()))
        assertNull("RTL override", DeviceSignRequest.printableText("pay \u202Ereverse\u202C".toByteArray()))
        assertNull("zero width space", DeviceSignRequest.printableText("zero\u200Bwidth".toByteArray()))
        assertNull("byte order mark", DeviceSignRequest.printableText("\uFEFFbom".toByteArray()))
        assertNull("directional isolate", DeviceSignRequest.printableText("iso\u2066late".toByteArray()))
        // The classes a per-character blocklist misses, and which are exactly why this gate is by CATEGORY:
        assertNull("arabic letter mark (bidi, Cf)", DeviceSignRequest.printableText("pay \u061Cnow".toByteArray()))
        assertNull("soft hyphen", DeviceSignRequest.printableText("in\u00ADvisible".toByteArray()))
        assertNull("word joiner", DeviceSignRequest.printableText("a\u2060b".toByteArray()))
        assertNull("line separator", DeviceSignRequest.printableText("a\u2028b".toByteArray()))
        assertNull("paragraph separator", DeviceSignRequest.printableText("a\u2029b".toByteArray()))
        assertNull("hangul filler renders blank", DeviceSignRequest.printableText("a\u3164b".toByteArray()))
        assertNull("private use", DeviceSignRequest.printableText("a\uE000b".toByteArray()))
        // ASTRAL, so a UTF-16 Char scan would not even see it — the whole TAG block is a tagging channel.
        assertNull("astral tag character", DeviceSignRequest.printableText("a\uDB40\uDC01b".toByteArray()))
        // ...and ordinary text, including astral text, still reads as text.
        assertEquals("line one\nline two", DeviceSignRequest.printableText("line one\nline two".toByteArray()))
        assertEquals("caf\u00E9", DeviceSignRequest.printableText("caf\u00E9".toByteArray()))
        assertEquals("a\uD83D\uDD11b", DeviceSignRequest.printableText("a\uD83D\uDD11b".toByteArray()))
    }

    @Test
    fun anEmptyBodyIsNoText() {
        assertNull(DeviceSignRequest.printableText(ByteArray(0)))
    }

    @Test
    fun aUrnWithoutTheExpectedSegmentsDegradesToEmptyRatherThanThrowing() {
        val r = DeviceSignRequest.of(pending(urns = arrayOf("not-a-urn")))
        assertEquals("", r.items[0].derivationPath)
        assertEquals("", r.items[0].derivationType)
        assertEquals("not-a-urn", r.items[0].urn)
    }

    // ── the REQUEST-level screening: the transaction, not one signature ───────────────────────────── On a UTXO
    // chain a signature covers one INPUT and none of them carries where the money goes.

    /** A bound transaction: two outputs, one of them change, with the fee marked as the claim it is. */
    private fun boundTransaction() = SapSession.ScreenedTransaction(
        derivationCode = 1,
        totalLeaving = "100000",
        inputsValue = "121000",
        fee = "1000",
        outputAddresses = arrayOf("tb1qpayee", "tb1qchange"),
        outputValues = arrayOf("100000", "20000"),
        outputReturnsToSender = booleanArrayOf(false, true),
        findingCodes = IntArray(0),
        findingSeverities = IntArray(0),
        findingSubjects = emptyArray(),
    )

    /** The contradiction: bytes were sent and they are not the ones being signed. Nothing is described. */
    private fun unboundTransaction() = SapSession.ScreenedTransaction(
        derivationCode = 0,
        totalLeaving = "",
        inputsValue = "",
        fee = "",
        outputAddresses = emptyArray(),
        outputValues = emptyArray(),
        outputReturnsToSender = BooleanArray(0),
        findingCodes = intArrayOf(SapSession.ScreenedOperation.Code.TRANSACTION_NOT_BOUND.ordinal),
        findingSeverities = intArrayOf(SapSession.ScreenedOperation.Severity.MUST_ACKNOWLEDGE.ordinal),
        findingSubjects = arrayOf("7"),
    )

    @Test
    fun `the transaction reaches the projection, outputs and all`() {
        val r = DeviceSignRequest.of(pending(transaction = boundTransaction()))
        val tx = assertNotNull(r.transaction).let { r.transaction!! }
        assertEquals(SapSession.ScreenedOperation.Derivation.DERIVED, tx.derivation)
        assertEquals("100000", tx.totalLeaving)
        assertEquals(2, tx.outputs.size)
        assertEquals("tb1qpayee", tx.outputs[0].address)
        assertFalse(tx.outputs[0].returnsToSender)
        // The change output is DERIVED to be change: it pays a program one of the inputs spends from.
        assertTrue(tx.outputs[1].returnsToSender)
        assertFalse(r.requiresAcknowledgement)
    }

    @Test
    fun `a transaction that does not bind gates Accept, and describes nothing`() {
        // THE ONE THAT MATTERS. Not one payee may reach the screen, and the user must not be able to accept
        // past it without saying so — even though every ITEM is unremarkable.
        val r = DeviceSignRequest.of(pending(screening = arrayOf(screened(kind = 1)), transaction = unboundTransaction()))
        assertTrue(r.undisplayable == null)
        assertTrue(r.items.all { it.screening?.requiresAcknowledgement != true })
        assertTrue(r.requiresAcknowledgement)
        assertEquals(0, r.transaction!!.outputs.size)
        assertEquals(
            SapSession.ScreenedOperation.Code.TRANSACTION_NOT_BOUND,
            r.transaction!!.findings.single().code,
        )
    }

    @Test
    fun `a family whose item is its transaction carries nothing here, and says nothing`() {
        // Silence, not a complaint: "transaction not supplied" would be about a field EVM never sends.
        val r = DeviceSignRequest.of(pending(screening = arrayOf(screened(kind = 1))))
        assertFalse(r.transaction!!.hasAnything)
        assertTrue(r.transaction!!.findings.isEmpty())
        assertFalse(r.requiresAcknowledgement)
    }

    @Test
    fun `a message carries no transaction at all`() {
        val r = DeviceSignRequest.of(pending(kindCode = 2, messageKind = "eip191", messageBody = "hi".toByteArray()))
        assertNull(r.transaction)
    }

    @Test
    fun `a request the screen refuses to show leaks no description of itself`() {
        // A ragged snapshot drops the items; it must drop the transaction too, or the screen would still be
        // describing a request it just declared it cannot show.
        val r = DeviceSignRequest.of(
            pending(
                urns = arrayOf(evmUrn, evmUrn),
                chainKeys = arrayOf("nt:evm:ci:1"),   // short on purpose
                transaction = boundTransaction(),
            ),
        )
        assertFalse(r.undisplayable == null)
        assertTrue(r.items.isEmpty())
        assertNull(r.transaction)
    }

    @Test
    fun `ragged outputs are fatal rather than zipped to the shortest`() {
        // Zipping would compose an output out of one entry's payee and another's amount — money shown going
        // somewhere it is not.
        val ex = runCatching {
            SapSession.ScreenedTransaction(
                derivationCode = 1,
                totalLeaving = "1", inputsValue = "1", fee = "0",
                outputAddresses = arrayOf("a", "b"),
                outputValues = arrayOf("1"),
                outputReturnsToSender = booleanArrayOf(false, false),
                findingCodes = IntArray(0), findingSeverities = IntArray(0), findingSubjects = emptyArray(),
            )
        }.exceptionOrNull()
        assertNotNull(ex)
        assertTrue(ex is IllegalArgumentException)
    }

    /** A screening entry for a family this build cannot decode — the honest default for a fixture that is not
     * about the screening. */
    private fun notDerived() = SapSession.ScreenedOperation(
        derivationCode = 0, kindCode = 0, counterparty = "", recipient = "", spender = "", amount = "",
        amountUnitCode = 0, nativeValue = "", gasLimit = 0L,
        findingCodes = IntArray(0), findingSeverities = IntArray(0), findingSubjects = emptyArray(),
    )

    // ── the screening the device derived ────────────────────────────────────────────────────────────

    /** A screening entry with one finding, for the cases that ARE about the screening. */
    private fun screened(
        kind: Int,
        amount: String = "",
        amountUnit: Int = 0,
        findingCode: Int? = null,
        severity: Int = 0,
        subject: String = "",
    ) = SapSession.ScreenedOperation(
        derivationCode = 1, kindCode = kind, counterparty = "0xC0", recipient = "0xR0", spender = "0xS0",
        amount = amount, amountUnitCode = amountUnit, nativeValue = "0", gasLimit = 21000L,
        findingCodes = if (findingCode == null) IntArray(0) else intArrayOf(findingCode),
        findingSeverities = if (findingCode == null) IntArray(0) else intArrayOf(severity),
        findingSubjects = if (findingCode == null) emptyArray() else arrayOf(subject),
    )

    @Test
    fun `the screening reaches each item, index-aligned`() {
        val r = DeviceSignRequest.of(
            pending(
                urns = arrayOf(evmUrn, evmUrn),
                chainKeys = arrayOf("nt:evm:ci:1", "nt:evm:ci:1"),
                digests = arrayOf(ByteArray(32), ByteArray(32) { 1 }),
                profiles = arrayOf("evm-keccak256", "evm-keccak256"),
                screening = arrayOf(
                    screened(kind = 1, amount = "1", amountUnit = 1),
                    screened(kind = 4, findingCode = 2, severity = 2, subject = "0xSpender"),
                ),
            ),
        )
        assertTrue(r.undisplayable == null)
        assertEquals(
            SapSession.ScreenedOperation.OperationKind.NATIVE_TRANSFER,
            r.items[0].screening!!.kind,
        )
        assertEquals(SapSession.ScreenedOperation.OperationKind.ALLOWANCE, r.items[1].screening!!.kind)
        assertEquals("0xSpender", r.items[1].screening!!.findings.single().subject)
    }

    @Test
    fun `one item that demands acknowledgement makes the whole request demand it`() {
        // Approving a transaction is all-or-nothing over every item, so the gate cannot be per-item: a user
        // who ticked nothing must not be able to sign the batch that carries the dangerous one.
        val safe = DeviceSignRequest.of(pending(screening = arrayOf(screened(kind = 1))))
        assertFalse(safe.requiresAcknowledgement)

        val r = DeviceSignRequest.of(
            pending(
                urns = arrayOf(evmUrn, evmUrn),
                chainKeys = arrayOf("nt:evm:ci:1", "nt:evm:ci:1"),
                digests = arrayOf(ByteArray(32), ByteArray(32) { 1 }),
                profiles = arrayOf("evm-keccak256", "evm-keccak256"),
                screening = arrayOf(
                    screened(kind = 1),
                    screened(kind = 4, findingCode = 3, severity = 2, subject = "0xSpender"),
                ),
            ),
        )
        assertTrue(r.requiresAcknowledgement)
    }

    // ── an item the device could not read ───────────────────────────────────────────────────────────

    /** One unread transaction item on [chainKey], under [transaction]. */
    private fun unreadOn(
        chainKey: String,
        transaction: SapSession.ScreenedTransaction = SapSession.ScreenedTransaction.EMPTY,
    ) = DeviceSignRequest.of(pending(chainKeys = arrayOf(chainKey), transaction = transaction))

    private val unreadFamilies = listOf(
        "nt:evm:ci:1", "nt:solana:ci:mainnet", "nt:ton:ci:mainnet", "nt:tron:ci:mainnet", "nt:sui:ci:mainnet",
        // A UTXO input that no transaction above describes.
        "nt:bitcoin:ci:bitcoin",
    )

    @Test
    fun `an item the device could not read gates Accept, on every family the core can leave one unread`() {
        for (chainKey in unreadFamilies) {
            val r = unreadOn(chainKey)
            assertNull(chainKey, r.undisplayable)
            assertTrue(chainKey, r.hasUnreadItem)
            assertTrue("$chainKey: no finding asks for it, the unread item does", r.items.none { it.screening!!.findings.isNotEmpty() })
            assertTrue(chainKey, r.requiresAcknowledgement)
        }
    }

    @Test
    fun `a UTXO input of a transaction read above needs no tick`() {
        // Every Bitcoin send: each input is unreadable by design, the transaction it belongs to was read and is shown.
        val r = unreadOn("nt:bitcoin:ci:bitcoin", boundTransaction())
        assertTrue(r.describedAbove)
        assertFalse(r.hasUnreadItem)
        assertFalse(r.requiresAcknowledgement)
    }

    @Test
    fun `a request the device read is not gated by this`() {
        for (chainKey in unreadFamilies) {
            val r = DeviceSignRequest.of(pending(chainKeys = arrayOf(chainKey), screening = arrayOf(screened(kind = 1))))
            assertFalse(chainKey, r.hasUnreadItem)
            assertFalse(chainKey, r.requiresAcknowledgement)
        }
    }

    @Test
    fun `one unread item among read ones gates the whole request, and so do two`() {
        fun two(first: SapSession.ScreenedOperation, second: SapSession.ScreenedOperation) = DeviceSignRequest.of(
            pending(
                urns = arrayOf(evmUrn, evmUrn),
                chainKeys = arrayOf("nt:evm:ci:1", "nt:evm:ci:1"),
                digests = arrayOf(ByteArray(32), ByteArray(32) { 1 }),
                profiles = arrayOf("evm-keccak256", "evm-keccak256"),
                screening = arrayOf(first, second),
            ),
        )
        assertTrue(two(screened(kind = 1), notDerived()).requiresAcknowledgement)
        assertTrue(two(notDerived(), screened(kind = 1)).requiresAcknowledgement)
        assertTrue(two(notDerived(), notDerived()).hasUnreadItem)
        assertFalse(two(screened(kind = 1), screened(kind = 1)).requiresAcknowledgement)
    }

    @Test
    fun `a message carries no operation, so nothing in it is an unread item`() {
        val r = DeviceSignRequest.of(pending(kindCode = 2, messageKind = "eip191", messageBody = "hi".toByteArray()))
        assertFalse(r.hasUnreadItem)
        assertFalse(r.requiresAcknowledgement)
    }

    @Test
    fun `a call the device read but does not recognise keeps its warning and gets no tick, on every family`() {
        // Deliberate: the device shows what will be signed and says it does not recognise the call. Only a
        // transaction it could not read at all waits for the tick.
        for (chainKey in listOf("nt:evm:ci:1", "nt:solana:ci:mainnet", "nt:ton:ci:mainnet", "nt:tron:ci:mainnet", "nt:sui:ci:mainnet")) {
            val r = DeviceSignRequest.of(
                pending(
                    chainKeys = arrayOf(chainKey),
                    screening = arrayOf(
                        screened(
                            kind = SapSession.ScreenedOperation.OperationKind.UNKNOWN.ordinal,
                            findingCode = SapSession.ScreenedOperation.Code.UNRECOGNISED_CALL.ordinal,
                            severity = SapSession.ScreenedOperation.Severity.WARNING.ordinal,
                        ),
                    ),
                ),
            )
            assertNull(chainKey, r.undisplayable)
            assertEquals(chainKey, SapSession.ScreenedOperation.Code.UNRECOGNISED_CALL, r.items.single().screening!!.findings.single().code)
            assertFalse(chainKey, r.hasUnreadItem)
            assertFalse(chainKey, r.requiresAcknowledgement)
        }
    }

    @Test
    fun `the tick names an unread item only when nothing else asks for it`() {
        assertTrue(unreadOn("nt:evm:ci:1").acknowledgesUnreadItemOnly)
        // Bitcoin inputs under a transaction that is not the one being signed: its warning asks to decline.
        val unbound = unreadOn("nt:bitcoin:ci:bitcoin", unboundTransaction())
        assertTrue(unbound.hasUnreadItem)
        assertTrue(unbound.requiresAcknowledgement)
        assertFalse(unbound.acknowledgesUnreadItemOnly)
        // An unread item beside a read one whose finding demands the tick.
        val mixed = DeviceSignRequest.of(
            pending(
                urns = arrayOf(evmUrn, evmUrn),
                chainKeys = arrayOf("nt:evm:ci:1", "nt:evm:ci:1"),
                digests = arrayOf(ByteArray(32), ByteArray(32) { 1 }),
                profiles = arrayOf("evm-keccak256", "evm-keccak256"),
                screening = arrayOf(screened(kind = 4, findingCode = 3, severity = 2, subject = "0xSpender"), notDerived()),
            ),
        )
        assertTrue(mixed.hasUnreadItem)
        assertFalse(mixed.acknowledgesUnreadItemOnly)
        // A read request with a danger finding: the danger wording, as before.
        assertFalse(DeviceSignRequest.of(pending(screening = arrayOf(screened(kind = 4, findingCode = 3, severity = 2)))).acknowledgesUnreadItemOnly)
    }

    @Test
    fun `a note or a warning never gates acceptance`() {
        // The gate is derived DANGER, not unknown-ness. An unverified contract is the ordinary case with a
        // curated list, and gating on it would put a checkbox on nearly every operation.
        for (severity in 0..1) {
            val r = DeviceSignRequest.of(
                pending(screening = arrayOf(screened(kind = 3, findingCode = 1, severity = severity))),
            )
            assertFalse("severity $severity must not gate Accept", r.requiresAcknowledgement)
        }
    }

    @Test
    fun `a transaction whose screening is short is undisplayable, not silently zipped`() {
        // A TX always carries one entry per item — an item the device could not read is present and says so.
        // A short array is the same class of core-contract violation as a ragged snapshot, and zipping to the
        // shortest would show one item's warnings under another item's digest.
        val r = DeviceSignRequest.of(
            pending(
                urns = arrayOf(evmUrn, evmUrn),
                chainKeys = arrayOf("nt:evm:ci:1", "nt:evm:ci:1"),
                digests = arrayOf(ByteArray(32), ByteArray(32) { 1 }),
                profiles = arrayOf("evm-keccak256", "evm-keccak256"),
                screening = arrayOf(screened(kind = 1)),
            ),
        )
        assertFalse(r.undisplayable == null)
        assertTrue(r.items.isEmpty())
    }

    @Test
    fun `a message carries no screening and is still displayable`() {
        val r = DeviceSignRequest.of(
            pending(kindCode = 2, messageKind = "eip191", messageBody = "hi".toByteArray()),
        )
        assertTrue(r.undisplayable == null)
        assertFalse(r.requiresAcknowledgement)
        assertTrue(r.items.all { it.screening == null })
    }

    // ---- The system rules' verdict and the test-network mark ----

    private fun withVerdict(blocked: Boolean, codes: IntArray, severities: IntArray, subjects: Array<String>) =
        SapSession.PendingSignature(
            1L, 1, "73c5da0a03d2d080", arrayOf(evmUrn), arrayOf("nt:evm:ci:1"), arrayOf(ByteArray(32)),
            arrayOf("evm-keccak256"), "", ByteArray(0), arrayOf(screened(kind = 1)), SapSession.ScreenedTransaction.EMPTY,
            policyBlocked = blocked,
            policyRefusal = if (blocked) "The rule's sentence." else "",
            policyCodes = codes,
            policySeverities = severities,
            policySubjects = subjects,
        )

    @Test
    fun `the filter's block and its sentence reach the request`() {
        val r = DeviceSignRequest.of(
            withVerdict(true, intArrayOf(11), intArrayOf(3), arrayOf("0x0000000000000000000000000000000000000000")),
        )
        assertTrue(r.policyBlocked)
        assertEquals("The rule's sentence.", r.policyRefusal)
        assertEquals(SapSession.ScreenedOperation.Code.SYSTEM_ADDRESS, r.policyFindings.single().code)
        assertEquals(SapSession.ScreenedOperation.Severity.BLOCK, r.policyFindings.single().severity)
    }

    @Test
    fun `a filter finding that must be acknowledged gates the accept like any other`() {
        val r = DeviceSignRequest.of(withVerdict(false, intArrayOf(11), intArrayOf(2), arrayOf("0xSubject")))
        assertFalse(r.policyBlocked)
        assertTrue(r.requiresAcknowledgement)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `ragged filter findings are fatal`() {
        withVerdict(false, intArrayOf(11, 11), intArrayOf(1), arrayOf("a"))
    }

    @Test
    fun `a testnet item is named and marked, a mainnet one is not`() {
        val btcTest = "urn:mhda:nt:bitcoin:ci:bitcoin_testnet:dt:bip84:dp:m/84'/1'/0'/0/0:wi:73c5da0a03d2d080"
        val r = DeviceSignRequest.of(
            pending(
                urns = arrayOf(btcTest),
                chainKeys = arrayOf("nt:bitcoin:ci:bitcoin_testnet"),
                profiles = arrayOf("btc-legacy-bip143"),
            ),
        )
        assertEquals("Bitcoin Testnet4", r.items.single().chainTitle)
        assertTrue(r.items.single().testnet)
        assertFalse(DeviceSignRequest.of(pending()).items.single().testnet)
    }

    // === THE TON WALLET CONTRACT: the request's stated contract and each item's From under it ==================

    private val tonUrn = "urn:mhda:nt:ton:ci:mainnet:dt:slip10:dp:m/44'/607'/0'/0'/0':wi:73c5da0a03d2d080"
    private val tonFromV4 = "UQDxAUFadQXDd3EXGa3TLF_EF66gMc9h3_aZ0j0zXNoIYUCc"

    private fun tonPending(
        walletVersion: String,
        fromAddresses: Array<String>,
        urns: Array<String> = arrayOf(tonUrn),
    ) = pending(
        urns = urns,
        chainKeys = Array(urns.size) { "nt:ton:ci:mainnet" },
        digests = Array(urns.size) { ByteArray(32) },
        profiles = Array(urns.size) { "ton-cell-hash" },
        walletVersion = walletVersion,
        fromAddresses = fromAddresses,
    )

    @Test
    fun `a TON request names its wallet contract and the From that contract signs for`() {
        val r = DeviceSignRequest.of(tonPending("v4r2", arrayOf(tonFromV4)))
        assertTrue(r.undisplayable == null)
        assertEquals("v4r2", r.walletVersion)
        assertEquals("the contract is shown the way the desktop names it", "V4R2", r.contractLabel)
        assertEquals(tonFromV4, r.items.single().fromAddress)
    }

    @Test
    fun `a request that states no contract shows neither a contract nor a From`() {
        val r = DeviceSignRequest.of(pending())
        assertTrue(r.undisplayable == null)
        assertEquals("", r.walletVersion)
        assertEquals("", r.contractLabel)
        assertEquals("", r.items.single().fromAddress)
    }

    @Test
    fun `a From list that does not match the items is undisplayable, not zipped`() {
        // The core derives one From per item whenever a contract is stated, and none otherwise. Any other shape
        // breaks that contract, and a screen built over it could show one account under another's digest.
        for (shape in listOf(
            tonPending("v4r2", emptyArray()),
            tonPending("", arrayOf(tonFromV4)),
            tonPending("v4r2", arrayOf(tonFromV4), urns = arrayOf(tonUrn, tonUrn)),
            tonPending("v4r2", arrayOf(tonFromV4, tonFromV4)),
        )) {
            val r = DeviceSignRequest.of(shape)
            assertFalse(r.undisplayable == null)
            assertEquals(UiMessage.of(R.string.session_undisplayable_ragged), r.undisplayable?.reason)
            assertTrue(r.items.isEmpty())
            assertEquals("a refused request names no contract either", "", r.walletVersion)
        }
    }

    @Test
    fun `a message that states a contract is undisplayable`() {
        val r = DeviceSignRequest.of(
            pending(
                kindCode = 2,
                messageKind = "eip191",
                messageBody = "hi".toByteArray(),
                walletVersion = "v4r2",
                fromAddresses = arrayOf(tonFromV4),
            ),
        )
        assertFalse(r.undisplayable == null)
    }

    @Test
    fun `every contract word reads in the desktop's spelling`() {
        assertEquals("V3R2", DeviceSignRequest.contractLabel("v3r2"))
        assertEquals("V4R2", DeviceSignRequest.contractLabel("v4r2"))
        assertEquals("V5R1", DeviceSignRequest.contractLabel("v5r1"))
        assertEquals("", DeviceSignRequest.contractLabel(""))
    }

    // ── a token permission (EIP-712: Permit, Permit2): a message with one operation ─────────────────────────────

    private val permitText = "Permit\nspender: 0xS0\nvalue: 5\ndeadline: 1797379200 (2026-12-16 00:00 UTC)"

    private fun allowance(
        derivation: Int = 1,
        kind: Int = 4,
        token: String = "0xC0",
        spender: String = "0xS0",
        amount: String = "5",
        unit: Int = 2,
        findingCode: Int = 2,
        severity: Int = 1,
    ) = SapSession.ScreenedOperation(
        derivationCode = derivation, kindCode = kind, counterparty = token, recipient = "", spender = spender,
        amount = amount, amountUnitCode = unit, nativeValue = "0", gasLimit = 0L,
        findingCodes = intArrayOf(findingCode), findingSeverities = intArrayOf(severity), findingSubjects = arrayOf(spender),
    )

    private fun permit(
        body: ByteArray = permitText.toByteArray(),
        screening: Array<SapSession.ScreenedOperation> = arrayOf(allowance()),
    ) = DeviceSignRequest.of(pending(kindCode = 2, messageKind = "eip712", messageBody = body, screening = screening))

    @Test
    fun `a token permission carries its allowance and the device's reading, and no bytes`() {
        val r = permit()
        assertNull(r.undisplayable)
        assertTrue(r.isPermit)
        assertFalse(r.isTransaction)
        assertEquals("0xS0", r.items.single().screening!!.spender)
        assertEquals(permitText, r.messageText)
        assertEquals("the reading is not the signed bytes, so it is not offered as such", "", r.messageHex)
        assertEquals("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f", r.items.single().digestHex)
    }

    @Test
    fun `an unlimited token permission gates Accept as an on-chain approval does`() {
        assertFalse(permit().requiresAcknowledgement)
        assertTrue(permit(screening = arrayOf(allowance(findingCode = 3, severity = 2))).requiresAcknowledgement)
    }

    @Test
    fun `a token permission without exactly one whole allowance is refused`() {
        val broken = listOf(
            emptyArray(),
            arrayOf(allowance(), allowance()),
            arrayOf(notDerived()),
            arrayOf(allowance(derivation = 0)),
            arrayOf(allowance(kind = 3)),
            arrayOf(allowance(unit = 1)),
            arrayOf(allowance(token = "")),
            arrayOf(allowance(spender = "")),
            arrayOf(allowance(amount = "")),
        )
        for ((i, screening) in broken.withIndex()) {
            val r = permit(screening = screening)
            assertEquals("case $i", UiMessage.of(R.string.session_undisplayable_ragged), r.undisplayable?.reason)
            assertTrue("case $i", r.items.isEmpty())
        }
    }

    @Test
    fun `any other message that carries an operation is refused`() {
        for (kind in listOf("eip191", "tron_msg_v2", "sui_msg", "solana_msg", "EIP712", "")) {
            val r = DeviceSignRequest.of(
                pending(kindCode = 2, messageKind = kind, messageBody = "hi".toByteArray(), screening = arrayOf(allowance())),
            )
            assertNotNull(kind, r.undisplayable)
            assertFalse(kind, r.isPermit)
        }
    }

    @Test
    fun `a transaction is no token permission, whatever its message kind says`() {
        assertFalse(DeviceSignRequest.of(pending(messageKind = "eip712", screening = arrayOf(allowance()))).isPermit)
    }

    @Test
    fun `a token permission's reading is shown up to 16 KiB and refused past it`() {
        assertNull(permit(body = ByteArray(16384) { 'a'.code.toByte() }).undisplayable)
        val over = permit(body = ByteArray(16385) { 'a'.code.toByte() })
        assertEquals(UiMessage.counted(R.plurals.session_undisplayable_oversized, 16385), over.undisplayable?.reason)
        assertNull(over.messageText)
    }

    @Test
    fun `a token permission with no reading, or one that is not UTF-8, is refused`() {
        for (body in listOf(ByteArray(0), byteArrayOf('a'.code.toByte(), 0xFF.toByte()))) {
            assertEquals(UiMessage.of(R.string.session_undisplayable_ragged), permit(body = body).undisplayable?.reason)
        }
    }

    @Test
    fun `a name that draws nothing stays in the reading, for the screen to write out`() {
        // The screen shows it through RequestText, so refusing it or falling to hex would only hide the other members.
        val text = "name: \"USD\u200BC\""
        val r = permit(body = text.toByteArray())
        assertNull(r.undisplayable)
        assertEquals(text, r.messageText)
    }
}
