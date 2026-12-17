package app.airnox.vault.ui.components

import app.airnox.vault.text.RequestText
import java.util.Locale

/** The characters in one group of an address block. */
internal const val ADDRESS_GROUP_SIZE = 4

/** The most groups on one line of an address block. */
internal const val ADDRESS_GROUPS_PER_LINE = 4

/** Whether [codePoint] can be part of an address as drawn: printable ASCII, the space excluded. */
internal fun isAddressCharacter(codePoint: Int): Boolean = RequestText.isPlain(codePoint)

/** The prefix an EVM or Sui address writes before its hex: a cell of its own, faint, never highlighted. */
internal const val ADDRESS_HEX_PREFIX = "0x"

/** The starts of a Bitcoin bech32 or bech32m address (BIP 173, BIP 350): the network's human-readable part, the
 * "1" separator and the witness version (0 "q", 1 "p"). */
private val BECH32_PREFIXES = listOf("bc1q", "bc1p", "tb1q", "tb1p")

/** The characters a bech32 string has after its separator, in the order of their values (BIP 173). */
private const val BECH32_CHARSET = "qpzry9x8gf2tvdw0s3jn54khce6mua7l"

/** How long a segwit address is: from a two-byte witness program to bech32's limit (BIP 173). */
private val BECH32_LENGTHS = 14..90

// Bech32 is all lower case or all capitals: each case's prefixes with the characters that may follow them.
private val BECH32_CASES = listOf(
    BECH32_PREFIXES to BECH32_CHARSET,
    BECH32_PREFIXES.map { it.uppercase(Locale.ROOT) } to BECH32_CHARSET.uppercase(Locale.ROOT),
)

/** The start of [address] that a person need not compare: the hex prefix of EVM and Sui, or a Bitcoin segwit
 * prefix, which the bech32 checksum at the end covers. Else empty. The checksum is not checked here. */
internal fun addressPrefix(address: String): String {
    if (address.startsWith(ADDRESS_HEX_PREFIX)) return ADDRESS_HEX_PREFIX
    if (address.length !in BECH32_LENGTHS) return ""
    val prefix = address.substring(0, BECH32_PREFIXES.first().length)
    val body = address.substring(prefix.length)
    val bech32 = BECH32_CASES.any { (prefixes, charset) -> prefix in prefixes && body.all { it in charset } }
    return if (bech32) prefix else ""
}

/** How many characters each highlighted end of an address holds: the first and the last, the prefix not counted. */
internal const val ADDRESS_HIGHLIGHT_LENGTH = 8

/** How a run of an address's characters is drawn. */
internal enum class AddressInk {
    /** [addressPrefix]: a start a person need not compare, the same on every address of its family ("0x") or
     * covered by a checksum in the highlighted last characters (bech32). */
    PREFIX,

    /** A character between the two highlighted ends. */
    PLAIN,

    /** A character of a highlighted end: the ones a person compares first. */
    HIGHLIGHT,

    /** A character no address has, drawn as its escape: in or out of a highlighted end, the warning's colour wins. */
    ESCAPE,
}

/** Characters of one cell drawn alike. */
internal data class AddressRun(val text: String, val ink: AddressInk)

/** One cell of an address block: its [runs] in order. */
internal data class AddressCell(val runs: List<AddressRun>) {
    /** The cell's characters as drawn, its runs joined. */
    val text: String get() = runs.joinToString("") { it.text }
}

/** [address] cut into the cells a block draws. A character other than printable ASCII is never drawn as itself,
 * where it could hide or merge with its neighbours. */
internal fun addressCells(address: String): List<AddressCell> {
    val cells = mutableListOf<AddressCell>()
    val prefix = addressPrefix(address)
    if (prefix.isNotEmpty()) cells += AddressCell(listOf(AddressRun(prefix, AddressInk.PREFIX)))
    val body = address.substring(prefix.length)
    val count = body.codePointCount(0, body.length)
    val runs = mutableListOf<AddressRun>()
    val run = StringBuilder()
    var ink = AddressInk.PLAIN
    var grouped = 0
    fun endRun() {
        if (run.isNotEmpty()) runs += AddressRun(run.toString(), ink)
        run.clear()
    }
    fun endCell() {
        endRun()
        if (runs.isNotEmpty()) cells += AddressCell(runs.toList())
        runs.clear()
        grouped = 0
    }
    var i = 0
    var index = 0
    while (i < body.length) {
        val codePoint = body.codePointAt(i)
        i += Character.charCount(codePoint)
        val drawn = isAddressCharacter(codePoint)
        val next = inkOf(drawn, index++, count)
        if (drawn) {
            if (next != ink) endRun()
            ink = next
            run.appendCodePoint(codePoint)
            if (++grouped == ADDRESS_GROUP_SIZE) endCell()
        } else {
            endCell()
            cells += AddressCell(listOf(AddressRun(addressEscape(codePoint), next)))
        }
    }
    endCell()
    return cells
}

// How the character at [index] of the [count] after the prefix is drawn; [drawn] when it is drawn as itself.
private fun inkOf(drawn: Boolean, index: Int, count: Int): AddressInk = when {
    !drawn -> AddressInk.ESCAPE
    index < ADDRESS_HIGHLIGHT_LENGTH || index >= count - ADDRESS_HIGHLIGHT_LENGTH -> AddressInk.HIGHLIGHT
    else -> AddressInk.PLAIN
}

/** [addressCells] as the strings drawn, one a cell. */
internal fun addressGroups(address: String): List<String> = addressCells(address).map { it.text }

/** How a character that is not [isAddressCharacter] is drawn: its Unicode code point, "U+200B". */
internal fun addressEscape(codePoint: Int): String = RequestText.escape(codePoint)

/** Whether [address] holds a character an address never has, which the block shows escaped and warns of. */
internal fun hasForeignCharacters(address: String): Boolean = address.any { !isAddressCharacter(it.code) }

/** How many groups go on one line: as many cells of [cellPx] with [gapPx] between them as [availablePx] holds, at
 * most [ADDRESS_GROUPS_PER_LINE], and at least one. */
internal fun groupsPerLine(availablePx: Int, cellPx: Int, gapPx: Int): Int {
    if (cellPx <= 0) return ADDRESS_GROUPS_PER_LINE
    return ((availablePx + gapPx) / (cellPx + gapPx)).coerceIn(1, ADDRESS_GROUPS_PER_LINE)
}

/** [groups] in lines of [perLine], in order. */
internal fun addressLines(groups: List<String>, perLine: Int): List<List<String>> = groups.chunked(perLine)

/** Where [column]'s cell starts, counted from the LEFT edge in every locale: an address reads in protocol order. */
internal fun cellLeft(column: Int, cellPx: Int, gapPx: Int): Int = column * (cellPx + gapPx)

/** What a copy puts on the clipboard: the address as it arrived, never the groups as shown. */
internal fun addressClip(address: String): String = address

/** What a screen reader hears, before its spans: the cells in order with a comma, the pause, between them, so a
 * prefix is an item of its own. */
internal fun spokenGroups(address: String): String = addressGroups(address).joinToString(SPOKEN_SEPARATOR)

/** The separator [spokenGroups] puts between two groups. */
internal const val SPOKEN_SEPARATOR = ", "
