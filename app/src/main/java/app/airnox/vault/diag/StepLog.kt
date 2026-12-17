package app.airnox.vault.diag

import app.airnox.vault.BuildConfig

/** What a radio, card or signing operation writes as it runs. A line of either kind is fixed words, counts and
 * codes: never a name, an id, an address or a hash, except that a step may carry one, since no release writes it. */
fun interface StepLog {
    /** A step on the way: informational, so only a debug build writes it. */
    operator fun invoke(line: String)

    /** The operation failed for good: a warning, which a release writes too. */
    fun fault(line: String, cause: Throwable? = null) = invoke(faultLine(line, cause, debug = true))
}

/** The app's [StepLog]. The same fault again with no step between them, as a polled endpoint gives, is written once. */
internal class LogcatSteps(
    tag: String,
    private val step: (String) -> Unit = { Log.i(tag, it) },
    private val warning: (String) -> Unit = { Log.w(tag, it) },
) : StepLog {
    @Volatile
    private var lastFault: String? = null

    override fun invoke(line: String) {
        lastFault = null
        step(line)
    }

    override fun fault(line: String, cause: Throwable?) {
        val text = faultLine(line, cause, BuildConfig.DEBUG)
        if (text == lastFault) return
        lastFault = text
        warning(text)
    }
}

/** [line] with what [cause] says of itself: its message in a [debug] build, its type in a release. */
internal fun faultLine(line: String, cause: Throwable?, debug: Boolean): String = when {
    cause == null -> line
    debug -> "$line: ${cause.message}"
    else -> "$line: ${cause.javaClass.simpleName}"
}
