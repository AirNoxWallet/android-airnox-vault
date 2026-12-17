package app.airnox.vault.chain

import java.math.BigInteger
import java.security.MessageDigest
import java.util.Base64

/** The canonical input hashed for an address, never the text a screen shows. The family is the caller's, never
 * inferred. The parser trims and repairs nothing, and gives null for what does not parse. */
object HumanHashInput {

    /** How hh reads a [Canonical]'s bytes. hh keeps the two apart: the same bytes draw different pictures. */
    enum class Kind {
        /** Address bytes, for hh-kotlin's `BaseDigest.of`. */
        BINARY,

        /** The UTF-8 bytes of the address text, for hh-kotlin's `BaseDigest.ofUtf8`. */
        TEXT,
    }

    /** One address's hh input. The bytes are copied both in and out, and equality compares kind and content. */
    class Canonical internal constructor(val kind: Kind, bytes: ByteArray) {
        private val content: ByteArray = bytes.copyOf()

        fun bytes(): ByteArray = content.copyOf()

        override fun equals(other: Any?): Boolean =
            other is Canonical && kind == other.kind && content.contentEquals(other.content)

        override fun hashCode(): Int = 31 * kind.hashCode() + content.contentHashCode()

        override fun toString(): String = "Canonical($kind, ${hex(content)})"
    }

    /** [address]'s hh input on the chain [chainKey] names (`nt:<net>:ci:<id>`), or null for a chain key this app
     * does not target or an address that does not parse there. Never throws. */
    fun ofChainKey(chainKey: String, address: String): Canonical? =
        NetworkType.ofChainKey(chainKey)?.let { of(it, address) }

    /** [address]'s hh input as an address of [family], or null if it does not parse as one. Never throws. */
    fun of(family: NetworkType, address: String): Canonical? = when (family) {
        NetworkType.EVM -> evm(address)
        NetworkType.TRON -> tron(address)
        NetworkType.TON -> ton(address)
        NetworkType.SOLANA -> solana(address)
        NetworkType.SUI -> sui(address)
        NetworkType.BITCOIN -> bitcoin(address)
    }

    // ── EVM, Sui ────────────────────────────────────────────────────────────────────────────────────────

    private const val EVM_BYTES = 20
    private const val SUI_BYTES = 32

    private fun evm(s: String): Canonical? {
        if (s.length != 2 + 2 * EVM_BYTES || !hasHexPrefix(s)) return null
        return hexRightAligned(s, 2, s.length, EVM_BYTES)?.let { Canonical(Kind.BINARY, it) }
    }

    // The `0x2` short form is what Sui uses for its system addresses. Without the prefix only the full 64 digits are
    // an address: a bare "2" is not one.
    private fun sui(s: String): Canonical? {
        val bytes = when {
            hasHexPrefix(s) -> hexRightAligned(s, 2, s.length, SUI_BYTES)
            s.length == 2 * SUI_BYTES -> hexRightAligned(s, 0, s.length, SUI_BYTES)
            else -> null
        }
        return bytes?.let { Canonical(Kind.BINARY, it) }
    }

    private fun hasHexPrefix(s: String): Boolean = s.length >= 2 && s[0] == '0' && (s[1] == 'x' || s[1] == 'X')

    /** The hex digits `s[from until to]`, right-aligned into [size] bytes so that a short run is left-padded with
     * zeros. */
    private fun hexRightAligned(s: String, from: Int, to: Int, size: Int): ByteArray? {
        val digits = to - from
        if (digits < 1 || digits > 2 * size) return null
        val out = ByteArray(size)
        for (i in 0 until digits) {
            val nibble = hexValue(s[to - 1 - i])
            if (nibble < 0) return null
            val at = size - 1 - i / 2
            val shifted = if (i % 2 == 0) nibble else nibble shl 4
            out[at] = (out[at].toInt() or shifted).toByte()
        }
        return out
    }

    private fun hexValue(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }

    // ── TRON, Solana: base58 ────────────────────────────────────────────────────────────────────────────

    private const val TRON_BYTES = 21
    private const val TRON_VERSION: Byte = 0x41
    private const val SOLANA_BYTES = 32

