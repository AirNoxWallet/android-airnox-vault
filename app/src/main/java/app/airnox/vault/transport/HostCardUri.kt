package app.airnox.vault.transport

import java.util.Base64

/** Parses a host card, what a desktop announces before any handshake: `airnox-vault://host?v=1&pk=<b64url 32
 * B>&t=<b64url 16 B>&tr=ble,qr`. It is routing, never trust: plaintext, and a forged card costs at most one
 * attempt that fails closed. */
object HostCardUri {

    /** Exact scheme+authority prefix, case-sensitive — the cheap scanner-routing check. */
    const val PREFIX = "airnox-vault://host?"

    const val TOKEN_SIZE = RendezvousUuid.TOKEN_SIZE // the card's t IS the rendezvous seed
    const val STATIC_SIZE = RendezvousUuid.STATIC_SIZE

    /** The links a card may name. Wire tokens are the contract — never rename one. */
    enum class Transport(val token: String) { BLE("ble"), QR("qr"), NFC("nfc") }

    /** A parsed card. [staticPub]/[token] are defensive copies; equality is by content. */
    class HostCard(
        staticPub: ByteArray,
        token: ByteArray,
        val transports: List<Transport>,
    ) {
        val staticPub: ByteArray = staticPub.copyOf()
        val token: ByteArray = token.copyOf()

        override fun equals(other: Any?): Boolean = other is HostCard &&
            staticPub.contentEquals(other.staticPub) &&
            token.contentEquals(other.token) &&
            transports == other.transports

        override fun hashCode(): Int = staticPub.contentHashCode()
    }

    private const val PK_B64_LEN = 43 // 32 bytes, unpadded
    private const val T_B64_LEN = 22 // 16 bytes, unpadded

    /** Parses a card, or null for anything that is not exactly a well-formed version 1 host card; never throws. No
     * percent-decoding, no duplicate key, no trailing separator: standard URI parsers accept too much. */
    fun parse(text: String): HostCard? {
        // Printable no-space ASCII only, whole card. Char.code covers every UTF-16 unit, so any non-ASCII
        // scalar (surrogates included) lands outside the range and refuses.
        if (text.any { it.code < 0x21 || it.code > 0x7e }) return null
        if (!text.startsWith(PREFIX)) return null
        val query = text.substring(PREFIX.length)

        // A trailing '&' leaves an empty final segment a literal split never surfaces — refuse up front,
        // the same rule tr applies to its trailing comma.
        if (query.endsWith("&")) return null

        var v: String? = null
        var pk: String? = null
        var t: String? = null
        var tr: String? = null
        if (query.isNotEmpty()) {
            for (segment in query.split('&')) {
                val eq = segment.indexOf('=')
                if (eq <= 0) return null // no '=', or an empty key — malformed (also hit by "&&")
                val key = segment.substring(0, eq)
                val value = segment.substring(eq + 1)
                when (key) {
                    "v" -> { if (v != null) return null; v = value }
                    "pk" -> { if (pk != null) return null; pk = value }
                    "t" -> { if (t != null) return null; t = value }
                    "tr" -> { if (tr != null) return null; tr = value }
                    else -> Unit // unknown key — forward compatibility inside v=1
                }
            }
        }
        if (v == null || pk == null || t == null || tr == null) return null
        if (v != "1") return null // a format this parser does not speak — refuse, never guess

        val staticPub = canonicalB64(pk, PK_B64_LEN, STATIC_SIZE) ?: return null
        val token = canonicalB64(t, T_B64_LEN, TOKEN_SIZE) ?: return null

        val transports = mutableListOf<Transport>()
        if (tr.isNotEmpty()) {
            if (tr.endsWith(",")) return null
            for (element in tr.split(',')) {
                if (element.isEmpty() || !element.all { it in 'a'..'z' || it in '0'..'9' }) return null
                val known = Transport.entries.firstOrNull { it.token == element }
                    ?: continue // unknown but well-formed — a link this parser does not speak
                if (known in transports) return null // duplicate known transport — ambiguity, refuse
                transports.add(known)
            }
        }
        return HostCard(staticPub, token, transports)
    }

    /** Decode [encoded] as CANONICAL unpadded base64url of exactly [decodedLen] bytes, else null. */
    private fun canonicalB64(encoded: String, encodedLen: Int, decodedLen: Int): ByteArray? {
        if (encoded.length != encodedLen) return null
        val decoded = try {
            Base64.getUrlDecoder().decode(encoded)
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (decoded.size != decodedLen) return null
        if (Base64.getUrlEncoder().withoutPadding().encodeToString(decoded) != encoded) return null
        return decoded
    }
}
