package app.airnox.vault.transport

import java.util.Base64

/** Builds the hello shown after a host card is scanned: `airnox-vault://hello?v=1&t=<b64url 16 B>&tag=<rendezvous
 * UUID>`. `t` echoes the card's token and `tag` tells the desktop which record the exchange is for, or that the
 * phone is new. */
object HostHelloUri {

    /** Exact scheme+authority prefix, case-sensitive; the desktop matches the same one. */
    const val PREFIX = "airnox-vault://hello?"

    /** Writes a hello, exactly what the desktop's parser accepts. Throws [IllegalArgumentException] on a token of
     * the wrong size or a tag that is not a canonical lowercase version 4 UUID. */
    fun build(token: ByteArray, tag: String): String {
        require(token.size == HostCardUri.TOKEN_SIZE) {
            "token: expected ${HostCardUri.TOKEN_SIZE} bytes, got ${token.size}"
        }
        require(isCanonicalV4Uuid(tag)) { "tag is not a canonical version-4 UUID" }
        return PREFIX + "v=1&t=" +
            Base64.getUrlEncoder().withoutPadding().encodeToString(token) +
            "&tag=" + tag
    }

    /** The same check the desktop makes: shape, case, dash positions, version and variant. */
    private fun isCanonicalV4Uuid(s: String): Boolean {
        if (s.length != 36) return false
        for (i in s.indices) {
            val c = s[i]
            if (i == 8 || i == 13 || i == 18 || i == 23) {
                if (c != '-') return false
            } else if (c !in '0'..'9' && c !in 'a'..'f') {
                return false
            }
        }
        if (s[14] != '4') return false // the version nibble the derivation stamps
        return s[19] in "89ab" // the RFC 4122 variant
    }
}
