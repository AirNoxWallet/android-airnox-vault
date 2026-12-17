package app.airnox.vault.ui.components

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

/** A caption's capitals follow the language of its words, which is what `textAllCaps` does for a view. */
class CaptionCaseTest {

    @Test
    fun `a Turkish caption keeps the dot on its capital i`() {
        assertEquals("ALICI İÇİN", captionCase("alıcı için", Locale.forLanguageTag("tr")))
    }

    @Test
    fun `an English caption takes the plain capital whatever the default locale`() {
        val saved = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr"))
            assertEquals("RECEIVING", captionCase("Receiving", Locale.ENGLISH))
        } finally {
            Locale.setDefault(saved)
        }
    }
}
