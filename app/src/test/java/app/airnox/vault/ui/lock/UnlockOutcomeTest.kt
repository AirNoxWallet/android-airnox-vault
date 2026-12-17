package app.airnox.vault.ui.lock

import app.airnox.vault.crypto.SeedKeystore.UnsealResult
import org.junit.Assert.assertEquals
import org.junit.Test

/** Only a tag mismatch reads as a wrong password; the native codes map one to one. */
class UnlockOutcomeTest {
    @Test fun eachResultHasItsOutcome() {
        assertEquals(UnlockOutcome.OPENED, unlockOutcomeOf(UnsealResult.OPENED))
        assertEquals(UnlockOutcome.WRONG_PASSWORD, unlockOutcomeOf(UnsealResult.WRONG_PASSWORD))
        assertEquals(UnlockOutcome.OUT_OF_MEMORY, unlockOutcomeOf(UnsealResult.OUT_OF_MEMORY))
        assertEquals(UnlockOutcome.VAULT_DAMAGED, unlockOutcomeOf(UnsealResult.COST_OUT_OF_BOUNDS))
        assertEquals(UnlockOutcome.VAULT_DAMAGED, unlockOutcomeOf(UnsealResult.MALFORMED))
        assertEquals(UnlockOutcome.VAULT_DAMAGED, unlockOutcomeOf(UnsealResult.WRONG_WALLET))
        assertEquals(UnlockOutcome.AUTH_CANCELLED, unlockOutcomeOf(UnsealResult.OVERTAKEN))
    }

    @Test fun theNativeCodesAreTheGuardsOrder() {
        // The native codes: OPENED 0, WRONG_PASSWORD 1, OUT_OF_MEMORY 2, COST_OUT_OF_BOUNDS 3, MALFORMED 4,
        // WRONG_WALLET 5.
        assertEquals(
            listOf(
                UnsealResult.OPENED, UnsealResult.WRONG_PASSWORD, UnsealResult.OUT_OF_MEMORY,
                UnsealResult.COST_OUT_OF_BOUNDS, UnsealResult.MALFORMED, UnsealResult.WRONG_WALLET,
            ),
            (0..5).map { UnsealResult.of(it) },
        )
    }

    @Test fun aCodeNoGuardSendsIsMalformedNeverOvertaken() {
        assertEquals(UnsealResult.MALFORMED, UnsealResult.of(6))
        assertEquals(UnsealResult.MALFORMED, UnsealResult.of(-1))
    }
}
