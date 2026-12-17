package app.airnox.vault.ui.session

import app.airnox.vault.R
import app.airnox.vault.text.ProtocolText
import app.airnox.vault.text.UiMessage
import app.airnox.vault.transport.SapSession.ScreenedOperation
import app.airnox.vault.transport.SapSession.ScreenedOperation.Code
import app.airnox.vault.transport.SapSession.ScreenedOperation.Finding
import app.airnox.vault.transport.SapSession.ScreenedOperation.OperationKind
import app.airnox.vault.transport.SapSession.ScreenedOperation.Severity
import app.airnox.vault.ui.components.NoticeTone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** WHAT A DERIVED FACT MEANS IS A PER-FAMILY QUESTION, and these are the pure functions that answer it. */
class SigningFindingsFamilyTest {

    private fun finding(code: Code, subject: String = "") = Finding(code, Severity.NOTE, subject)

    // ── the subject in its sentence ─────────────────────────────────────────────────────────────

    @Test
    fun `a finding's subject is a protocol value, so it is placed isolated`() {
        val evm = "0x" + "5a".repeat(20)
        assertEquals(
            UiMessage.Words(R.string.signing_finding_unverified_contract, listOf(ProtocolText.of(evm))),
            finding(Code.UNVERIFIED_CONTRACT, evm).message("nt:evm:ci:1"),
        )
    }

    @Test
    fun `an allowance finding on a revocation says the allowance goes to zero, never that a right is given`() {
        val spender = "0x" + "5a".repeat(20)
        val allowance = finding(Code.ALLOWANCE, spender)
        assertEquals(R.string.signing_finding_allowance_revoked, allowance.textId("nt:solana:ci:mainnet", zero = ZeroAllowance.REVOKES))
        assertEquals(
            UiMessage.Words(R.string.signing_finding_allowance_revoked, listOf(ProtocolText.of(spender))),
            allowance.message("nt:solana:ci:mainnet", zero = ZeroAllowance.REVOKES),
        )
        assertEquals(R.string.signing_finding_allowance, allowance.textId("nt:evm:ci:1", zero = ZeroAllowance.NONE))
        assertEquals(R.string.signing_finding_allowance, allowance.textId("nt:evm:ci:1"))
        // Only the allowance's own sentence turns: an unbounded one keeps its warning.
        for (zero in ZeroAllowance.entries) {
            assertEquals(
                "$zero",
                R.string.signing_finding_unlimited_allowance,
                finding(Code.UNLIMITED_ALLOWANCE, spender).textId("nt:evm:ci:1", zero = zero),
            )
        }
    }

    @Test
    fun `an allowance finding on a zero the device cannot read as a revocation says only that`() {
        val spender = "0x" + "5a".repeat(20)
        val allowance = finding(Code.ALLOWANCE, spender)
        assertEquals(R.string.signing_finding_allowance_zero, allowance.textId("nt:evm:ci:1", zero = ZeroAllowance.UNSURE))
        assertEquals(
            UiMessage.Words(R.string.signing_finding_allowance_zero, listOf(ProtocolText.of(spender))),
            allowance.message("nt:tron:ci:mainnet", zero = ZeroAllowance.UNSURE),
        )
    }

    @Test
    fun `a zero allowance turns only its own spender's allowance finding, never a grant another call carries`() {
        val revoke = zero(OperationKind.ALLOWANCE)
        val sol = "nt:solana:ci:mainnet"
        val evm = "nt:evm:ci:1"
        assertEquals(ZeroAllowance.REVOKES, revoke.zeroAllowanceOf(finding(Code.ALLOWANCE, "s"), sol))
        assertEquals(ZeroAllowance.UNSURE, revoke.zeroAllowanceOf(finding(Code.ALLOWANCE, "s"), evm))
        for (chain in listOf(sol, evm)) {
            assertEquals(chain, ZeroAllowance.NONE, revoke.zeroAllowanceOf(finding(Code.ALLOWANCE, "other"), chain))
            assertEquals(chain, ZeroAllowance.NONE, revoke.zeroAllowanceOf(finding(Code.UNLIMITED_ALLOWANCE, "s"), chain))
            assertEquals(chain, ZeroAllowance.NONE, zero(OperationKind.SWAP).zeroAllowanceOf(finding(Code.ALLOWANCE, "s"), chain))
        }
    }

