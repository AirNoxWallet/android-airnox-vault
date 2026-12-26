package app.airnox.vault.wallet

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** Each contact icon's drawable on disk. */
class ContactIconsTest {
    // The unit tests run in the module's directory; the resources sit beside it.
    private fun file(path: String): File =
        listOf(File(path), File("..", path)).firstOrNull { it.exists() } ?: error("not found: $path")

    @Test
    fun `every icon has its drawable`() {
        val drawables = file("app/src/main/res/drawable")
        for (id in CONTACT_ICON_IDS) {
            assertTrue(id, File(drawables, "ic_contact_${id.replace('-', '_')}.xml").isFile)
        }
    }
}
