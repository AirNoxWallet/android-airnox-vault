package app.airnox.vault.ui.lock

import app.airnox.vault.crypto.SeedKeystore

/** Result of an unlock attempt, so the screen can tell a wrong password from everything that is not one. */
enum class UnlockOutcome {
    /** Password correct, vault opened. */
    OPENED,

    /** The password did not open the vault - retryable, and counted by the attempt throttle. */
    WRONG_PASSWORD,

    /** The outer hardware envelope could not be opened (no sealed seed, an empty, damaged or newer envelope, one the
     * key does not open, a keystore or attempt-ledger refusal). The password is irrelevant here. */
    VAULT_UNAVAILABLE,

    /** The user cancelled the biometric / device-credential prompt - simply retryable. */
    AUTH_CANCELLED,

    /** Authentication could not run (e.g. biometric lockout, or no biometric enrolled on a device that
     * requires one) - the password is irrelevant; the user must resolve device authentication first. */
    AUTH_ERROR,

    /** Argon2id could not get its memory: the password was not checked, and a retry may work. */
    OUT_OF_MEMORY,

    /** The sealed seed cannot be opened by this app (a cost out of bounds, malformed, another wallet's). */
    VAULT_DAMAGED,

    /** Too many wrong passwords: the next attempt must wait; nothing was tried. */
    THROTTLED,

    /** The sealed seed is under an earlier key's envelope format, which this app does not open: nothing was tried,
     * and its wallets are re-created from their own recovery phrases. */
    VAULT_OLD_FORMAT,

    /** The hardware key that wraps every sealed seed is gone for good (missing, or invalidated as when the screen lock
     * is removed): nothing was tried, no retry helps, and the wallets are re-created from their recovery phrases. */
    VAULT_KEY_LOST,
}

/** What the screen says for what opening the seed frame said. */
fun unlockOutcomeOf(result: SeedKeystore.UnsealResult): UnlockOutcome = when (result) {
    SeedKeystore.UnsealResult.OPENED -> UnlockOutcome.OPENED
    SeedKeystore.UnsealResult.WRONG_PASSWORD -> UnlockOutcome.WRONG_PASSWORD
    SeedKeystore.UnsealResult.OUT_OF_MEMORY -> UnlockOutcome.OUT_OF_MEMORY
    SeedKeystore.UnsealResult.OVERTAKEN -> UnlockOutcome.AUTH_CANCELLED // a relock won: the screen just stays
    SeedKeystore.UnsealResult.COST_OUT_OF_BOUNDS,
    SeedKeystore.UnsealResult.MALFORMED,
    SeedKeystore.UnsealResult.WRONG_WALLET,
    -> UnlockOutcome.VAULT_DAMAGED
}