    private fun tron(s: String): Canonical? {
        val payload = base58Check(s) ?: return null
        if (payload.size != TRON_BYTES || payload[0] != TRON_VERSION) return null
        return Canonical(Kind.BINARY, payload)
    }

    private fun solana(s: String): Canonical? {
        val key = base58(s) ?: return null
        return if (key.size == SOLANA_BYTES) Canonical(Kind.BINARY, key) else null
    }

    private const val BASE58_ALPHABET = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"

    // Well above the longest string any family here spells in base58 (a 32-byte key takes at most 44), and
    // low enough that a hostile megabyte never reaches the arithmetic.
    private const val BASE58_MAX_CHARS = 64
    private const val CHECKSUM_BYTES = 4
    private val FIFTY_EIGHT: BigInteger = BigInteger.valueOf(58)

    /** Plain base58: every leading '1' is a zero byte, and the rest is a big-endian number. */
    private fun base58(s: String): ByteArray? {
        if (s.isEmpty() || s.length > BASE58_MAX_CHARS) return null
        var zeros = 0
        var leading = true
        var value = BigInteger.ZERO
        for (c in s) {
            val digit = BASE58_ALPHABET.indexOf(c)
            if (digit < 0) return null
            if (leading && digit == 0) zeros++ else leading = false
            value = value.multiply(FIFTY_EIGHT).add(BigInteger.valueOf(digit.toLong()))
        }
        // Minimal two's complement: a leading zero byte is only ever the sign byte, or the whole of a zero value.
        val magnitude = value.toByteArray()
        val body = if (magnitude[0].toInt() == 0) magnitude.copyOfRange(1, magnitude.size) else magnitude
        return ByteArray(zeros) + body
    }

    /** base58 with its trailing SHA-256d checksum verified and removed. */
    private fun base58Check(s: String): ByteArray? {
        val raw = base58(s) ?: return null
        if (raw.size <= CHECKSUM_BYTES) return null
        val payload = raw.copyOfRange(0, raw.size - CHECKSUM_BYTES)
        val sum = sha256(sha256(payload))
        for (i in 0 until CHECKSUM_BYTES) {
            if (sum[i] != raw[payload.size + i]) return null
        }
        return payload
    }

    private fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

    // ── TON ─────────────────────────────────────────────────────────────────────────────────────────────

    private const val TON_BYTES = 36
    private const val TON_ACCOUNT_BYTES = 32
    private const val TON_FRIENDLY_CHARS = 48
    private const val TON_FRIENDLY_BYTES = 36
    private const val TON_CRC_OFFSET = 34

    // The tag is 0x11, plus 0x40 when not bounceable and 0x80 on testnet. The flags do not name the account.
    private const val TON_TAG_FLAGS_OFF = 0x3f
    private const val TON_TAG_BASE = 0x11

    // The user-friendly form (48 characters of base64url or base64, one alphabet per string, any of the tags
    // `EQ`/`UQ`/`kQ`/`0Q`, CRC16 verified), its int8 workchain sign-extended, or the raw `<workchain>:<64 hex>` form,
    // its workchain an ASCII decimal in the int8 range. Every spelling of one account gives the same 36 bytes.
    private fun ton(s: String): Canonical? =
        (tonUserFriendly(s) ?: tonRaw(s))?.let { Canonical(Kind.BINARY, it) }

