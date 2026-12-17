package app.airnox.vault.crypto

/** The Argon2id cost this device seals a new secret under, chosen once per process: 64 MiB of memory, and as many
 * passes as fill about [TARGET_MS], never below the floor. */
object KdfCalibration {
    const val TARGET_MS = 1_000L

    /** The most passes a new seal asks: the core keystore refuses a seal past 8, while it opens up to 16. */
    const val SEAL_MAX_PASSES = 8L
    private const val PROBE_OPS = 2L

    @Volatile private var chosen: SeedKeystore.KdfCost? = null

    /** The calibrated cost, probed on the first call of the process. */
    fun forThisDevice(): SeedKeystore.KdfCost = chosen ?: synchronized(this) {
        chosen ?: choose(SeedKeystore.costBounds()) { SeedKeystore.probeMillis(it) }.also { chosen = it }
    }

    /** The rule, pure. [timeOf] times one derivation at a cost and returns null when it could not get the memory. */
    fun choose(bounds: SeedKeystore.CostBounds, timeOf: (SeedKeystore.KdfCost) -> Long?): SeedKeystore.KdfCost {
        val memory = bounds.sealCeiling.memLimit
        val ms = timeOf(SeedKeystore.KdfCost(PROBE_OPS, memory)) ?: return bounds.floor
        val perPass = (ms / PROBE_OPS).coerceAtLeast(1L)
        val ceiling = minOf(bounds.sealCeiling.opsLimit, SEAL_MAX_PASSES).coerceAtLeast(bounds.floor.opsLimit)
        val ops = (TARGET_MS / perPass).coerceIn(bounds.floor.opsLimit, ceiling)
        return SeedKeystore.KdfCost(ops, memory)
    }
}
