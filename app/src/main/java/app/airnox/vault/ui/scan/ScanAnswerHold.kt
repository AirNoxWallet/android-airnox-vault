package app.airnox.vault.ui.scan

/** The Scan tab's latched answer, kept across a tab switch because a desktop's camera may be reading it. Memory
 * only and no secret: a card's public static and token, and the hello built from them. Main thread. */
class ScanAnswerHold {
    var answer: ScanDesktopController.Stage.Showing? = null
}
