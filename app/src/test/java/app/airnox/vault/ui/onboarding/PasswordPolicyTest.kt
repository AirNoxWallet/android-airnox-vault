package app.airnox.vault.ui.onboarding

import app.airnox.vault.R
import app.airnox.vault.text.UiMessage
import java.nio.CharBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The password rules, which are the only thing standing between a stolen phone and the seeds on it. Where a case
 * exists to pin an exact score it says why. */
class PasswordPolicyTest {

    // Which rule an objection is: the resource its message reads, a string or (for a counted one) a plural.
    private val PasswordProblem.text: Int
        get() = when (val m = message) {
            is UiMessage.Words -> m.id
            is UiMessage.Counted -> m.id
            is UiMessage.Verbatim -> 0
        }

    private fun verdict(password: String) = PasswordPolicy.evaluate(password)

    @Test
    fun `an untouched field is not scolded`() {
        val v = verdict("")
        assertTrue("an empty field has nothing wrong with it yet", v.problems.isEmpty())
        assertFalse("and it certainly is not recommended", v.meetsRecommendation)
        assertEquals(0, v.score)
        assertEquals(PasswordLevel.WEAK, v.level)
    }

    @Test
    fun `too short is refused and says so`() {
        val v = verdict("Ab3!x")
        assertFalse(v.meetsRecommendation)
        assertTrue(
            "the length problem must be stated: $v",
            v.problems.any { it.text == R.plurals.onboarding_policy_min_length },
        )
    }

    @Test
    fun `one character class is refused right up to the passphrase length`() {
        // Nineteen lower-case letters: still short enough that variety is the only thing it could have
        // had. The exemption above it is deliberate and tested separately; this is its lower edge, so
        // both sides are pinned and the constant cannot drift unnoticed.
        val short = "qzmbvkxpwjdrhsgltny".take(PasswordPolicy.PASSPHRASE_LENGTH - 1)
        val v = verdict(short)
        assertFalse("a short single-class password is not recommended: $v", v.meetsRecommendation)
        assertEquals(0, v.score)
        assertTrue(v.problems.any { it.text == R.string.onboarding_policy_classes })
    }

    @Test
    fun `three of the same character in a row is refused`() {
        val v = verdict("Passsword12")
        assertFalse(v.meetsRecommendation)
        assertTrue(v.problems.any { it.text == R.plurals.onboarding_policy_identical_run })
        // And two in a row is fine — the rule is about three.
        assertTrue("two in a row is ordinary", verdict("Passwordd12").meetsRecommendation)
    }

    @Test
    fun `a digit run and a repeated unit break no rule`() {
        // Neither shape is a rule: these two are judged on their length and variety alone.
        listOf("Wm!q1234x", "Ab1!Ab1!Ab1!").forEach { password ->
            val v = verdict(password)
            assertTrue("no rule problem expected for <$password>: ${v.problems}", v.problems.isEmpty())
            assertTrue("and the score is not pinned to the floor: $v", v.meetsRecommendation)
        }
    }

    @Test
    fun `the enforced length rule counts what the user sees, not UTF-16 units`() {
        // Four emoji are eight code units. The length rule counts graphemes, so a four-character password must not
        // pass it.
        assertFalse("four emoji is a four-character password", PasswordPolicy.canContinue("\uD83D\uDE00".repeat(4), "\uD83D\uDE00".repeat(4)))
        assertTrue(
            "the length problem must be stated for it too",
            verdict("\uD83D\uDE00".repeat(4)).problems.any { it.text == R.plurals.onboarding_policy_min_length },
        )
        // A base with a combining mark is two units per visible letter: six of them must not pass the length rule or
        // the identical-run rule.
        val accented = "e\u0301".repeat(6) + "1A"
        assertTrue(
            "six of the same letter in a row must be seen: ${verdict(accented).problems}",
            verdict(accented).problems.any { it.text == R.plurals.onboarding_policy_identical_run },
        )
    }

    @Test
    fun `a long passphrase is not refused for having one character class`() {
        // Twenty-five lower-case characters carry their entropy in length. Refusing them for "one
        // character class" applied the variety rule where its reasoning does not hold.
        val passphrase = "correcthorsebatterystaple"
        assertTrue(
            "a 25-character passphrase must not be refused for variety: ${verdict(passphrase).problems}",
            verdict(passphrase).problems.none { it.text == R.string.onboarding_policy_classes },
        )
        assertTrue(verdict(passphrase).meetsRecommendation)
        // And the exemption is about LENGTH, not about being lower case: nineteen is still short.
        assertTrue(verdict("correcthorsebatter").problems.any { it.text == R.string.onboarding_policy_classes })
    }

