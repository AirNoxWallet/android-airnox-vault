package app.airnox.vault.wallet

/** One wallet's contact book: other people's addresses, by title. The native library owns the format and every
 * rule; the repository owns the file and its envelope. Public material, sealed because it is the user's business. */
class NativeContactBook private constructor(@Volatile private var handle: Long) : AutoCloseable {

    /** One entry. */
    data class Contact(
        val address: String,
        val title: String,
        val notes: String = "",
        val color: String = "",
        val icon: String = "",
    )

    /** The core's limits: title and notes in code points, an address in bytes, the entries one wallet holds. */
    data class Limits(val titleMaxChars: Int, val notesMaxChars: Int, val addressMaxLength: Int, val perWallet: Int)

    /** Every entry, in the book's order: insertion order, an edited entry keeping its place. */
    fun entries(): List<Contact> = nativeEntries(handle).toList()

    /** The entry for [address], compared as the book compares addresses (case folded for hex and bech32), or null. */
    fun find(address: String): Contact? = nativeFind(handle, address.utf8())

    /** Adds [contact]. Returns [ContactRefusal.None] when it was added; any other answer changed nothing. */
    fun add(contact: Contact): ContactRefusal = ContactRefusal.fromCode(
        nativeAdd(handle, contact.address.utf8(), contact.title.utf8(), contact.notes.utf8(), contact.color.utf8(),
            contact.icon.utf8()),
    )

    /** Replaces the entry for [address] with [contact] in place; [contact] may carry another address. Returns
     * [ContactRefusal.None] when it was replaced; [ContactRefusal.NotFound] when there is no such entry,
     * [ContactRefusal.Duplicate] when another entry holds the new address; any refusal changed nothing. */
    fun update(address: String, contact: Contact): ContactRefusal = ContactRefusal.fromCode(
        nativeUpdate(handle, address.utf8(), contact.address.utf8(), contact.title.utf8(), contact.notes.utf8(),
            contact.color.utf8(), contact.icon.utf8()),
    )

    /** Removes the entry for [address]. Returns whether one went. */
    fun remove(address: String): Boolean = nativeRemove(handle, address.utf8())

    /** The canonical `{ entries }` document (raw UTF-8 bytes) to seal and persist. */
    fun serialize(): ByteArray = nativeSerialize(handle)

    /** Release the native book. Idempotent. Nothing to zeroize: every field is public material. */
    override fun close() {
        val h = handle
        handle = 0
        if (h != 0L) nativeClose(h)
    }

    companion object {

        /** Builds a [Contact] from the fields the native side marshals; free text crosses as UTF-8 bytes. */
        @JvmStatic
        @JvmName("contactFromNative") // internal names are MANGLED in the JVM; JNI resolves by the literal name
        internal fun contactFromNative(
            addressUtf8: ByteArray,
            titleUtf8: ByteArray,
            notesUtf8: ByteArray,
            color: String,
            icon: String,
        ): Contact = Contact(
            address = String(addressUtf8, Charsets.UTF_8),
            title = String(titleUtf8, Charsets.UTF_8),
            notes = String(notesUtf8, Charsets.UTF_8),
            color = color,
            icon = icon,
        )

        init {
            System.loadLibrary("airnox_vault")
        }

        /** The core's limits, read once. */
        val limits: Limits by lazy {
            val v = nativeLimits()
            Limits(titleMaxChars = v[0], notesMaxChars = v[1], addressMaxLength = v[2], perWallet = v[3])
        }

        /** Opens [walletId]'s contact book from the decrypted [document], or an empty one for null. A malformed
         * document, or an entry of another wallet, throws [IllegalArgumentException]. */
        fun open(walletId: String, document: ByteArray? = null): NativeContactBook =
            NativeContactBook(nativeOpen(walletId, document))

        /** The index of the first of [chainKeys] (`nt:<net>:ci:<id>`) whose address codec decodes [address], or -1 when
         * none does: a contact's family, as the desktop reads it. A key this build does not hold matches nothing. Any
         * thread. */
        fun familyOf(address: String, chainKeys: List<String>): Int =
            nativeFamilyOf(address.utf8(), chainKeys.toTypedArray())

        private fun String.utf8(): ByteArray = toByteArray(Charsets.UTF_8)

        @JvmStatic private external fun nativeOpen(walletId: String, document: ByteArray?): Long
        @JvmStatic private external fun nativeClose(handle: Long)
        @JvmStatic private external fun nativeSerialize(handle: Long): ByteArray
        @JvmStatic private external fun nativeEntries(handle: Long): Array<Contact>
        @JvmStatic private external fun nativeFind(handle: Long, address: ByteArray): Contact?
        @JvmStatic private external fun nativeAdd(
            handle: Long, address: ByteArray, title: ByteArray, notes: ByteArray, color: ByteArray, icon: ByteArray,
        ): Int
        @JvmStatic private external fun nativeUpdate(
            handle: Long, address: ByteArray, newAddress: ByteArray, title: ByteArray, notes: ByteArray,
            color: ByteArray, icon: ByteArray,
        ): Int
        @JvmStatic private external fun nativeRemove(handle: Long, address: ByteArray): Boolean
        @JvmStatic private external fun nativeLimits(): IntArray
        @JvmStatic private external fun nativeFamilyOf(address: ByteArray, chainKeys: Array<String>): Int
    }
}

/** Why the contact book refused a write; [None] when it did not. A screen words each one from `strings.xml`, so a
 * refusal carries no text and never the value it refused. */
enum class ContactRefusal(val code: Int) {
    None(code = 0),
    BadWalletId(code = 1),
    BadAddress(code = 2),
    EmptyTitle(code = 3),
    TitleTooLong(code = 4),
    BadTitle(code = 5),
    NotesTooLong(code = 6),
    BadNotes(code = 7),
    BadColor(code = 8),
    BadIcon(code = 9),
    Duplicate(code = 10),
    BookFull(code = 11),
    NotFound(code = 12),
    ;

    companion object {
        /** The refusal for a native [code]. Throws [IllegalStateException] on a code no build answers. */
        fun fromCode(code: Int): ContactRefusal =
            entries.firstOrNull { it.code == code } ?: throw IllegalStateException("unknown contact refusal $code")
    }
}
