package app.airnox.vault.diag

import org.junit.Assert.assertEquals
import org.junit.Test

/** What a release keeps of a warning. */
class LogTest {

    @Test
    fun `no id, key, address or hash is left in a warning`() {
        val ids = listOf(
            "wi:9f3c1a7be04d52689f3c1a7be04d5268", "0x52908400098527886E0F7030069857D2E4169EE7",
            "9f3c1a7be04d52689f3c1a7be04d52689f3c1a7be04d52689f3c1a7be04d5268",
            "bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq", "1BvBMSEYstWetqTFn5Au4m4GFg7xJaNVN2",
            "7EcDhSYGxXyscszYEp35KHN8vvw3svAuLKTzXwCFLtV", "EQDtFpEwcFAEcRe5mLVh2N6C0x-_hJEM7W61_JLnSF74p4q2",
            "QDtFpEwcFAEcRemLVhNCxhJEMWJLnSFpqrst", "550e8400-e29b-41d4-a716-446655440000",
            "AA:BB:CC:DD:EE:FF", "a4:c1:38:0b:7e:21", "9f3c1a7b", "9f3c1a7be0…", "9f3c1a7b...d5268abc",
        )
        for (id in ids) {
            val kept = withoutIds("could not open $id, retrying").removePrefix("could not open ").removeSuffix(", retrying")
            assertEquals(id, "", kept.replace("<id>", "").filter { it.isLetterOrDigit() }.removePrefix("wi"))
        }
    }

    @Test
    fun `the words of a warning stay`() {
        val lines = listOf(
            "could not seal wallet: no memory for Argon2id", "wallet seal auth failed: 13",
            "unlock attempt ledger refused: KeyPermanentlyInvalidatedException",
            "a lock step failed: android.security.KeyStoreException: -62",
            "derive failed for mhda:nt:evm:ct:60:ci:1: IllegalStateException",
            "could not seal wallet: UserNotAuthenticatedException: User not authenticated",
        )
        for (line in lines) assertEquals(line, withoutIds(line))
    }
}
