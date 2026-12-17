package app.airnox.vault.crypto

/** Kotlin binding to the device's long-term X25519 identity, generated at first run and never derived from a
 * wallet seed. The private key never crosses this boundary; only its encrypted frame and the public half do. */
object SapStaticKeystore {
    init {
        System.loadLibrary("airnox_vault")
    }

    /** A freshly-minted SAP static identity: the [sealedFrame] to persist (the private, SWKS-M-encrypted) and the
     * [publicKey] (32 bytes) to store/display. */
    class Identity(val sealedFrame: ByteArray, val publicKey: ByteArray)

    /** Generate a fresh SAP static identity and seal its private under [password]. The private is generated,
     * sealed, and zeroized entirely in native memory; only the encrypted frame + the public half cross back. */
    fun create(password: CharArray, cost: SeedKeystore.KdfCost): Identity {
        val r = nativeCreate(password, cost.opsLimit, cost.memLimit)
        return Identity(sealedFrame = r[0], publicKey = r[1])
    }

    /** Opens a sealed [frame] under [password] and returns the public half, 32 bytes. The private half is zeroed
     * in native memory. Throws if the frame is of another kind or does not open. */
    fun publicOf(password: CharArray, frame: ByteArray): ByteArray = nativePublicOf(password, frame)

    private external fun nativeCreate(password: CharArray, opsLimit: Long, memLimit: Long): Array<ByteArray>
    private external fun nativePublicOf(password: CharArray, frame: ByteArray): ByteArray
}