    // An item of [kind] stating a token amount of zero and moving no coin, whose spender is "s".
    private fun zero(kind: OperationKind) = ScreenedOperation(
        derivationCode = 1, kindCode = kind.ordinal, counterparty = "c", recipient = "r", spender = "s",
        amount = "0", amountUnitCode = ScreenedOperation.AmountUnit.TOKEN.ordinal, nativeValue = "0", gasLimit = 0L,
        findingCodes = IntArray(0), findingSeverities = IntArray(0), findingSubjects = emptyArray(),
    )

    @Test
    fun `a subject the request supplied is escaped before it is placed`() {
        // TRON names an unmodelled contract by the frame's own Any.type_url, verbatim off the wire.
        val typeUrl = "type.googleapis.com/protocol.\u202EtcartnoC"
        assertEquals(
            UiMessage.Words(
                R.string.signing_finding_unrecognised_call,
                listOf(ProtocolText.of("type.googleapis.com/protocol.\u2039U+202E\u203AtcartnoC")),
            ),
            finding(Code.UNRECOGNISED_CALL, typeUrl).message("nt:tron:ci:mainnet"),
        )
        assertEquals(
            UiMessage.Counted(R.plurals.signing_finding_multiple_transfers, 0, listOf("\u2039U+200B\u203A")),
            finding(Code.MULTIPLE_TRANSFERS, "\u200B").message("nt:evm:ci:1"),
        )
    }

    @Test
    fun `the transfer count is prose, so its noun agrees and a non-number still reads`() {
        assertEquals(
            UiMessage.Counted(R.plurals.signing_finding_multiple_transfers, 3, listOf("3")),
            finding(Code.MULTIPLE_TRANSFERS, "3").message("nt:evm:ci:1"),
        )
        assertEquals(
            UiMessage.Counted(R.plurals.signing_finding_multiple_transfers, 0, listOf("x")),
            finding(Code.MULTIPLE_TRANSFERS, "x").message("nt:evm:ci:1"),
        )
    }

    // ── the native scale ────────────────────────────────────────────────────────────────────────

    @Test
    fun `each family scales its native amount by its own decimals, in its own unit`() {
        // Sui and Solana agreeing on 9 is a coincidence of two chains' choices, not a rule, which is why
        // each is asserted separately: changing one must not be able to change the other. TRX is 6, which
        // no other family here shares — so that one cannot pass by borrowing a neighbour's.
        assertEquals(NativeUnit(18, R.string.signing_amount_wei), nativeUnitOf("nt:evm:ci:1"))
        assertEquals(NativeUnit(9, R.string.signing_amount_lamports), nativeUnitOf("nt:solana:ci:mainnet"))
        assertEquals(NativeUnit(9, R.string.signing_amount_mist), nativeUnitOf("nt:sui:ci:mainnet"))
        assertEquals(NativeUnit(6, R.string.signing_amount_sun), nativeUnitOf("nt:tron:ci:mainnet"))
        // TON is 9 like Solana and Sui — again a coincidence — and the UNIT still has to be its own:
        // "1 lamport" on a TON screen is a sentence about the wrong chain.
        assertEquals(NativeUnit(9, R.string.signing_amount_nanotons), nativeUnitOf("nt:ton:ci:mainnet"))

        // No two families may share a template, or one of them is reading the other's unit word.
        val templates = listOf("nt:evm:ci:1", "nt:solana:ci:mainnet", "nt:sui:ci:mainnet", "nt:tron:ci:mainnet", "nt:ton:ci:mainnet")
            .map { nativeUnitOf(it)!!.template }
        assertEquals("each family's unit word is its own", templates.size, templates.toSet().size)
    }

    @Test
    fun `a family with no scale of its own shows the raw figure rather than borrowing one`() {
        // Inheriting another family's decimals would be wrong by orders of magnitude on the one screen
        // where the number is the whole point. A family this build has no scale for gets none.
        assertNull(nativeUnitOf("nt:bitcoin:ci:mainnet"))
    }

