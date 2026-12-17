package app.airnox.vault.crypto

/** The at-rest seal of the unlock attempt ledger, and its anti-rollback: every write replaces the key, so an older
 * copy of the ledger cannot be opened. A key with no ledger beside it shows that the ledger was deleted. */
object UnlockAttemptsEnvelope :
    HardwareKekEnvelope(
        alias = "airnox.unlock.attempts.kek",
        label = "unlock-attempts",
        sealedOnDisk = null,
        preferStrongBox = false,
    ),
    RotatingSeal {
    override fun hasSealed(): Boolean = hasKey()

    override fun rotate() = deleteKey()
}

/** A seal whose key is replaced on each write, so only the latest sealed bytes open. */
interface RotatingSeal : HardwareEnvelope {
    /** Whether anything was ever sealed (the key exists). */
    fun hasSealed(): Boolean

    /** Drop the key; the next [wrap] makes a new one. */
    fun rotate()
}
