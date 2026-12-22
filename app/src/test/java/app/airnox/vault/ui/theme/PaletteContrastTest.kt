package app.airnox.vault.ui.theme

import app.airnox.vault.chain.HumanHashPicture
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.pow
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/** Colours stay readable where they stand: text at WCAG 4.5:1, icons and an address's picture at 3:1. Read from the
 * resources themselves, so a colour, an opacity or a badge that moves is measured again. The brand accent as a badge
 * tint is left out. */
class PaletteContrastTest {

    private val colours = values("values/colors.xml", "color")
    private val nightColours = values("values-night/colors.xml", "color")
    private val alphas = values("values/alphas.xml", "item")

    @Test
    fun theLightHalfsTextRolesReadOnEveryGroundTheyStandOn() {
        val screen = light("bg_screen")
        val card = light("surface")
        val link = light("accent_text")
        val chip = alpha("wash_accent")
        val accent = colour("accent")
        val pairs = buildList {
            for (role in listOf("text_tertiary", "warning", "danger", "success", "accent_text")) {
                add(Pair("$role on the screen", light(role) to screen))
                add(Pair("$role on a card", light(role) to card))
            }
            add(Pair("a suggested word on the screen", link to accent.over(screen, chip)))
        }
        assertFloor(pairs, TEXT)
    }

    @Test
    fun everyBadgeOfTheLayoutsReadsOnItsOwnWash() {
        val tints = layouts().flatMap { file -> BADGE_TINT.findAll(file.readText()).map { it.groupValues[1] } }.toSet()
        assertTrue("no badge found: $tints", "Warning" in tints)
        val wash = alpha("wash_badge")
        val night = colours + nightColours
        val pairs = (tints - "Accent").flatMap { tint ->
            val role = "role" + tint.replace(Regex("[A-Z]")) { "_" + it.value.lowercase() }
            listOf("light" to colours, "dark" to night).flatMap { (half, from) ->
                val ink = resolve(role, from)
                listOf("role_screen", "role_surface").map { ground ->
                    Pair("$half: a $role badge on $ground", ink to ink.over(resolve(ground, from), wash))
                }
            }
        }
        assertFloor(pairs, TEXT)
    }

    @Test
    fun theLightHalfsStatusIconsStandOutOfTheirWash() {
        val card = light("surface")
        val badge = alpha("wash_badge")
        assertFloor(
            listOf("warning", "danger", "success").flatMap { role ->
                val ink = light(role)
                listOf(Pair("$role icon on a card", ink to ink.over(card, badge)), Pair("$role icon on the screen", ink to ink.over(light("bg_screen"), badge)))
            },
            GRAPHIC,
        )
    }

    @Test
    fun anAddressPictureStandsOutInTheDarkHalf() {
        for (ground in listOf("role_screen", "role_hash_plate")) {
            val rgb = resolve(ground, colours + nightColours)
            val report = HumanHashPicture.LOOK.measureContrast(rgb.pack())
            assertTrue("$ground: ${report.figuresX100}", report.figuresX100 >= GRAPHIC * 100)
        }
    }

    private fun assertFloor(pairs: List<Pair<String, Pair<IntArray, IntArray>>>, floor: Double) {
        val short = pairs.map { (name, pair) -> name to contrast(pair.first, pair.second) }.filter { it.second < floor }
        assertTrue("under $floor: " + short.joinToString { (name, ratio) -> "$name %.2f".format(ratio) }, short.isEmpty())
    }

    private fun light(role: String) = colour("light_$role")

    private fun colour(name: String) = resolve(name, colours)

    private fun alpha(name: String): Double = alphas.getValue(name).toDouble()

    // A colour, followed through its references, as red, green and blue; every colour asked for is opaque.
    private fun resolve(name: String, from: Map<String, String>): IntArray {
        val value = from.getValue(name)
        if (value.startsWith("@color/")) return resolve(value.removePrefix("@color/"), from)
        assertTrue("$name is $value", Regex("#FF[0-9A-Fa-f]{6}").matches(value))
        return IntArray(3) { value.substring(3 + it * 2, 5 + it * 2).toInt(16) }
    }

    private fun IntArray.pack(): Int = fold(0) { packed, channel -> packed shl 8 or channel }

    private fun IntArray.over(ground: IntArray, alpha: Double) =
        IntArray(3) { Math.round(this[it] * alpha + ground[it] * (1 - alpha)).toInt() }

    private fun luminance(rgb: IntArray): Double {
        val (r, g, b) = rgb.map { it / 255.0 }.map { if (it <= 0.04045) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    private fun contrast(a: IntArray, b: IntArray): Double {
        val (low, high) = listOf(luminance(a), luminance(b)).sorted()
        return (high + 0.05) / (low + 0.05)
    }

    private fun resource(path: String): File =
        listOf(File("src/main/res", path), File("app/src/main/res", path)).first { it.exists() }

    private fun layouts(): List<File> = resource("layout").listFiles { file -> file.extension == "xml" }!!.toList()

    private fun values(path: String, tag: String): Map<String, String> {
        val file = resource(path)
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }.associate { it.getAttribute("name") to it.textContent.trim() }
    }

    private companion object {
        val BADGE_TINT = Regex("""app:badgeTint="\?attr/anxColor(\w+)"""")
        const val TEXT = 4.5
        const val GRAPHIC = 3.0
    }
}