    @Test
    fun `a broken rule pins the score to the floor`() {
        // Long, four classes, otherwise excellent, and it contains "111". No amount of the rest buys
        // past a rule, because the run is the part an attacker guesses.
        val v = verdict("Tr0ub4dor&111XyZq")
        assertEquals(listOf(R.plurals.onboarding_policy_identical_run), v.problems.map { it.text })
        assertEquals("a rule-breaker scores zero, not 'nearly good'", 0, v.score)
        assertEquals(PasswordLevel.WEAK, v.level)
        assertFalse(v.meetsRecommendation)
    }

    @Test
    fun `every problem is reported at once, not one at a time`() {
        // Short, one class, three in a row: a user fixing these one per attempt is a user who gives up.
        val v = verdict("aaabc")
        assertTrue("expected several problems, got ${v.problems}", v.problems.size >= 3)
    }

    @Test
    fun `the minimum length is still eight, but eight of one kind is not enough`() {
        // Both halves of the rule the KDoc states, because they are easy to read as contradicting.
        assertFalse("eight lower-case letters meets the floor and not the gate", verdict("qzmbvkxp").meetsRecommendation)
        assertTrue("eight characters with three classes gets through", verdict("qzmB7kxp").meetsRecommendation)
        assertTrue("or twelve with two", verdict("qzmbvkxpwjdR").meetsRecommendation)
    }

    @Test
    fun `variety and length climb the meter, and four is reachable`() {
        val plain = verdict("qzmbvkxpwjdR") // 12, two classes
        val varied = verdict("qzmB7kxpwjdR") // 12, three classes
        val long = verdict("qzmB7kxpwjdRhsgL") // 16, three classes
        assertEquals(PasswordLevel.FAIR, plain.level)
        assertEquals(PasswordLevel.GOOD, varied.level)
        assertEquals(PasswordLevel.STRONG, long.level)
        assertEquals("the meter has four segments and all four must be reachable", 4, long.score)
    }

    @Test
    fun `nine digits are advised against and refused by the enforced gate`() {
        // Nine digits are one character class, and that is the one rule this password breaks. A new password cannot
        // be so; one set earlier still unlocks, since the gate judges a password only when it is set.
        val v = verdict("471471471")
        assertFalse("the advice must still call it out", v.meetsRecommendation)
        assertEquals(PasswordLevel.WEAK, v.level)
        assertEquals("one character class and nothing else: ${v.problems}", listOf(R.string.onboarding_policy_classes), v.problems.map { it.text })
        assertFalse("the enforced gate must refuse it", PasswordPolicy.canContinue("471471471", "471471471"))
    }

    // ── the gate, in both settings ─────────────────────────────────────────────────────────────────

    @Test
    fun `the shipping gate enforces strength on top of the floor`() {
        assertTrue("a release ships with strength enforced", PasswordPolicy.STRENGTH_IS_ENFORCED)
        assertFalse(PasswordPolicy.canContinue("aaaaaaaa", "aaaaaaaa"))
        assertFalse(PasswordPolicy.canContinue("12345678", "12345678"))
        // The advisory setting: weak, and through.
        assertTrue(PasswordPolicy.canContinue("aaaaaaaa", "aaaaaaaa", enforceStrength = false))
        // What no setting relaxes: the length floor, and a confirmation that matches. A password that
        // cannot be retyped is not a weak password, it is a wallet nobody can open.
        assertFalse("seven characters is below the floor", PasswordPolicy.canContinue("1234567", "1234567"))
        assertFalse("a mismatch is a typo in a password with no reset", PasswordPolicy.canContinue("aaaaaaaa", "aaaaaaab"))
        assertFalse("an empty confirmation is a mismatch", PasswordPolicy.canContinue("aaaaaaaa", ""))
        assertFalse("an empty password is below the floor", PasswordPolicy.canContinue("", ""))
        // Whitespace only is not a weak password, it is a trap: the seal path reads a BLANK password as
        // "use the session password", of which there is none on first run, so the user dead-ends on
        // "Couldn't secure the wallet" AFTER writing down a recovery phrase, forever.
        assertFalse("eight spaces must not get through", PasswordPolicy.canContinue("        ", "        "))
        assertFalse("nor tabs and newlines", PasswordPolicy.canContinue("\t\n\t\n\t\n\t\n", "\t\n\t\n\t\n\t\n"))
        assertTrue(
            "but a password that merely CONTAINS spaces is fine",
            PasswordPolicy.canContinue("correct horse battery staple", "correct horse battery staple"),
        )
    }

