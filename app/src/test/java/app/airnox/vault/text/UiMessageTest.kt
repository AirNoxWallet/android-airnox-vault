package app.airnox.vault.text

import app.airnox.vault.R
import org.junit.Assert.assertEquals
import org.junit.Test

/** The one rule the type exists for: OUR words and the PLATFORM's words are never confused for each other. */
class UiMessageTest {

    @Test
    fun `a refusal of ours reaches the screen as the sentence it was thrown with`() {
        val refusal = UiMessage.of(R.string.link_locked)

        val shown = UiMessage.ofRefusal(LinkRefused(refusal), R.string.pairing_failed_with, "IOException")

        assertEquals(refusal, shown)
    }

    @Test
    fun `and NOT as the diagnostic its message carries`() {
        // The trap this pins: `LinkRefused.message` is "link refused: Words(id=…)", which is a log line. It
        // reads as a plausible string to anyone writing `t.message ?: fallback`, so the flattening compiles,
        // passes every other test, and shows a user the debugger's view of their own phone.
        val thrown = LinkRefused(UiMessage.of(R.string.link_locked))

        val shown = UiMessage.ofRefusal(thrown, R.string.pairing_failed_with, "IOException")

        assertEquals(
            "the diagnostic must not be what is shown",
            emptyList<UiMessage>(),
            listOf(shown).filterIsInstance<UiMessage.Verbatim>(),
        )
        assertEquals(UiMessage.Words(R.string.link_locked), shown)
    }

    @Test
    fun `a checked throwable from the platform keeps its own words`() {
        val shown = UiMessage.ofRefusal(
            java.io.IOException("No space left on device"), R.string.pairing_failed_with, "unused",
        )

        assertEquals(UiMessage.Verbatim("No space left on device"), shown)
    }

    @Test
    fun `a diagnostic is ours and in English, so our words for the attempt are shown instead`() {
        // The require / check / error family and the JNI bridge's throws are unchecked; an exception class
        // of this app's own is ours whatever its parent. None of their messages was written for a person.
        for (t in listOf(
            IllegalStateException("peer store is not bootstrapped"),
            IllegalArgumentException("token: expected 16 bytes, got 15"),
            RuntimeException("native SAP session open failed"),
            app.airnox.vault.crypto.HardwareEnvelopeLockedException("sap-static KEK invalidated (lock-screen change)"),
        )) {
            assertEquals(
                t.toString(),
                UiMessage.Words(R.string.pairing_failed_with, listOf("unused")),
                UiMessage.ofRefusal(t, R.string.pairing_failed_with, "unused"),
            )
        }
    }

    @Test
    fun `the rule is one rule, whether the fallback is a resource or the bridge's diagnostic`() {
        // A fallback that is not one of our resources goes through the UiMessage overload and is unwrapped the same
        // way.
        val fallback = UiMessage.Verbatim("could not open the pairing")

        assertEquals(
            UiMessage.of(R.string.link_locked), UiMessage.ofRefusal(LinkRefused(UiMessage.of(R.string.link_locked)), fallback),
        )
        assertEquals(fallback, UiMessage.ofRefusal(IllegalStateException(), fallback))
        assertEquals(
            UiMessage.Verbatim("address already in use"),
            UiMessage.ofRefusal(java.net.BindException("address already in use"), fallback),
        )
        assertEquals(fallback, UiMessage.ofRefusal(IllegalStateException("address already in use"), fallback))
    }

    @Test
    fun `a counted message places its count unless it is told what to place`() {
        assertEquals(
            UiMessage.Counted(R.plurals.pairing_wallet_count, 3, listOf(3)),
            UiMessage.counted(R.plurals.pairing_wallet_count, 3),
        )
        assertEquals(
            UiMessage.Counted(R.plurals.onboarding_word_count, 2, listOf(2, 12)),
            UiMessage.counted(R.plurals.onboarding_word_count, 2, 2, 12),
        )
    }

    @Test
    fun `a throwable with nothing to say is named by the fallback, arguments and all`() {
        val shown = UiMessage.ofRefusal(IllegalStateException(), R.string.pairing_failed_with, "IllegalState")

        assertEquals(UiMessage.Words(R.string.pairing_failed_with, listOf("IllegalState")), shown)
    }
}