    @Test
    fun `the scale itself is exact at every decimal this build uses`() {
        // The same figure — 1e9 of whatever the chain's smallest unit is — under the four scales above.
        assertEquals("0.000000001", scaled("1000000000", 18))
        assertEquals("1", scaled("1000000000", 9))
        assertEquals("1000", scaled("1000000000", 6))
        assertEquals("10", scaled("10000000", 6))
        assertEquals("0.25", scaled("250000", 6))
        // Bitcoin's own, used by the transaction summary rather than by an item.
        assertEquals("10", scaled("1000000000", 8))
    }

    @Test
    fun `a malformed figure is shown verbatim rather than mangled into a plausible one`() {
        // A number that LOOKS right is the failure mode to avoid here.
        assertEquals("not a number", scaled("not a number", 18))
        assertEquals("", scaled("", 9))
    }

    // ── what the operation is called ────────────────────────────────────────────────────────────

    @Test
    fun `sui calls a transfer of an unnamed object an asset transfer`() {
        // On Sui every asset is an object and an object's Move type is on-chain state, so what the core
        // reports as TOKEN_TRANSFER may be a coin, an NFT, or anything else. "Token transfer" would name
        // an asset class the bytes do not name.
        assertEquals(
            R.string.signing_op_asset_transfer,
            OperationKind.TOKEN_TRANSFER.label("nt:sui:ci:mainnet"),
        )
        for (chain in listOf(
            "nt:evm:ci:1",
            "nt:solana:ci:mainnet",
            // TRC-20 is a token standard in the ordinary sense, so the ordinary word is the right one...
            "nt:tron:ci:mainnet",
            // ...and so is a jetton: what moves on TON really is a token, unlike Sui's untyped object.
            "nt:ton:ci:mainnet",
        )) {
            assertEquals(
                R.string.signing_op_token_transfer,
                OperationKind.TOKEN_TRANSFER.label(chain),
            )
        }
        // Everything else is family-independent and must stay so.
        for (chain in listOf("nt:evm:ci:1", "nt:sui:ci:mainnet")) {
            assertEquals(R.string.signing_op_native_transfer, OperationKind.NATIVE_TRANSFER.label(chain))
        }
    }

    // ── THE REASON, which is the one that must not be shared ────────────────────────────────────

    @Test
    fun `the reason a token cannot be named is the family's own reason`() {
        val sui = finding(Code.UNNAMED_TOKEN).textId("nt:sui:ci:mainnet")
        val sol = finding(Code.UNNAMED_TOKEN).textId("nt:solana:ci:mainnet")
        val ton = finding(Code.UNNAMED_TOKEN).textId("nt:ton:ci:mainnet")

        // Three families, three causes, three sentences. Sui's is an object whose Move TYPE is on-chain
        // state; Solana's is a token ACCOUNT whose mint is; TON's is a JETTON WALLET — your own contract
        // for that token. Borrowing one for another teaches the user a rule that does not hold.
        assertNotEquals(sui, sol)
        assertNotEquals(sui, ton)
        assertNotEquals(sol, ton)
        // EVM has no third answer of its own and takes the general one, which is Solana's.
        assertEquals(sol, finding(Code.UNNAMED_TOKEN).textId("nt:evm:ci:1"))
    }

    @Test
    fun `the reason an account cannot be resolved is the family's own reason`() {
        // On Sui the address argument names an EARLIER STEP'S OUTPUT — there is no lookup table involved,
        // and saying there is would teach the user a rule that does not hold on this chain.
        assertNotEquals(
            finding(Code.UNRESOLVED_ACCOUNT, "1").textId("nt:sui:ci:mainnet"),
            finding(Code.UNRESOLVED_ACCOUNT, "1").textId("nt:solana:ci:mainnet"),
        )
    }

