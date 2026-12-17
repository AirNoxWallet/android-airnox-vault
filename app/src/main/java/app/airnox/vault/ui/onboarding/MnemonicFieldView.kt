package app.airnox.vault.ui.onboarding

import android.content.Context
import android.text.Spanned
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.UpdateAppearance
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.ColorInt
import androidx.core.widget.doAfterTextChanged
import app.airnox.vault.R
import app.airnox.vault.crypto.Bip39Wordlist
import app.airnox.vault.crypto.SeedGenerator
import app.airnox.vault.ui.components.ClickLabel
import app.airnox.vault.ui.components.SecretEditText
import com.google.android.material.color.MaterialColors
import com.google.android.material.textfield.TextInputLayout

/** A recovery-phrase field (MnemonicField): the input, the words the [wordlist] offers for the one under the
 * cursor, and how many words are in. A word the list does not hold is underlined and counted, never named. Main
 * thread only. */
class MnemonicFieldView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs, 0, R.style.Widget_AirNox_MnemonicField) {

    val input: SecretEditText
    private val box: TextInputLayout
    private val strip: View
    private val suggestions: LinearLayout
    private val counter: TextView
    private var offered: List<String> = emptyList()

    init {
        LayoutInflater.from(context).inflate(R.layout.view_mnemonic_field, this, true)
        box = findViewById(R.id.mnemonic_box)
        input = findViewById(R.id.mnemonic_input)
        strip = findViewById(R.id.mnemonic_strip)
        suggestions = findViewById(R.id.mnemonic_suggestions)
        counter = findViewById(R.id.mnemonic_counter)
    }

    /** The field's label. */
    var label: CharSequence?
        get() = box.hint
        set(value) {
            box.hint = value
        }

    /** The words offered and checked against; none (the default) offers nothing and marks nothing. */
    var wordlist: Bip39Wordlist? = null
        set(value) {
            field = value
            refresh()
        }

    /** How many words the phrase must have; 0 (the default) for any length a phrase can have. */
    var expectedWords: Int = 0
        set(value) {
            field = value
            refresh()
        }

    var showCounter: Boolean = true
        set(value) {
            field = value
            counter.visibility = if (value) View.VISIBLE else View.GONE
        }

    init {
        val a = context.obtainStyledAttributes(attrs, R.styleable.MnemonicFieldView)
        try {
            label = a.getText(R.styleable.MnemonicFieldView_android_hint)
            if (a.getBoolean(R.styleable.MnemonicFieldView_android_singleLine, false)) input.setSingleLine(true)
            input.minLines = a.getInt(R.styleable.MnemonicFieldView_android_minLines, 1)
            expectedWords = a.getInt(R.styleable.MnemonicFieldView_expectedWords, 0)
            showCounter = a.getBoolean(R.styleable.MnemonicFieldView_showCounter, true)
        } finally {
            a.recycle()
        }
        input.doAfterTextChanged { refresh() }
        input.onCursorMoved = ::refresh
    }

    // One reading of the text and the cursor behind the strip, the marks and the count, so they cannot disagree.
    private fun refresh() {
        val phrase = input.text?.toString().orEmpty()
        val selecting = input.hasSelection()
        val cursor = input.selectionStart
        val typed = if (selecting) "" else MnemonicTokens.wordAt(phrase, cursor)
        val list = wordlist
        // A word that is already a member is finished: a strip that went on offering it would be ignored.
        offer(if (list == null || typed.isEmpty() || list.contains(typed)) emptyList() else list.suggest(typed))
        val unknown = if (list == null) emptyList() else {
            MnemonicTokens.unknownRanges(phrase, if (selecting) -1 else cursor) { list.contains(it) }
        }
        mark(unknown)
        count(MnemonicTokens.words(phrase).size, unknown.size)
    }

    private fun offer(words: List<String>) {
        if (words == offered) return
        offered = words
        suggestions.removeAllViews()
        val inflater = LayoutInflater.from(context)
        for (word in words) {
            val chip = inflater.inflate(R.layout.item_word_suggestion, suggestions, false) as TextView
            chip.text = word
            chip.accessibilityDelegate = ClickLabel(Button::class.java.name) {
                resources.getString(R.string.onboarding_use_word, word)
            }
            chip.setOnClickListener { complete(word) }
            suggestions.addView(chip)
        }
        strip.visibility = if (words.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun complete(word: String) {
        val text = input.text ?: return
        val (completed, caret) = MnemonicTokens.complete(text.toString(), input.selectionStart, word)
        text.replace(0, text.length, completed)
        input.setSelection(caret)
    }

    private fun mark(unknown: List<IntRange>) {
        val text = input.text ?: return
        val marks = text.getSpans(0, text.length, UnknownWord::class.java).sortedBy(text::getSpanStart)
        if (marks.map { text.getSpanStart(it) until text.getSpanEnd(it) } == unknown) return
        marks.forEach(text::removeSpan)
        val danger = MaterialColors.getColor(this, R.attr.anxColorDanger)
        unknown.forEach { text.setSpan(UnknownWord(danger), it.first, it.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
    }

    private fun count(words: Int, unknown: Int) {
        val expected = expectedWords
        counter.text = when {
            expected > 0 && unknown > 0 ->
                resources.getQuantityString(R.plurals.onboarding_word_count_unknown, words, words, expected, unknown)
            expected > 0 -> resources.getQuantityString(R.plurals.onboarding_word_count, words, words, expected)
            unknown > 0 ->
                resources.getQuantityString(R.plurals.onboarding_word_count_any_length_unknown, words, words, unknown)
            else -> resources.getQuantityString(R.plurals.onboarding_word_count_any_length, words, words)
        }
        // Green says the number of words is one a phrase can have; whether the phrase is right, its checksum decides.
        val plausible = if (expected > 0) words == expected else words in BIP39_LENGTHS
        val role = when {
            unknown > 0 -> R.attr.anxColorDanger
            plausible -> R.attr.anxColorSuccess
            else -> R.attr.anxColorTextTertiary
        }
        counter.setTextColor(MaterialColors.getColor(this, role))
    }

    /** The mark on a word the list does not hold: underlined, in [colour]. It changes no letter and no width. */
    internal class UnknownWord(@ColorInt val colour: Int) : CharacterStyle(), UpdateAppearance {
        override fun updateDrawState(paint: TextPaint) {
            paint.color = colour
            paint.isUnderlineText = true
        }
    }

    private companion object {
        /** The word counts a BIP-39 phrase can have, from the enum the core accepts. */
        val BIP39_LENGTHS: Set<Int> = SeedGenerator.Bip39Strength.entries.map { it.words }.toSet()
    }
}
