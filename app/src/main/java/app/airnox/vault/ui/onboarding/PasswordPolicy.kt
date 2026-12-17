package app.airnox.vault.ui.onboarding

import androidx.annotation.StringRes
import app.airnox.vault.R
import app.airnox.vault.text.UiMessage
import java.text.BreakIterator
import java.text.CharacterIterator

/** How strong a password is, in the four steps the meter shows. */
enum class PasswordLevel { WEAK, FAIR, GOOD, STRONG }

/** The verdict on one password: how many of the meter's four segments to light, which step that is, and every rule
 * it currently breaks — in the user's words, because a meter that only changes colour says "no" without saying
 * what to do about it. */
/** One objection, as the message to show, carrying the threshold its sentence names. The number is not decoration:
 * "use at least 8 characters" is actionable and "your password is too short" is not, and it must come from the
 * constant the rule actually checked rather than be typed twice. */
data class PasswordProblem(val message: UiMessage)

data class PasswordVerdict(
    /** 0..4 — the number of lit meter segments. */
    val score: Int,
    val level: PasswordLevel,
    val problems: List<PasswordProblem>,
) {
    /** Whether this password meets the RECOMMENDATION — Fair or better, with no rule broken. Deliberately not
     * called "acceptable": whether onboarding may continue is a separate question, answered by
     * [PasswordPolicy.canContinue], which requires this only while [PasswordPolicy.STRENGTH_IS_ENFORCED]. */
    val meetsRecommendation: Boolean get() = level >= PasswordLevel.FAIR
}

/** The app password's strength rules: the password is all that stands between a stolen phone and its seeds.
 * [canContinue] takes one of at least [MIN_LENGTH] graphemes, retyped correctly, that meets the recommendation. */
object PasswordPolicy {
    /** Whether a weak password blocks onboarding (true) or is only advised against (false). A release must ship it
     * true. */
    const val STRENGTH_IS_ENFORCED = true

    /** Nothing shorter is a candidate at all. Counted in GRAPHEMES — see [graphemeEnds]. */
    const val MIN_LENGTH = 8

    /** The length at which two character classes are enough to reach FAIR. */
    const val COMFORTABLE_LENGTH = 12

    /** The length that reaches GOOD on its own, and STRONG with variety. */
    const val LONG_LENGTH = 16

    /** The length at which the character-class rule stops applying: a long passphrase of lower-case words is
     * strong. */
    const val PASSPHRASE_LENGTH = 20

    /** Three of the same character in a row is refused ("aaa"). */
    const val IDENTICAL_RUN_LIMIT = 3

    /** How many of lower / upper / digit / symbol must appear. */
    const val MIN_CLASSES = 2

    /** How much variety counts as varied, for the scoring table. */
    private const val VARIED_CLASSES = 3

    /** Whether onboarding may continue with this [password] and [confirmation]. [enforceStrength] defaults to the
     * shipping setting; only tests pass it explicitly. */
    fun canContinue(
        password: CharSequence,
        confirmation: CharSequence,
        enforceStrength: Boolean = STRENGTH_IS_ENFORCED,
    ): Boolean {
        // Whitespace only is not a weak password, it is a trap. The seal path reads a BLANK draft password as "use
        // the session password", of which there is none on first run, so the user dead-ends on "Couldn't secure the
        // wallet" — AFTER writing down a recovery phrase — with a retry that fails identically forever.
        if (password.isBlank()) return false
        if (graphemeEnds(password).size < MIN_LENGTH) return false
        if (!password.contentEquals(confirmation)) return false
        return !enforceStrength || evaluate(password).meetsRecommendation
    }

    /** The one line under a typed password below the recommendation, or null when it meets it. While
     * [enforceStrength] it is the refusal: pointing at the faults the meter lists, or asking for length and
     * variety when it lists none (short of the score alone, as eight characters of two kinds are). */
    @StringRes
    fun belowRecommendationLine(verdict: PasswordVerdict, enforceStrength: Boolean = STRENGTH_IS_ENFORCED): Int? = when {
        verdict.meetsRecommendation -> null
        !enforceStrength -> R.string.onboarding_password_advisory
        verdict.problems.isEmpty() -> R.string.onboarding_password_refused_plain
        else -> R.string.onboarding_password_refused
    }

