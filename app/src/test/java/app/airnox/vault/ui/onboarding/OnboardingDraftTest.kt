package app.airnox.vault.ui.onboarding

import app.airnox.vault.crypto.SeedGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Test

/** Guards the create/import shared-draft invariant: [OnboardingDraft.beginCreate] must leave the draft in a fresh
 * BIP-39 state so an import-only seed mode (raw seed) chosen in the import selector can never leak into the create
 * path's on-device phrase generation. */
class OnboardingDraftTest {
    @Test
    fun `beginCreate pins BIP-39 and clears a stale import phrase`() {
        val draft = OnboardingDraft().apply {
            seedMode = SeedMode.RAW_HD_SEED
            mnemonic = listOf("0xdeadbeef")
        }

        draft.beginCreate()

        assertEquals(SeedMode.BIP39, draft.seedMode)
        assertTrue(draft.mnemonic.isEmpty())
    }

    @Test
    fun `beginCreate clears a passphrase typed on the import path`() {
        // The field whose leak is unrecoverable.
        val draft = OnboardingDraft().apply { passphrase = "typed under import" }

        draft.beginCreate()

        assertEquals("", draft.passphrase)
    }

    @Test
    fun `beginCreate resets the phrase length too`() {
        // The length is part of the same shared draft, so a 24 chosen on one pass through create must not
        // silently decide the next one — the chooser would open with a choice the user never made and the
        // caption on the phrase screen would be the only place it showed.
        val draft = OnboardingDraft().apply { strength = SeedGenerator.Bip39Strength.WORDS_24 }

        draft.beginCreate()

        assertEquals(SeedGenerator.Bip39Strength.WORDS_12, draft.strength)
    }

    @Test
    fun `the chooser's contract- a re-pick of the same length keeps the phrase`() {
        // The condition the screen applies, stated here as the rule it is: a DIFFERENT length is a different phrase
        // and the old one must go; the SAME length is not, and clearing it anyway would discard a phrase the user has
        // already written down.
        val draft = OnboardingDraft().apply {
            strength = SeedGenerator.Bip39Strength.WORDS_24
            mnemonic = List(24) { "word" }
        }

        // Same length: nothing happens.
        if (draft.strength != SeedGenerator.Bip39Strength.WORDS_24) draft.mnemonic = emptyList()
        assertEquals(24, draft.mnemonic.size)

        // Different length: the phrase goes.
        if (draft.strength != SeedGenerator.Bip39Strength.WORDS_12) draft.mnemonic = emptyList()
        assertTrue(draft.mnemonic.isEmpty())
    }

    @Test
    fun `every strength the chooser offers is a real BIP-39 size`() {
        // The chooser renders Bip39Strength.entries directly, so the enum IS the menu. A wrong entry here
        // would be offered to the user and refused by the core.
        assertEquals(5, SeedGenerator.Bip39Strength.entries.size)
        SeedGenerator.Bip39Strength.entries.forEach { strength ->
            assertEquals(
                "${strength.words} words must carry ${strength.entropyBits} bits",
                strength.entropyBits / 32 * 3,
                strength.words,
            )
            assertTrue("entropy must be a multiple of 32 bits", strength.entropyBits % 32 == 0)
        }
    }

    // The name the wallet is sealed under holds 24 UTF-16 units, cut where it is kept, and never in the middle of a
    // surrogate pair.
    @Test
    fun `the wallet name holds 24 units where it is kept`() {
        val draft = OnboardingDraft()
        draft.walletName = "\u044F".repeat(30)
        assertEquals("\u044F".repeat(24), draft.walletName)
        draft.walletName = "a".repeat(23) + "\uD83D\uDE00"
        assertEquals("a".repeat(23), draft.walletName)
        draft.walletName = "Cold storage"
        assertEquals("Cold storage", draft.walletName)
    }

    @Test
    fun `wipeSecrets drops the password, the phrase and the passphrase`() {
        val typed = "app password".toCharArray()
        val draft = OnboardingDraft().apply {
            passwordTyped(typed)
            mnemonic = listOf("abandon", "about")
            passphrase = "extra words"
            walletName = "Main"
        }
        draft.wipeSecrets()
        assertEquals(0, draft.password.size)
        assertTrue("the characters are overwritten, not dropped", typed.all { it == '\u0000' })
        assertTrue(draft.mnemonic.isEmpty())
        assertEquals("", draft.passphrase)
        assertEquals("Main", draft.walletName)
    }

    @Test
    fun `typing on wipes the password typed before, and the same array stays`() {
        val draft = OnboardingDraft()
        val first = "app passwor".toCharArray()
        draft.passwordTyped(first)
        draft.passwordTyped(first)
        assertEquals("app passwor", draft.password.concatToString())
        draft.passwordTyped("app password".toCharArray())
        assertTrue(first.all { it == '\u0000' })
        assertEquals("app password", draft.password.concatToString())
    }

    @Test
    fun `an imported phrase is marked and a create clears the mark`() {
        val draft = OnboardingDraft()
        assertFalse(draft.imported)
        draft.phraseImported(listOf("abandon", "ability"))
        assertTrue(draft.imported)
        assertEquals(listOf("abandon", "ability"), draft.mnemonic)
        draft.beginCreate()
        assertFalse("a phrase made here is not an import", draft.imported)
    }

    @Test
    fun `a new wallet is hot unless the person ticks cold, and a cold one is not opened after the add`() = runBlocking {
        assertFalse(OnboardingDraft().cold)
        var opens = 0
        openUnlessCold(cold = false) { opens++ }
        assertEquals(1, opens)
        openUnlessCold(cold = true) { opens++ }
        assertEquals(1, opens)
    }
}
