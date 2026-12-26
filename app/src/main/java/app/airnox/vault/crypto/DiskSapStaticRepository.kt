package app.airnox.vault.crypto

import java.io.File
import java.io.IOException
import javax.crypto.AEADBadTagException
import javax.crypto.BadPaddingException

/** The store of the device's long-term identity (`sap_static.bin`). On disk the frame is sealed twice: Argon2id
 * over the app password, then a device-bound AndroidKeystore key. It opens only after the credential unlock. */
interface SapStaticRepository {
    /** The device's SAP static PUBLIC key, minting + persisting a fresh identity on first run. Throws
     *  [HardwareEnvelopeLockedException] when the KEK is unusable (retry), or another exception on a corrupt
     *  present document (the caller archives via [quarantineIfCorrupt] then retries). */
    fun loadOrCreate(password: CharArray): ByteArray

    /** Boot-time check: archives the document iff it is corrupt (a tampered or malformed seal), after [beforeArchive]
     * has run; if that throws, nothing is archived. Returns whether an archive happened. A locked key or a shortage
     * of memory is not corruption: [HardwareEnvelopeLockedException] and [KdfMemoryException] are re-thrown. */
    fun quarantineIfCorrupt(password: CharArray, beforeArchive: () -> Unit = {}): Boolean

    /** Runs [block] with the device's sealed identity frame. Only the device wrap is opened here; the inner frame
     * stays sealed under its own Argon2id. Throws [IllegalStateException] when no identity exists and never makes
     * one. */
    fun <T> withSealedFrame(block: (ByteArray) -> T): T

    /** Remove the identity document (the SAP-forget / re-provision path). No-op if absent. */
    fun wipe()
}

/** File-backed [SapStaticRepository]: written atomically, fsynced and owner-only. The device-bound envelope is
 * always verified before any byte reaches the native [SapStaticKeystore]. */
class DiskSapStaticRepository(
    private val dir: File,
    private val envelope: HardwareEnvelope,
    private val kdfCost: () -> SeedKeystore.KdfCost,
) : SapStaticRepository {

    /** A repository that mints at one fixed [cost]. */
    constructor(dir: File, envelope: HardwareEnvelope, cost: SeedKeystore.KdfCost) : this(dir, envelope, { cost })

    private val file: File get() = File(dir, FILE_NAME)

    // The file mechanics, shared with every other sealed document. The CLASSIFICATION below is not shared:
    // this repository also archives a frame that will not open under the current app password, because a
    // lost identity is a re-pair rather than a loss of funds.
    private val sealed = SealedDocumentFile("sap static")

    override fun <T> withSealedFrame(block: (ByteArray) -> T): T {
        if (!file.isFile) {
            // Never mint here. loadOrCreate owns first-run minting, and minting inside an endpoint open
            // would pin a peer to a static whose persistence has not been established.
            throw IllegalStateException("withSealedFrame: no SAP identity is present; bootstrap it first")
        }
        val frame = envelope.unwrap(file.readBytes()) // device-unwrapped; the caller never sees the wrap
        try {
            return block(frame)
        } finally {
            frame.fill(0) // the sealed frame does not outlive the call
        }
    }

    override fun loadOrCreate(password: CharArray): ByteArray {
        loadPresentPublic(password)?.let { return it } // present-wins load
        // Absent -> FIRST RUN: mint a fresh identity, seal (native Argon2id) + device-bind (envelope), persist.
        dir.mkdirs()
        val identity = SapStaticKeystore.create(password, kdfCost())
        sealed.writeAtomically(file, envelope.wrap(identity.sealedFrame))
        return identity.publicKey
    }

    /** The public half of a present identity, null if absent. The private half stays inside [SapStaticKeystore]. */
    private fun loadPresentPublic(password: CharArray): ByteArray? {
        val f = file
        if (!f.isFile) return null
        val frame = envelope.unwrap(f.readBytes()) // Locked (retry) / AEADBadTag|IAE (corrupt) before any native call
        return SapStaticKeystore.publicOf(password, frame)
    }

    override fun quarantineIfCorrupt(password: CharArray, beforeArchive: () -> Unit): Boolean {
        // The one way a proven-corrupt document is set aside: the caller's durable step first, the archive second.
        fun archive(f: File): Boolean {
            beforeArchive()
            return sealed.archiveCorrupt(f)
        }
        val f = file
        if (!f.isFile) return false // absent = healthy (first run)
        // Step 1 — the device-bound envelope. It AUTHENTICATES the whole inner frame, so any off-device tamper
        // (or a truncated / malformed blob) fails HERE, deterministically.
        val frame = try {
            envelope.unwrap(f.readBytes())
        } catch (e: HardwareEnvelopeLockedException) {
            throw e // locked != corrupt: healthy but sealed -> retry after unlock, never archive
        } catch (e: AEADBadTagException) {
            return archive(f) // tampered / truncated ciphertext — proven corrupt
        } catch (e: BadPaddingException) {
            return archive(f) // an integrity failure — proven corrupt
        } catch (e: IllegalArgumentException) {
            return archive(f) // malformed envelope (bad version / short) — proven corrupt
        }
        // The inner native frame. A transient failure is retried, so a healthy identity is never lost to a hiccup.
        // Runs only after the credential unlock, so a frame that will not open is unrecoverable, not a wrong
        // password.
        return try {
            SapStaticKeystore.publicOf(password, frame)
            false // healthy
        } catch (e: IllegalArgumentException) {
            archive(f) // not a SAP-static frame -> unrecoverable -> archive + re-mint (re-pair)
        } catch (e: IllegalStateException) {
            archive(f) // bad payload / could not open (drifted password / format bump) -> archive
        } catch (e: Exception) {
            throw e // a transient native fault (KdfMemoryException included) -> retry, never archive a healthy identity
        }
    }

    override fun wipe() {
        // No-residue forget: the document AND every corrupt-archive sibling (each an OLD sealed identity frame) and
        // any stray .tmp from an interrupted write. Otherwise "forget my identity" would leave recoverable residue
        // behind.
        if (!sealed.sweepResidue(dir, FILE_NAME)) {
            throw IOException("sap static: could not fully remove the identity")
        }
    }

    companion object {
        /** The single app-wide sealed SAP static identity at the config root. */
        const val FILE_NAME = "sap_static.bin"

        /** Whether [dir] holds the identity: what [SapStaticEnvelope] seals. */
        fun holdsSealed(dir: File): Boolean = holdsDocument(dir) { it == FILE_NAME }
    }
}