    private fun tonUserFriendly(s: String): ByteArray? {
        if (s.length != TON_FRIENDLY_CHARS) return null
        var urlSafe = false
        var standard = false
        for (c in s) {
            when (c) {
                in 'A'..'Z', in 'a'..'z', in '0'..'9' -> Unit
                '-', '_' -> urlSafe = true
                '+', '/' -> standard = true
                else -> return null
            }
        }
        // An encoder writes one alphabet, so a string that mixes both did not come from one. The decoder chosen
        // below would refuse the other alphabet anyway; this line states the rule rather than relying on that.
        if (urlSafe && standard) return null
        val decoder = if (urlSafe) Base64.getUrlDecoder() else Base64.getDecoder()
        val raw = try {
            decoder.decode(s)
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (raw.size != TON_FRIENDLY_BYTES) return null
        if ((raw[0].toInt() and TON_TAG_FLAGS_OFF) != TON_TAG_BASE) return null
        val crc = crc16Xmodem(raw, TON_CRC_OFFSET)
        if ((raw[TON_CRC_OFFSET].toInt() and 0xff) != crc ushr 8) return null
        if ((raw[TON_CRC_OFFSET + 1].toInt() and 0xff) != crc and 0xff) return null
        // Byte 1 is the workchain as a signed int8. Byte.toInt() sign-extends it, so -1 becomes FF FF FF FF.
        return tonInput(raw[1].toInt(), raw, 2)
    }

    private fun tonRaw(s: String): ByteArray? {
        val colon = s.indexOf(':')
        if (colon < 1 || s.length - colon - 1 != 2 * TON_ACCOUNT_BYTES) return null
        val workchain = int8Decimal(s, 0, colon) ?: return null
        val account = hexRightAligned(s, colon + 1, s.length, TON_ACCOUNT_BYTES) ?: return null
        return tonInput(workchain, account, 0)
    }

    /** The workchain as int32 big-endian, then the 32-byte account id read from [source] at [offset]. */
    private fun tonInput(workchain: Int, source: ByteArray, offset: Int): ByteArray {
        val out = ByteArray(TON_BYTES)
        out[0] = (workchain ushr 24).toByte()
        out[1] = (workchain ushr 16).toByte()
        out[2] = (workchain ushr 8).toByte()
        out[3] = workchain.toByte()
        source.copyInto(out, 4, offset, offset + TON_ACCOUNT_BYTES)
        return out
    }

    /** `s[from until to]` as a canonical ASCII decimal in -128..127: "0", or an optional '-' followed by a digit
     * 1-9 and at most two more digits. No '+', no "-0", no leading zero. */
    private fun int8Decimal(s: String, from: Int, to: Int): Int? {
        val negative = s[from] == '-'
        var i = if (negative) from + 1 else from
        val digits = to - i
        if (digits < 1 || digits > 3) return null
        if (s[i] == '0' && (digits > 1 || negative)) return null
        var value = 0
        while (i < to) {
            val c = s[i]
            if (c !in '0'..'9') return null
            value = value * 10 + (c - '0')
            i++
        }
        val signed = if (negative) -value else value
        return if (signed in Byte.MIN_VALUE..Byte.MAX_VALUE) signed else null
    }

    /** CRC-16/XMODEM (polynomial 0x1021, initial value 0) over the first [length] bytes. */
    private fun crc16Xmodem(data: ByteArray, length: Int): Int {
        var crc = 0
        for (i in 0 until length) {
            crc = crc xor ((data[i].toInt() and 0xff) shl 8)
            repeat(8) {
                crc = if (crc and 0x8000 != 0) (crc shl 1) xor 0x1021 else crc shl 1
                crc = crc and 0xffff
            }
        }
        return crc
    }

    // ── Bitcoin: text ───────────────────────────────────────────────────────────────────────────────────

    private val BITCOIN_HRPS = setOf("bc", "tb", "bcrt")
    private val BITCOIN_BASE58_VERSIONS = setOf(0x00, 0x05, 0x6f, 0xc4)
    private const val BITCOIN_BASE58_PAYLOAD_BYTES = 21

    // The hrps `bc`, `tb` and `bcrt` under BIP-173/350 (witness version 0 under bech32 with a 20- or 32-byte program,
    // 1..16 under bech32m with 2..40 bytes), lower-cased; base58check P2PKH/P2SH under versions `00`, `05`, `6f` and
    // `c4`, as written.
    private fun bitcoin(s: String): Canonical? {
        val text = segwitText(s) ?: base58Text(s) ?: return null
        return Canonical(Kind.TEXT, text.toByteArray(Charsets.UTF_8))
    }

    private fun base58Text(s: String): String? {
        val payload = base58Check(s) ?: return null
        if (payload.size != BITCOIN_BASE58_PAYLOAD_BYTES) return null
        return if ((payload[0].toInt() and 0xff) in BITCOIN_BASE58_VERSIONS) s else null
    }

    private const val BECH32_CHARSET = "qpzry9x8gf2tvdw0s3jn54khce6mua7l"
    private const val BECH32_MIN_CHARS = 8
    private const val BECH32_MAX_CHARS = 90
    private const val BECH32_CHECKSUM_SYMBOLS = 6
    private const val BECH32_CONST = 1
    private const val BECH32M_CONST = 0x2bc830a3
    private const val MAX_WITNESS_VERSION = 16
    private const val MIN_PROGRAM_BYTES = 2
    private const val MAX_PROGRAM_BYTES = 40
    private val V0_PROGRAM_BYTES = setOf(20, 32)
    private val BECH32_GENERATOR = intArrayOf(0x3b6a57b2, 0x26508e6d, 0x1ea119fa, 0x3d4233dd, 0x2a1462b3)

    /** A BIP-173/350 segwit address under a Bitcoin hrp, lower-cased; null for anything else. */
    private fun segwitText(s: String): String? {
        if (s.length < BECH32_MIN_CHARS || s.length > BECH32_MAX_CHARS) return null
        var lower = false
        var upper = false
        for (c in s) {
            if (c.code < 33 || c.code > 126) return null
            if (c in 'a'..'z') lower = true
            if (c in 'A'..'Z') upper = true
        }
        if (lower && upper) return null
        val text = s.lowercase() // ASCII only by now, so no locale can change it

        val separator = text.lastIndexOf('1')
        if (separator < 1 || separator + 1 + BECH32_CHECKSUM_SYMBOLS > text.length) return null
        val hrp = text.substring(0, separator)
        if (hrp !in BITCOIN_HRPS) return null
        val data = IntArray(text.length - separator - 1)
        for (i in data.indices) {
            data[i] = BECH32_CHARSET.indexOf(text[separator + 1 + i])
            if (data[i] < 0) return null
        }

        val symbols = data.size - BECH32_CHECKSUM_SYMBOLS
        if (symbols < 1) return null
        val version = data[0]
        if (version > MAX_WITNESS_VERSION) return null
        val constant = if (version == 0) BECH32_CONST else BECH32M_CONST
        if (bech32Polymod(hrp, data) != constant) return null
        val program = programBytes(data, 1, symbols) ?: return null
        if (program < MIN_PROGRAM_BYTES || program > MAX_PROGRAM_BYTES) return null
        if (version == 0 && program !in V0_PROGRAM_BYTES) return null
        return text
    }

    private fun bech32Polymod(hrp: String, data: IntArray): Int {
        var chk = 1
        for (c in hrp) chk = polymodStep(chk, c.code shr 5)
        chk = polymodStep(chk, 0)
        for (c in hrp) chk = polymodStep(chk, c.code and 31)
        for (v in data) chk = polymodStep(chk, v)
        return chk
    }

    private fun polymodStep(chk: Int, value: Int): Int {
        val top = chk ushr 25
        var next = ((chk and 0x1ffffff) shl 5) xor value
        for (i in BECH32_GENERATOR.indices) {
            if ((top shr i) and 1 != 0) next = next xor BECH32_GENERATOR[i]
        }
        return next
    }

    /** How many bytes the 5-bit groups `data[from until to]` regroup into, or null if the regrouping leaves a
     * whole spare group or non-zero padding bits (BIP-173's convertbits with pad = false). */
    private fun programBytes(data: IntArray, from: Int, to: Int): Int? {
        var acc = 0
        var bits = 0
        var bytes = 0
        for (i in from until to) {
            acc = ((acc shl 5) or data[i]) and 0xfff
            bits += 5
            if (bits >= 8) {
                bits -= 8
                bytes++
            }
        }
        if (bits >= 5 || ((acc shl (8 - bits)) and 0xff) != 0) return null
        return bytes
    }

    // ── Shared ──────────────────────────────────────────────────────────────────────────────────────────

    private const val HEX_DIGITS = "0123456789abcdef"

    private fun hex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        for (b in bytes) {
            append(HEX_DIGITS[(b.toInt() shr 4) and 0x0f])
            append(HEX_DIGITS[b.toInt() and 0x0f])
        }
    }
}
