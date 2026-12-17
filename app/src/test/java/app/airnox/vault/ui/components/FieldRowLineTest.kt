package app.airnox.vault.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

/** One string that places a value, split into the label before the value and the words after it. */
class FieldRowLineTest {
    private val slot = FieldRowView.SLOT

    @Test
    fun theLabelIsWhatComesBeforeTheValue() {
        assertEquals("Fee cap:" to "", lineParts("Fee cap: $slot"))
    }

    @Test
    fun aTranslationMayPutWordsAfterTheValueWithItsOwnSpacing() {
        assertEquals("" to " :Wallet", lineParts("$slot :Wallet"))
        assertEquals("Wallet" to " kept", lineParts("Wallet $slot kept"))
        assertEquals("no space added where the line has none", "Wallet" to "kept", lineParts("Wallet${slot}kept"))
    }

    @Test
    fun aLineWithoutTheSlotIsAllLabel() {
        assertEquals("Wallet:" to "", lineParts(" Wallet: "))
    }
}
