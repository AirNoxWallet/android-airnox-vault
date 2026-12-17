package app.airnox.vault.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

/** How far a scaffold lowers its body to centre one child: centred when it fits, else as near as fits, else not. */
class CentringTopTest {

    @Test
    fun aBodyThatFitsCentredIsLoweredToPutTheChildAtTheCentre() {
        assertEquals(300, centringTop(viewport = 800, centre = 100, content = 300))
    }

    @Test
    fun aBodyThatFitsOnlyHigherIsLoweredNoFurtherThanItStillFits() {
        assertEquals(100, centringTop(viewport = 800, centre = 100, content = 700))
        assertEquals(0, centringTop(viewport = 800, centre = 100, content = 800))
    }

    @Test
    fun aBodyThatDoesNotFitStartsAtTheTop() {
        assertEquals(0, centringTop(viewport = 400, centre = 100, content = 900))
    }

    @Test
    fun aChildPastTheCentreIsNeverRaisedAboveTheTop() {
        assertEquals(0, centringTop(viewport = 400, centre = 300, content = 350))
    }
}
