package app.airnox.vault.diag

/** A [StepLog] that keeps the two kinds apart, a fault as a release would write it. */
internal class RecordingSteps : StepLog {
    val steps = mutableListOf<String>()
    val faults = mutableListOf<String>()

    override fun invoke(line: String) {
        steps += line
    }

    override fun fault(line: String, cause: Throwable?) {
        faults += faultLine(line, cause, debug = false)
    }
}
