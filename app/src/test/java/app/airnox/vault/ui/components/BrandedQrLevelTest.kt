package app.airnox.vault.ui.components

import app.airnox.vault.qr.BrandedQr
import app.airnox.vault.transport.QrBacking
import org.junit.Assert.assertEquals
import org.junit.Test

/** The brightness row's three steps reach the branded field one to one: the persisted [QrBacking] picks the same
 * step of the desktop's palette, never the plain path's grey. */
class BrandedQrLevelTest {

    @Test
    fun eachBackingStepPicksItsOwnField() {
        assertEquals(BrandedQr.Level.NORMAL, brandedLevelOf(QrBacking.WHITE))
        assertEquals(BrandedQr.Level.SOFT, brandedLevelOf(QrBacking.SOFT))
        assertEquals(BrandedQr.Level.DIM, brandedLevelOf(QrBacking.DIM))
    }

    @Test
    fun noTwoStepsShareAField() {
        assertEquals(QrBacking.entries.size, QrBacking.entries.map(::brandedLevelOf).toSet().size)
    }
}