    /** The verdict for [password]. No copy of it is made, so that a caller who holds it as characters can wipe it.
     * An EMPTY password gets no problems listed. */
    fun evaluate(password: CharSequence): PasswordVerdict {
        if (password.isEmpty()) return PasswordVerdict(0, PasswordLevel.WEAK, emptyList())

        val ends = graphemeEnds(password)
        val length = ends.size
        val classes = classesIn(password)
        val problems = buildList {
            if (length < MIN_LENGTH) {
                add(PasswordProblem(UiMessage.counted(R.plurals.onboarding_policy_min_length, MIN_LENGTH)))
            }
            if (classes < MIN_CLASSES && length < PASSPHRASE_LENGTH) {
                add(PasswordProblem(UiMessage.of(R.string.onboarding_policy_classes, MIN_CLASSES)))
            }
            if (longestIdenticalRun(password, ends) >= IDENTICAL_RUN_LIMIT) {
                add(PasswordProblem(UiMessage.counted(R.plurals.onboarding_policy_identical_run, IDENTICAL_RUN_LIMIT)))
            }
        }

        // A broken rule is not a weak password, it is a refused one: no length and no variety buys its
        // way past an identical run or a single character class, so the score stays at the floor while any holds.
        if (problems.isNotEmpty()) return PasswordVerdict(0, PasswordLevel.WEAK, problems)

        val long = length >= LONG_LENGTH
        val comfortable = length >= COMFORTABLE_LENGTH
        val varied = classes >= VARIED_CLASSES
        val score = when {
            long && varied -> 4
            long || (comfortable && varied) -> 3
            comfortable || varied -> 2
            else -> 1
        }
        return PasswordVerdict(score, levelOf(score), problems)
    }

    /** The meter's step for a score. Two segments is where the RECOMMENDATION is met. */
    fun levelOf(score: Int): PasswordLevel = when {
        score >= 4 -> PasswordLevel.STRONG
        score == 3 -> PasswordLevel.GOOD
        score == 2 -> PasswordLevel.FAIR
        else -> PasswordLevel.WEAK
    }

    /** The password as the user sees it: where each grapheme cluster ends. Counted in code units, four emoji would
     * pass for eight characters, and repeated accented letters would not look repeated. */
    private fun graphemeEnds(text: CharSequence): List<Int> {
        val boundaries = BreakIterator.getCharacterInstance()
        boundaries.setText(CharsIterator(text))
        boundaries.first()
        return generateSequence { boundaries.next().takeIf { it != BreakIterator.DONE } }.toList()
    }

    private fun classesIn(password: CharSequence): Int = listOf(
        { c: Char -> c in 'a'..'z' },
        { c: Char -> c in 'A'..'Z' },
        { c: Char -> c in '0'..'9' },
        { c: Char -> c !in 'a'..'z' && c !in 'A'..'Z' && c !in '0'..'9' },
    ).count { predicate -> password.any(predicate) }

    private fun longestIdenticalRun(text: CharSequence, ends: List<Int>): Int {
        var best = if (ends.isEmpty()) 0 else 1
        var run = 1
        for (i in 1 until ends.size) {
            val start = if (i == 1) 0 else ends[i - 2]
            val length = ends[i - 1] - start
            val same = ends[i] - ends[i - 1] == length && (0 until length).all { text[start + it] == text[ends[i - 1] + it] }
            run = if (same) run + 1 else 1
            if (run > best) best = run
        }
        return best
    }
}

/** [text] as a [BreakIterator] reads it, with no copy made: the stock iterator takes only a String. */
private class CharsIterator(private val text: CharSequence, private var at: Int = 0) : CharacterIterator {
    override fun first(): Char = setIndex(0)
    override fun last(): Char = setIndex(maxOf(0, text.length - 1))
    override fun current(): Char = if (at < text.length) text[at] else CharacterIterator.DONE
    override fun next(): Char = setIndex(minOf(at + 1, text.length))
    override fun previous(): Char = if (at == 0) CharacterIterator.DONE else setIndex(at - 1)
    override fun setIndex(position: Int): Char {
        require(position in 0..text.length) { "no such position" }
        at = position
        return current()
    }
    override fun getBeginIndex(): Int = 0
    override fun getEndIndex(): Int = text.length
    override fun getIndex(): Int = at
    override fun clone(): Any = CharsIterator(text, at)
}
