package app.airnox.vault.ui.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The saved-state UUID parse fails closed: a corrupted restore must lead to an error screen, neither to a crash
 * on every restore nor to a fixed UUID. */
class ServiceUuidParseTest {

    @Test
    fun aCanonicalDerivedValueSurvivesExactly() {
        assertEquals(
            "642e0d3c-4c29-484d-9800-9a219b15ef69",
            parseServiceUuidOrNull("642e0d3c-4c29-484d-9800-9a219b15ef69").toString(),
        )
    }

    @Test
    fun nothingSavedMeansNothingParsed() {
        assertNull(parseServiceUuidOrNull(null))
    }

    @Test
    fun garbageDegradesInsteadOfThrowing() {
        for (bad in listOf("", "not-a-uuid", "642e0d3c", "642e0d3c-4c29-484d-9800-9a219b15ef69 ")) {
            assertNull(bad, parseServiceUuidOrNull(bad))
        }
    }
}