    @Test
    fun `with strength enforced the gate follows the recommendation exactly`() {
        val cases = listOf(
            "aaaaaaaa", "12345678", "471471471", "qzmbvkxp", "qwertyui",
            "qzmB7kxp", "qzmbvkxpwjdR", "qzmB7kxpwjdRhsgL", "Tr0ub4dor&1234XyZq",
        )
        cases.forEach { candidate ->
            val advice = PasswordPolicy.evaluate(candidate).meetsRecommendation
            assertEquals(
                "enforced, the gate must agree with the advice for <$candidate>",
                advice,
                PasswordPolicy.canContinue(candidate, candidate, enforceStrength = true),
            )
        }
        // And the floor still applies on top of it: a recommended-but-short password cannot exist, but a
        // mismatch must still fail even for a strong one.
        assertFalse(
            PasswordPolicy.canContinue("qzmB7kxpwjdRhsgL", "qzmB7kxpwjdRhsgX", enforceStrength = true),
        )
    }

    @Test
    fun `ten characters of three kinds get through the enforced gate`() {
        val password = "471471tkv@"
        assertTrue(
            "the enforced gate refused it: ${PasswordPolicy.evaluate(password)}",
            PasswordPolicy.canContinue(password, password, enforceStrength = true),
        )
    }

    @Test
    fun `the line under a weak password names what fixes it, in each setting`() {
        // Faults listed: the refusal points at them.
        val faulty = verdict("471471471")
        assertEquals(R.string.onboarding_password_refused, PasswordPolicy.belowRecommendationLine(faulty, enforceStrength = true))
        // No fault listed, short of the score alone: eight characters of two kinds need length or a third kind.
        val plain = verdict("mzktRbvx")
        assertTrue("no rule is broken: ${plain.problems}", plain.problems.isEmpty())
        assertFalse(plain.meetsRecommendation)
        assertEquals(R.string.onboarding_password_refused_plain, PasswordPolicy.belowRecommendationLine(plain, enforceStrength = true))
        // Advisory, both get the advice; a password that meets the recommendation gets no line in either setting.
        assertEquals(R.string.onboarding_password_advisory, PasswordPolicy.belowRecommendationLine(faulty, enforceStrength = false))
        assertEquals(R.string.onboarding_password_advisory, PasswordPolicy.belowRecommendationLine(plain, enforceStrength = false))
        val good = verdict("471471tkv@")
        assertEquals(null, PasswordPolicy.belowRecommendationLine(good, enforceStrength = true))
        assertEquals(null, PasswordPolicy.belowRecommendationLine(good, enforceStrength = false))
        // The shipping default is the enforced line.
        assertEquals(R.string.onboarding_password_refused, PasswordPolicy.belowRecommendationLine(faulty))
    }

    @Test
    fun `the meter never reports outside its four segments`() {
        // Anything the screen can be handed, including the shapes that trip several rules at once.
        val candidates = listOf(
            "", "a", "aaaaaaaa", "12345678", "qwertyui", "Password1", "Password1!",
            "correct horse battery staple", "\u0000\u0001\u0002 tab\there", "ПарольСложный1!",
            "a".repeat(500), "Ab1!".repeat(100),
        )
        candidates.forEach { candidate ->
            val v = PasswordPolicy.evaluate(candidate)
            assertTrue("score out of range for ${candidate.take(12)}: ${v.score}", v.score in 0..4)
            assertEquals("level must agree with score", PasswordPolicy.levelOf(v.score), v.level)
            assertEquals(
                "the recommendation must mean FAIR or better",
                v.level >= PasswordLevel.FAIR,
                v.meetsRecommendation,
            )
        }
    }

    @Test
    fun `characters are judged as the same text is`() {
        // Onboarding holds the password as characters it can wipe, and hands them over without making a String.
        val candidates = listOf(
            "", " ", "Ab3!x", "Passsword12", "471471tkv@", "correcthorsebatterystaple", "aab", "baa", "aaa",
            "e\u0301".repeat(6) + "1A", "\uD83D\uDE00".repeat(4), "ee\u0301e", "ПарольСложный1!",
        )
        candidates.forEach { text ->
            val chars = CharBuffer.wrap(text.toCharArray())
            assertEquals("<$text>", PasswordPolicy.evaluate(text), PasswordPolicy.evaluate(chars))
            assertEquals("<$text>", PasswordPolicy.canContinue(text, text), PasswordPolicy.canContinue(chars, text))
            assertFalse("<$text> and one more", PasswordPolicy.canContinue(chars, CharBuffer.wrap("$text!".toCharArray())))
        }
    }

    @Test
    fun `a non-ASCII password is judged on the same rules`() {
        // Cyrillic letters are none of lower, upper or digit as this policy counts them, so they land in
        // the symbol class. That is a deliberate simplification and worth pinning: what must NOT happen
        // is a crash or a free pass.
        val v = verdict("ПарольСложный1!")
        assertTrue("a long mixed non-ASCII password is not refused: $v", v.meetsRecommendation)
        assertTrue(v.problems.isEmpty())
    }
}
