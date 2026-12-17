package app.airnox.vault.wallet

/** One wallet's address book in the native library. Every change is a read-modify-write there, so a change to one
 * field never resets another. */
class NativeAddressBook private constructor(@Volatile private var handle: Long) : AutoCloseable {

    /** One derived address as the book holds it. `cold` is read-only here: it changes only through a confirmation
     * on this device. */
    class Record(
        val urn: String,
        val encoded: String,
        val labelId: String,
        val hidden: Boolean,
        val walletVersion: String,
        val web3Used: Boolean,
        val cold: Boolean,
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Record) return false
            return urn == other.urn && encoded == other.encoded && labelId == other.labelId &&
                hidden == other.hidden && walletVersion == other.walletVersion &&
                web3Used == other.web3Used && cold == other.cold
        }

        override fun hashCode(): Int {
            var result = urn.hashCode()
            result = 31 * result + encoded.hashCode()
            result = 31 * result + labelId.hashCode()
            result = 31 * result + hidden.hashCode()
            result = 31 * result + walletVersion.hashCode()
            result = 31 * result + web3Used.hashCode()
            result = 31 * result + cold.hashCode()
            return result
        }
    }

    /** A user-supplied label, referenced by [Record.labelId]. [color] is "" or a "#RRGGBB" tint. */
    class LabelRecord(val id: String, val name: String, val color: String) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is LabelRecord) return false
            return id == other.id && name == other.name && color == other.color
        }

        override fun hashCode(): Int = (id.hashCode() * 31 + name.hashCode()) * 31 + color.hashCode()
    }

    /** The record for [urn], or null when this book does not track it. */
    fun find(urn: String): Record? = nativeFind(handle, urn)

    /** Every address recorded on [chainKey], in INSERTION order — hidden rows included. */
    fun addressesForChain(chainKey: String): List<Record> = nativeAddressesForChain(handle, chainKey).toList()

    /** This book's native handle, for tests. Not public: a raw handle never leaves the module. */
    internal fun nativeHandle(): Long = handle

    /** Record that [urn] exists and (if known) what it encodes to. An empty [encoded] NEVER overwrites one that is
     * already known — an address that has been seen cannot un-encode. */
    fun record(urn: String, encoded: String) = nativeRecord(handle, urn, encoded)

    /** Point [urn] at label [labelId], or "" to clear only this address's FK. False when [urn] is untracked. */
    fun setLabelId(urn: String, labelId: String): Boolean = nativeSetLabelId(handle, urn, labelId)

    /** Hide or unhide [urn]. False when [urn] is untracked. */
    fun setHidden(urn: String, hidden: Boolean): Boolean = nativeSetHidden(handle, urn, hidden)

    /** Insert or replace the label [id]. [name] is free-form Unicode; [color] is "" or "#RRGGBB". */
    fun setLabel(id: String, name: String, color: String) =
        nativeSetLabel(handle, id, name.toByteArray(Charsets.UTF_8), color)

    /** Remove label [id]. */
    fun removeLabel(id: String): Boolean = nativeRemoveLabel(handle, id)

    /** Every registered label, in insertion order. */
    fun labels(): List<LabelRecord> = nativeLabels(handle).toList()

    /** The canonical `{ addresses, labels }` document (raw UTF-8 bytes) to seal and persist. */
    fun serialize(): ByteArray = nativeSerialize(handle)

    /** Release the native book. Idempotent. Nothing to zeroize — every field is public material. */
    override fun close() {
        val h = handle
        handle = 0
        if (h != 0L) nativeClose(h)
    }

    companion object {

        /** Build a [Record] from the flat field set the native side marshals. The type mapping lives HERE, where
         * the types are declared — building the object natively would put the constructor signature on the JNI
         * side, where a mismatch is a crash rather than a compile error. */
        @JvmStatic
        @JvmName("recordFromNative") // internal names are MANGLED in the JVM; JNI resolves by the literal name
        internal fun recordFromNative(
            urn: String,
            encodedUtf8: ByteArray,
            labelId: String,
            hidden: Boolean,
            walletVersion: String,
            web3Used: Boolean,
            cold: Boolean,
        ): Record = Record(
            urn = urn,
            encoded = String(encodedUtf8, Charsets.UTF_8),
            labelId = labelId,
            hidden = hidden,
            walletVersion = walletVersion,
            web3Used = web3Used,
            cold = cold,
        )

        /** As [recordFromNative], for a label — its NAME is free-form Unicode, so it crosses as UTF-8 bytes. */
        @JvmStatic
        @JvmName("labelFromNative")
        internal fun labelFromNative(id: String, nameUtf8: ByteArray, color: String): LabelRecord =
            LabelRecord(id = id, name = String(nameUtf8, Charsets.UTF_8), color = color)

        init {
            System.loadLibrary("airnox_vault")
        }

        /** Opens an address book from the decrypted [document], or an empty one for null. A malformed document
         * throws, never a silent partial load. */
        fun open(document: ByteArray? = null): NativeAddressBook = NativeAddressBook(nativeOpen(document))

        @JvmStatic private external fun nativeOpen(document: ByteArray?): Long
        @JvmStatic private external fun nativeClose(handle: Long)
        @JvmStatic private external fun nativeSerialize(handle: Long): ByteArray
        @JvmStatic private external fun nativeFind(handle: Long, urn: String): Record?
        @JvmStatic private external fun nativeAddressesForChain(handle: Long, chainKey: String): Array<Record>
        @JvmStatic private external fun nativeRecord(handle: Long, urn: String, encoded: String)
        @JvmStatic private external fun nativeSetLabelId(handle: Long, urn: String, labelId: String): Boolean
        @JvmStatic private external fun nativeSetHidden(handle: Long, urn: String, hidden: Boolean): Boolean
        @JvmStatic private external fun nativeSetLabel(
            handle: Long, id: String, nameUtf8: ByteArray, color: String,
        )
        @JvmStatic private external fun nativeRemoveLabel(handle: Long, id: String): Boolean
        @JvmStatic private external fun nativeLabels(handle: Long): Array<LabelRecord>
    }
}
