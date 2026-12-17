package app.airnox.vault.ui.session

import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import app.airnox.vault.R
import app.airnox.vault.ui.components.HintCard
import app.airnox.vault.ui.components.LowEmphasisButton
import app.airnox.vault.ui.components.PrimaryButton
import app.airnox.vault.ui.theme.Dimens
import kotlinx.coroutines.delay

/** How long a session responder waits for a desktop that says nothing before it offers a way out: a desktop that
 * has removed this phone never answers. */
internal object HandshakeWait {
    /** A desktop that holds the record connects in seconds. */
    const val BLE_TOTAL_MS: Long = 10_000L

    /** From this phone's first answer to a card; a desktop that can place the answer reads it within seconds. */
    const val QR_TOTAL_MS: Long = 20_000L

    /** How often a waiting screen looks at its clock. The offer is decided from the clock, not from ticks. */
    const val TICK_MS: Long = 1_000L

    /** True from the moment the window closes. */
    fun expired(elapsedMs: Long, totalMs: Long): Boolean = elapsedMs >= totalMs

    /** Whether the offer stands: the window has closed, nothing has come from the desktop, and this screen has
     * SOMEWHERE to send the user — a card to pair back into, or (a dropped link) simply away, so it can become
     * findable again. */
    fun offers(elapsedMs: Long, totalMs: Long, progressed: Boolean, canOfferExit: Boolean): Boolean =
        canOfferExit && !progressed && expired(elapsedMs, totalMs)

    /** The pair-again offer itself, hedged on purpose — see the class note. */
    @StringRes
    val DESKTOP_NOT_ANSWERING: Int = R.string.session_desktop_not_answering

    @StringRes
    val PAIR_AGAIN: Int = R.string.session_pair_again

    @StringRes
    val KEEP_WAITING: Int = R.string.session_keep_waiting

    /** What the QR pair-again answer tells the user while the desktop's camera reads it. */
    @StringRes
    val PAIR_AGAIN_HINT: Int = R.string.session_pair_again_hint

    @StringRes
    val STOP_WAITING: Int = R.string.session_stop_waiting

    /** A desktop found this phone, then its link dropped with no goodbye and it has not come back. */
    @StringRes
    val LINK_LOST_NOT_BACK: Int = R.string.session_link_lost_not_back
}

/** A running wait: when it started, and whether the offer is up. */
@Stable
internal class HandshakeWaitState(private val nowMs: () -> Long) {
    var startedAtMs by mutableLongStateOf(nowMs())
        private set

    var offered by mutableStateOf(false)
        internal set

    /** The user chose to wait longer: the offer comes down, and a whole new window starts now. */
    fun keepWaiting() {
        offered = false
        startedAtMs = nowMs()
    }
}

/** The wait for [key] — the thing being waited on, so a new one (a rebuilt controller, a new card) starts a fresh
 * window. [progressed] withdraws the offer and ends the wait; [canOfferExit] false means this screen has nowhere
 * to send the user (neither a card nor a plain way out), and the offer never appears. */
@Composable
internal fun rememberHandshakeWait(
    key: Any?,
    totalMs: Long,
    progressed: Boolean,
    canOfferExit: Boolean,
    nowMs: () -> Long = { SystemClock.elapsedRealtime() },
): HandshakeWaitState {
    val state = remember(key) { HandshakeWaitState(nowMs) }
    LaunchedEffect(state, state.startedAtMs, progressed, canOfferExit, totalMs) {
        if (progressed || !canOfferExit) {
            state.offered = false
            return@LaunchedEffect
        }
        while (!state.offered) {
            if (HandshakeWait.offers(nowMs() - state.startedAtMs, totalMs, progressed, canOfferExit)) {
                state.offered = true
            } else {
                delay(HandshakeWait.TICK_MS)
            }
        }
    }
    return state
}

/** The offer on screen for a screen with a card to hand back to: the hedged sentence and its two ways out. */
@Composable
internal fun PairAgainOffer(onPairAgain: () -> Unit, onKeepWaiting: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Dimens.contentGap),
    ) {
        HintCard(stringResource(HandshakeWait.DESKTOP_NOT_ANSWERING))
        PrimaryButton(stringResource(HandshakeWait.PAIR_AGAIN), onPairAgain)
        LowEmphasisButton(
            stringResource(HandshakeWait.KEEP_WAITING),
            onKeepWaiting,
            Modifier.align(Alignment.CenterHorizontally),
        )
    }
}

/** The offer on screen when there is no card to hand back to: stopping is what re-arms this phone as findable
 * ([ResponderArming] picks it back up the moment the link stands down), so there is no "again" to promise — just a
 * way out, said by [sentence]. */
@Composable
internal fun GiveUpOffer(
    onGiveUp: () -> Unit,
    onKeepWaiting: () -> Unit,
    @StringRes sentence: Int,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Dimens.contentGap),
    ) {
        HintCard(stringResource(sentence))
        PrimaryButton(stringResource(HandshakeWait.STOP_WAITING), onGiveUp)
        LowEmphasisButton(
            stringResource(HandshakeWait.KEEP_WAITING),
            onKeepWaiting,
            Modifier.align(Alignment.CenterHorizontally),
        )
    }
}
