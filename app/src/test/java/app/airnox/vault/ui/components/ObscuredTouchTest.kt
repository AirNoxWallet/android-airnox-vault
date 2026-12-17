package app.airnox.vault.ui.components

import android.view.MotionEvent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which touches a decisive control drops: one under another window always, one beside another window only below
 * Android 12, where nothing hides that window first. */
class ObscuredTouchTest {

    private val full = MotionEvent.FLAG_WINDOW_IS_OBSCURED
    private val partial = MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED
    private val levels = listOf(28, 29, 30, 31, 34, 35)

    @Test
    fun `clean events pass`() {
        levels.forEach { assertFalse("level $it", ObscuredTouch.refuses(0, it)) }
    }

    @Test
    fun `a fully obscured event is refused on every level`() {
        levels.forEach { assertTrue("level $it", ObscuredTouch.refuses(full, it)) }
    }

    @Test
    fun `a partly obscured event is refused below 31`() {
        listOf(28, 29, 30).forEach { assertTrue("level $it", ObscuredTouch.refuses(partial, it)) }
    }

    @Test
    fun `a partly obscured event passes from 31`() {
        listOf(31, 34, 35).forEach { assertFalse("level $it", ObscuredTouch.refuses(partial, it)) }
    }

    @Test
    fun `both flags is refused`() {
        levels.forEach { assertTrue("level $it", ObscuredTouch.refuses(full or partial, it)) }
    }

    @Test
    fun `an unrelated flag does not refuse`() {
        // FLAG_TAINTED and the other high bits say nothing about another window.
        levels.forEach { assertFalse("level $it", ObscuredTouch.refuses(0x80000000.toInt(), it)) }
    }
}
