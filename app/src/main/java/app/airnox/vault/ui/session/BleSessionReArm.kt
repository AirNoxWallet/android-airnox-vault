package app.airnox.vault.ui.session

/** When a live BLE screen rebuilds its responder after Bluetooth was switched off and on. It never throws away a
 * held request or an outcome the user has not read. */
internal object BleSessionReArm {

    /** True when the radio has come back after going away and the screen is free to rebuild. */
    fun afterRadioReturn(
        radioWentOff: Boolean,
        radioOn: Boolean,
        sessionEnded: Boolean,
        holdsUserState: Boolean,
    ): Boolean = radioWentOff && radioOn && !sessionEnded && !holdsUserState

    /** Whether the controller is still holding something the user needs — the [afterRadioReturn] argument of the
     * same name, spelled out so a caller has to name each contributor instead of reaching for whatever looks
     * non-null. */
    fun holdsUserState(
        heldQuestion: Boolean,
        heldFault: Boolean,
        outcomeNotice: Boolean,
        deliveryFailed: Boolean,
    ): Boolean = heldQuestion || heldFault || outcomeNotice || deliveryFailed

    /** Whether an ended session waits again by itself: not after an unpair, and not while an outcome is left to
     * read. */
    fun afterSessionEnd(autoRearm: Boolean, canWaitAgain: Boolean, holdsUserState: Boolean): Boolean =
        autoRearm && canWaitAgain && !holdsUserState

    /** Whether an outcome notice may clear itself after [NOTICE_MS]: only where [autoClear], only while there is
     * one, and never while a question or a fault is held, which a person still has to answer. */
    fun noticeExpires(autoClear: Boolean, outcomeNotice: Boolean, heldQuestionOrFault: Boolean): Boolean =
        autoClear && outcomeNotice && !heldQuestionOrFault

    /** Wait again after an ended session, as [waitsAs] says: the spent endpoint is closed FIRST — it stops its
     * advertisement, abandons anything held and registers the slot release the next start() waits on — and only
     * then is a fresh one built here ([rebuildHere]) or the link handed to the card-free responder ([handOver]). */
    fun waitAgain(waitsAs: WaitAgainAs, close: () -> Unit, rebuildHere: () -> Unit, handOver: () -> Unit) {
        close()
        when (waitsAs) {
            WaitAgainAs.SameShape -> rebuildHere()
            WaitAgainAs.CardFree -> handOver()
        }
    }

    /** How long an ended session shows its ending before advertising again. Long enough to read one
     *  line, short enough that a desktop pressing Sync right after its own restart finds the phone. */
    const val REARM_AFTER_END_MS: Long = 2_500L

    /** How long any outcome notice on the card-free screen stands before [noticeExpires] takes it down: long
     * enough to read a transaction hash off it, short enough that an unattended phone is findable within a bucket. */
    const val NOTICE_MS: Long = 60_000L
}

/** What a session controller holds for a person, read from the CONTENTS of its state objects. */
internal data class HeldFacts(
    val heldQuestion: Boolean,
    val heldFault: Boolean,
    val outcomeNotice: Boolean,
    val deliveryFailed: Boolean,
) {
    /** [BleSessionReArm.holdsUserState] over these facts. */
    val holdsUserState: Boolean
        get() = BleSessionReArm.holdsUserState(heldQuestion, heldFault, outcomeNotice, deliveryFailed)
}
