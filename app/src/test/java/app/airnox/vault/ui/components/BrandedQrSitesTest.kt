package app.airnox.vault.ui.components

import app.airnox.vault.device.SessionParams
import app.airnox.vault.transport.SapQrCodec
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which codes on the glass carry the logo, asserted over the SOURCES: only the receive address, which another
 * phone's camera reads, is drawn branded, by the address detail's layout placing [BrandedQrView]; no Kotlin source
 * constructs the view. */
class BrandedQrSitesTest {

    private class Site(val file: String, val anchor: String)

    private val tree: File = sourceTree()
    private val sources: Map<String, String> = tree.walk()
        .filter { it.isFile && it.extension == "kt" }
        .associate { it.relativeTo(tree).invariantSeparatorsPath to it.readText() }

    private val layouts: Map<String, String> = File(tree, "../../../../res/layout").normalize().walk()
        .filter { it.isFile && it.extension == "xml" }
        .associate { it.name to it.readText() }

    @Test
    fun theScanSeesEveryFileThatDrawsACode() {
        val expected = PLAIN_SITES.map { it.file } + PLAIN_PATH + VIEW
        for (file in expected) assertTrue("the scan never read $file", file in sources)
        assertTrue("the scan never read $BRANDED_LAYOUT", BRANDED_LAYOUT in layouts)
    }

    @Test
    fun theAddressCodeIsDrawnBranded() {
        assertEquals(
            "the layouts that place the branded view",
            listOf(BRANDED_LAYOUT),
            layouts.filterValues { BRANDED_VIEW in it }.keys.toList(),
        )
        assertEquals(1, count(layouts.getValue(BRANDED_LAYOUT), BRANDED_VIEW))
        assertFalse("the address detail still places a plain QrSymbolView", "QrSymbolView" in layouts.getValue(BRANDED_LAYOUT))
    }

    @Test
    fun eachCodeTheDesktopsWebcamReadsIsDrawnPlain() {
        for (site in PLAIN_SITES) {
            val block = block(site)
            assertTrue("${site.file} at '${site.anchor}' draws no QrSymbolImage", PLAIN_CALL in block)
            assertFalse("${site.file} at '${site.anchor}' names the branded renderer", "Branded" in block)
        }
    }

    @Test
    fun theHelloAndTheAnswerCardsAreEncodedAtTheSessionLevel() {
        assertEquals("the session's QR level", SapQrCodec.Ecc.M, SessionParams.QR_ECC)
        for ((site, encode) in STILL_PLAIN_ENCODES) {
            val block = block(site)
            assertEquals("${site.file} at '${site.anchor}' encodes with '$encode'", 1, count(block, encode))
            assertEquals("${site.file} at '${site.anchor}' encodes once", 1, count(block, "SapQrCodec.encodeText("))
        }
    }

    @Test
    fun theBrandedViewIsConstructedFromNoScreen() {
        assertEquals("constructions of BrandedQrView outside its file", 0, callsOutsideTheHost(BRANDED_CALL, VIEW))
    }

    @Test
    fun thePlainComposableIsCalledOnlyFromThePlainSites() {
        for ((file, text) in sources) {
            if (file == PLAIN_COMPOSABLE) continue
            val inSites = PLAIN_SITES.filter { it.file == file }.sumOf { count(block(it), PLAIN_CALL) }
            assertEquals("$file calls QrSymbolImage outside a listed plain site", inSites, count(text, PLAIN_CALL))
        }
    }

    @Test
    fun theRendererIsNamedOnlyByItsViewAndItsOwnPackage() {
        val renderer = Regex("""\bBrandedQr\w*""")
        for ((file, text) in sources) {
            if (file.startsWith("qr/") || file == VIEW) continue
            assertFalse("$file names the branded renderer directly", renderer.containsMatchIn(text))
        }
        for (file in PLAIN_PATH) assertFalse("$file names the branded renderer", "Branded" in sources.getValue(file))
    }

    // The lines after the anchor, up to the first non-blank line indented no deeper than it.
    private fun block(site: Site): String {
        val lines = sources.getValue(site.file).lines()
        val at = lines.indices.filter { lines[it].contains(site.anchor) }
        assertEquals("anchor '${site.anchor}' in ${site.file}", 1, at.size)
        val indent = indentOf(lines[at.single()])
        val body = lines.drop(at.single() + 1).takeWhile { it.isBlank() || indentOf(it) > indent }
        return body.joinToString("\n")
    }

    private fun callsOutsideTheHost(call: String, host: String): Int =
        sources.filterKeys { it != host }.values.sumOf { count(it, call) }

    private fun count(text: String, call: String): Int = Regex(Regex.escape(call)).findAll(text).count()

    private fun indentOf(line: String): Int = line.length - line.trimStart().length

    private fun sourceTree(): File {
        // Unit tests run with the module directory as the working directory; walk up for any runner that does not.
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "app/src/main/java/app/airnox/vault").takeIf { it.isDirectory }
                ?: File(dir, "src/main/java/app/airnox/vault").takeIf { it.isDirectory }
            if (candidate != null) return candidate
            dir = dir.parentFile
        }
        error("no main source tree found from ${File(".").absolutePath}")
    }

    private companion object {
        const val BRANDED_CALL = "BrandedQrView("
        const val PLAIN_CALL = "QrSymbolImage("
        const val VIEW = "ui/components/BrandedQrView.kt"
        const val PLAIN_COMPOSABLE = "ui/components/QrSymbolImage.kt"

        // The plain path a carousel frame takes: the frame source, its pixels and its composable.
        val PLAIN_PATH = listOf("transport/QrCarousel.kt", "transport/QrRaster.kt", PLAIN_COMPOSABLE)

        // The receive address: the one code another phone's camera reads, placed by the address detail's layout.
        const val BRANDED_LAYOUT = "screen_address_detail.xml"
        const val BRANDED_VIEW = "app.airnox.vault.ui.components.BrandedQrView"

        // The hello card and the session's answer cards (hello, pair-me): still codes the desktop's webcam reads.
        val HELLO = Site("ui/scan/ScanDesktopFlow.kt", "is ScanDesktopController.Stage.Showing ->")
        val ANSWERS = Site("ui/session/SessionResponderFlow.kt", "private fun QrAnswerSymbol(")
        val STILL_PLAIN_ENCODES = mapOf(
            HELLO to "SapQrCodec.encodeText(stage.helloUri, SessionParams.QR_ECC)",
            ANSWERS to "SapQrCodec.encodeText(uri, SessionParams.QR_ECC)",
        )

        // Every code the desktop's webcam reads: the two above, the pairing carousel and the session reply carousel.
        val PLAIN_SITES = listOf(
            HELLO,
            ANSWERS,
            Site("ui/pairing/PairingScreens.kt", "if (symbol != null) {"),
            Site("ui/session/SessionResponderFlow.kt", "running.symbol?.let {"),
        )
    }
}