    @Test
    fun `the green list's subject is named for what it actually is`() {
        // For Sui the curated dictionary is keyed by Move COIN TYPE, not by an address. Calling that "the
        // contract" would send the user looking for something with that shape, and there is none.
        for (code in listOf(Code.UNVERIFIED_CONTRACT, Code.KNOWN_GOOD_CONTRACT)) {
            assertNotEquals(
                finding(code).textId("nt:sui:ci:mainnet"),
                finding(code).textId("nt:evm:ci:1"),
            )
            // EVM, Solana and TRON keep the word that is right for them. TRON's dictionary is keyed by the
            // base58check contract address, so "contract" is right there too.
            for (chain in listOf("nt:solana:ci:mainnet", "nt:tron:ci:mainnet")) {
                assertEquals(finding(code).textId("nt:evm:ci:1"), finding(code).textId(chain))
            }
        }
    }

    @Test
    fun `every finding code has a sentence on every family this build decodes`() {
        // A `when` that grew a family-specific branch must still be total. A code with no sentence would
        // throw on the confirm screen, which is the worst place for an exception.
        for (chain in listOf(
            "nt:evm:ci:1", "nt:solana:ci:mainnet", "nt:sui:ci:mainnet", "nt:tron:ci:mainnet",
            "nt:ton:ci:mainnet", "nt:btc:ci:mainnet",
        )) {
            for (code in Code.entries) {
                assertTrue("$code on $chain must name a sentence", finding(code, "x").textId(chain) != 0)
            }
        }
    }

    // ---- Which row carries the address picture ----

    private fun op(kind: OperationKind) = ScreenedOperation(
        derivationCode = 1, kindCode = kind.ordinal, counterparty = "c", recipient = "r", spender = "s",
        amount = "1", amountUnitCode = 0, nativeValue = "0", gasLimit = 0L,
        findingCodes = IntArray(0), findingSeverities = IntArray(0), findingSubjects = emptyArray(),
    )

    @Test
    fun `a native send pictures its payee and a token send its beneficiary, on every family`() {
        for (chain in listOf("nt:evm:ci:1", "nt:solana:ci:mainnet", "nt:sui:ci:mainnet", "nt:tron:ci:mainnet", "nt:ton:ci:mainnet")) {
            assertEquals(chain, PicturedParty.COUNTERPARTY, picturedParty(op(OperationKind.NATIVE_TRANSFER), chain))
        }
        // Sui's asset transfer and TON's jetton transfer name an ADDRESS as their recipient, like EVM and TRON.
        for (chain in listOf("nt:evm:ci:1", "nt:sui:ci:mainnet", "nt:tron:ci:mainnet", "nt:ton:ci:mainnet")) {
            assertEquals(chain, PicturedParty.RECIPIENT, picturedParty(op(OperationKind.TOKEN_TRANSFER), chain))
        }
    }

    @Test
    fun `a solana token transfer pictures nothing, because its recipient is a token account`() {
        // The wallet is not in the message, so no picture drawn from the token account could match the desktop's
        // picture of the recipient the user chose.
        assertNull(picturedParty(op(OperationKind.TOKEN_TRANSFER), "nt:solana:ci:mainnet"))
        assertNull(picturedParty(op(OperationKind.TOKEN_TRANSFER), "nt:solana:ci:devnet"))
    }

    @Test
    fun `nothing without a recipient the desktop shows gets a picture`() {
        for (kind in listOf(
            OperationKind.ALLOWANCE, OperationKind.SWAP, OperationKind.CONTRACT_CREATION, OperationKind.UNKNOWN,
        )) {
            for (chain in listOf("nt:evm:ci:1", "nt:solana:ci:mainnet", "nt:sui:ci:mainnet", "nt:tron:ci:mainnet", "nt:ton:ci:mainnet")) {
                assertNull("$kind on $chain", picturedParty(op(kind), chain))
            }
        }
        // A message pays the same payee a plain send does, so it is pictured like one.
        assertEquals(
            "every kind is decided here",
            setOf(OperationKind.NATIVE_TRANSFER, OperationKind.TOKEN_TRANSFER, OperationKind.MESSAGE),
            OperationKind.entries.filter { picturedParty(op(it), "nt:evm:ci:1") != null }.toSet(),
        )
    }

