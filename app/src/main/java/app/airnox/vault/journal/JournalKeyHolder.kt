package app.airnox.vault.journal

import app.airnox.vault.crypto.SeedKeystore

/** What opening the sealed journal key said. The first five are the SWKS outcomes, in the native codes' order. */
enum class JournalKeyOpen {
    OPENED, WRONG_PASSWORD, OUT_OF_MEMORY, COST_OUT_OF_BOUNDS, MALFORMED,

    /** It opened, but holds something other than a journal key (a seed, the SAP identity). */
    NOT_A_JOURNAL_KEY,

    /** It opened, but a close came after [JournalKey.generation] was read: nothing is held. */
    OVERTAKEN,
    ;

    companion object {
        fun of(code: Int): JournalKeyOpen = entries.getOrNull(code) ?: MALFORMED
    }
}

/** The journal key, JK, held outside the JVM while the app is unlocked, and the seal under it. [create] returns
 * the frame to persist and keeps the key staged until [commit], so a key.bin that was never written never seals an
 * entry. */
interface JournalKey : JournalCipher {
    val held: Boolean
    fun generation(): Long
    fun create(password: CharArray, cost: SeedKeystore.KdfCost): ByteArray
    fun commit(generation: Long): Boolean
    fun open(password: CharArray, frame: ByteArray, generation: Long): JournalKeyOpen
    fun reseal(password: CharArray, cost: SeedKeystore.KdfCost): ByteArray
    fun close()
}

/** The device's [JournalKey], in libairnox_vault.so: JK is generated, sealed (SWKS-M, Argon2id then AES-256-GCM,
 * its own payload mode) and opened natively and never crosses into the JVM; segments are XChaCha20-Poly1305 under
 * it. */
object JournalKeyHolder : JournalKey {
    init {
        System.loadLibrary("airnox_vault")
    }

    override val held: Boolean get() = nativeHeld()

    override fun generation(): Long = nativeGeneration()

    override fun create(password: CharArray, cost: SeedKeystore.KdfCost): ByteArray =
        nativeCreate(password, cost.opsLimit, cost.memLimit)

    override fun commit(generation: Long): Boolean = nativeCommit(generation)

    override fun open(password: CharArray, frame: ByteArray, generation: Long): JournalKeyOpen =
        JournalKeyOpen.of(nativeOpen(password, frame, generation))

    override fun reseal(password: CharArray, cost: SeedKeystore.KdfCost): ByteArray =
        nativeReseal(password, cost.opsLimit, cost.memLimit)

    override fun seal(aad: ByteArray, plaintext: ByteArray): ByteArray = nativeSeal(aad, plaintext)

    override fun open(aad: ByteArray, sealed: ByteArray): ByteArray = nativeOpenSealed(aad, sealed)

    override fun close() = nativeClose()

    private external fun nativeHeld(): Boolean
    private external fun nativeGeneration(): Long
    private external fun nativeCreate(password: CharArray, opsLimit: Long, memLimit: Long): ByteArray
    private external fun nativeCommit(generation: Long): Boolean
    private external fun nativeOpen(password: CharArray, frame: ByteArray, generation: Long): Int
    private external fun nativeReseal(password: CharArray, opsLimit: Long, memLimit: Long): ByteArray
    private external fun nativeSeal(aad: ByteArray, plaintext: ByteArray): ByteArray
    private external fun nativeOpenSealed(aad: ByteArray, sealed: ByteArray): ByteArray
    private external fun nativeClose()
}
