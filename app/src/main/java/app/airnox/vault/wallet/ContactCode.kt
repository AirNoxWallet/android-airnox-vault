package app.airnox.vault.wallet

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** What a scanned code proposes for the address book. Untrusted: [address] is printable ASCII of an address's length and
 * nothing more, [color] is "" or "#RRGGBB", [icon] "" or a contact icon id; [title] and [notes] are as the code spelled
 * them, for the book's own checks when the entry is saved. */
data class ScannedContact(
    val address: String,
    val title: String = "",
    val notes: String = "",
    val color: String = "",
    val icon: String = "",
)

/** Reads a scanned code's text as a contact: the desktop's code `airnox:contact?v=1&addr=…&title=…` (values escaped
 * as `%XX`), a payment code (`ethereum:`, `bitcoin:`, `solana:`, `tron:`, `sui:`, `ton://transfer/`), of which only
 * the address is taken, or a bare address. The text is one character per byte; values are read as UTF-8. Never throws. */
object ContactCode {
    /** The longest code read, in bytes: more than the hand-over symbol holds. */
    const val MAX_LENGTH = 2048

    private const val HANDOVER = "airnox:contact?"
    private const val VERSION = "1"
    private const val ADDRESS_MAX = 128
    private const val BYTE_MAX = 0xFF
    private val COLOR = Regex("#[0-9A-Fa-f]{6}")

    // The payment schemes read; EIP-681 alone puts more than the address before the query.
    private val PAYMENT_SCHEMES = listOf("ethereum:", "bitcoin:", "solana:", "tron:", "sui:", "ton://transfer/")

    /** The contact [text] proposes, or null when it is none of the three shapes or holds more than bytes. */
    fun parse(text: String): ScannedContact? {
        if (text.isEmpty() || text.length > MAX_LENGTH || text.any { it.code > BYTE_MAX }) return null
        if (text.startsWith(HANDOVER, ignoreCase = true)) return handover(text.substring(HANDOVER.length))
        for (scheme in PAYMENT_SCHEMES) {
            if (text.startsWith(scheme, ignoreCase = true)) return payment(scheme, text.substring(scheme.length))
        }
        return addressOnly(text)
    }

    private fun handover(query: String): ScannedContact? {
        val fields = HashMap<String, String>()
        for (pair in query.split('&')) {
            val at = pair.indexOf('=')
            if (at <= 0) return null
            val value = unescape(pair.substring(at + 1)) ?: return null
            // A key said twice is a code no desktop writes: which value it means is not guessed.
            if (fields.put(pair.substring(0, at), value) != null) return null
        }
        if (fields["v"] != VERSION) return null
        val address = fields["addr"]?.takeIf(::isAddressText) ?: return null
        return ScannedContact(
            address = address,
            title = fields["title"].orEmpty(),
            notes = fields["notes"].orEmpty(),
            color = fields["color"]?.takeIf(COLOR::matches)?.uppercase().orEmpty(),
            icon = fields["icon"]?.takeIf { it in CONTACT_ICON_IDS }.orEmpty(),
        )
    }

    private fun payment(scheme: String, rest: String): ScannedContact? {
        var target = rest.substringBefore('?')
        if (scheme == "ethereum:") {
            // EIP-681 with a function names a contract to call: its path is not the payee.
            if ('/' in target) return null
            target = target.removePrefix("pay-").substringBefore('@')
        }
        return addressOnly(target)
    }

    private fun addressOnly(text: String): ScannedContact? =
        if (isAddressText(text)) ScannedContact(address = text) else null

    // An address's alphabet at most: printable ASCII with no space, and none of a URI's own marks.
    private fun isAddressText(text: String): Boolean =
        text.length in 1..ADDRESS_MAX && text.all { it in '!'..'~' && it != ':' && it != '?' && it != '&' && it != '%' }

    // The value with its %XX escapes replaced, read as strict UTF-8; null for a broken escape or broken UTF-8.
    private fun unescape(value: String): String? {
        val raw = value.toByteArray(Charsets.ISO_8859_1)
        val out = ByteArray(raw.size)
        var n = 0
        var i = 0
        while (i < raw.size) {
            val b = raw[i]
            if (b == '%'.code.toByte()) {
                if (i + 2 >= raw.size) return null
                val hi = Character.digit(raw[i + 1].toInt().toChar(), 16)
                val lo = Character.digit(raw[i + 2].toInt().toChar(), 16)
                if (hi < 0 || lo < 0) return null
                out[n++] = (hi * 16 + lo).toByte()
                i += 3
            } else {
                out[n++] = b
                i++
            }
        }
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(out, 0, n))
                .toString()
        } catch (e: CharacterCodingException) {
            null
        }
    }
}