    // ---- The message's payee and the codes' order ----

    @Test
    fun `a message pictures its payee like a plain send`() {
        // A text sent to the account the user chose on the desktop, whose picture it can match.
        assertEquals(PicturedParty.COUNTERPARTY, picturedParty(op(OperationKind.MESSAGE), "nt:evm:ci:1"))
    }

    @Test
    fun `the filter's finding and a message's note have sentences of their own`() {
        val system = ScreenedOperation.Finding(ScreenedOperation.Code.SYSTEM_ADDRESS, ScreenedOperation.Severity.WARNING, "0x0")
        val note = ScreenedOperation.Finding(ScreenedOperation.Code.TEXT_MAY_CALL, ScreenedOperation.Severity.NOTE, "")
        assertEquals(R.string.signing_finding_system_address, system.textId("nt:evm:ci:1"))
        assertEquals(R.string.signing_finding_text_may_call, note.textId("nt:evm:ci:1"))
        assertEquals(R.string.signing_op_message, OperationKind.MESSAGE.label("nt:evm:ci:1"))
    }

    @Test
    fun `the drains each say the subject, and have their own sentence for an empty one`() {
        // An empty subject is a lookup-table slot for the nonce account and the close's destination, and nobody
        // for a handover — a hole in a sentence that names an account would read as a missing word.
        val sol = "nt:solana:ci:mainnet"
        val k = "8C3X7BTyfm6Vde74kxDJmRL47XGW2tsiXQF3kGvYdi11"
        assertEquals(R.string.signing_finding_signature_never_expires, finding(Code.SIGNATURE_NEVER_EXPIRES, k).textId(sol))
        assertEquals(R.string.signing_finding_signature_never_expires_unresolved, finding(Code.SIGNATURE_NEVER_EXPIRES).textId(sol))
        assertEquals(R.string.signing_finding_control_handed_over, finding(Code.CONTROL_HANDED_OVER, k).textId(sol))
        assertEquals(R.string.signing_finding_control_handed_over_none, finding(Code.CONTROL_HANDED_OVER).textId(sol))
        assertEquals(R.string.signing_finding_account_closed_to_other, finding(Code.ACCOUNT_CLOSED_TO_OTHER, k).textId(sol))
        assertEquals(R.string.signing_finding_account_closed_to_other_unresolved, finding(Code.ACCOUNT_CLOSED_TO_OTHER).textId(sol))
    }

    @Test
    fun `an added allowance has its own sentence beside the grant's, on every family`() {
        for (chain in listOf("nt:evm:ci:1", "nt:tron:ci:mainnet")) {
            assertEquals(chain, R.string.signing_finding_allowance_additive, finding(Code.ALLOWANCE_ADDITIVE, "s").textId(chain))
            assertEquals(chain, R.string.signing_finding_allowance, finding(Code.ALLOWANCE, "s").textId(chain))
        }
    }

    @Test
    fun `the core's finding ordinals are the Kotlin's, by name`() {
        // The codes are mapped by ordinal, so a reordered entry has to fail here rather than relabel a finding on the
        // screen.
        val expected = listOf(
            "KNOWN_GOOD_CONTRACT", "UNVERIFIED_CONTRACT", "ALLOWANCE", "UNLIMITED_ALLOWANCE",
            "IMPLAUSIBLE_GAS_FOR_TRANSFER", "UNRECOGNISED_CALL", "UNNAMED_TOKEN", "UNRESOLVED_ACCOUNT",
            "MULTIPLE_TRANSFERS", "TRANSACTION_NOT_SUPPLIED", "TRANSACTION_NOT_BOUND", "SYSTEM_ADDRESS",
            "TEXT_MAY_CALL", "SIGNATURE_NEVER_EXPIRES", "CONTROL_HANDED_OVER", "ACCOUNT_CLOSED_TO_OTHER",
            "ALLOWANCE_ADDITIVE",
        )
        assertEquals(expected, Code.entries.map { it.name })
    }

    @Test
    fun `a block reads as danger`() {
        assertEquals(NoticeTone.Danger, ScreenedOperation.Severity.BLOCK.tone())
    }
}

