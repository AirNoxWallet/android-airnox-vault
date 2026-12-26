package app.airnox.vault.transport

/** What one look at a captured image produced. The optical channel is lossy and unauthenticated, so failing to
 * read is ordinary. */
sealed interface QrRead {

    /** Nothing decodable in this image. The overwhelmingly common outcome while scanning. */
    data object NoSymbol : QrRead

    /** A QR symbol was read, but its content is not a protocol frame. It is untrusted camera input: the host-card
     * parser decides whether it means anything. */
    class NotAFrame(val text: String) : QrRead

    /** A SAP layer-1 frame, as carried by the symbol. [text] is what the symbol spelled: most addresses are spelled
     * in the same alphabets, so a screen that takes no frame reads the text instead. */
    class Frame(bytes: ByteArray, val text: String = "") : QrRead {
        private val payload: ByteArray = bytes.copyOf()

        val bytes: ByteArray get() = payload.copyOf()
    }
}
