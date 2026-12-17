package app.airnox.vault.ui.components

import android.content.Context
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.widget.Toast
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.motionEventSpy
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.semantics
import app.airnox.vault.R

/** Which touches a decisive control (one whose tap signs, grants, forgets or confirms) drops: a touch the window
 * manager marks as having gone through another app's window, so a tap an overlay steered is never an answer. */
object ObscuredTouch {

    /** Tells the person why a decisive control ignored their touch, once per refused gesture: a short toast,
     * unless a test has put its own function here. */
    @Volatile
    var notice: (Context) -> Unit = { context ->
        Toast.makeText(context, R.string.components_obscured_touch, Toast.LENGTH_SHORT).show()
    }

    /** True when an event with these [MotionEvent] flags must not reach a decisive control on [sdk]: always when
     * another window covered the touch point, and below Android 12 also when one covered part of this window. */
    fun refuses(flags: Int, sdk: Int): Boolean =
        flags and MotionEvent.FLAG_WINDOW_IS_OBSCURED != 0 ||
            (flags and MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED != 0 && sdk < Build.VERSION_CODES.S)

    /** Makes a decisive [view] drop the touches [refuses] names through a touch listener, which takes the view's
     * only listener slot and consumes the rest of a gesture from its first refused event. */
    fun guard(view: View) {
        view.filterTouchesWhenObscured = false
        val gesture = RefusedGesture()
        view.setOnTouchListener { v, event ->
            if (gesture.judge(event)) {
                cancelPress(v, event)
                notice(v.context)
            }
            gesture.refused
        }
    }

    private fun cancelPress(view: View, event: MotionEvent) {
        val cancel = MotionEvent.obtain(event)
        try {
            cancel.action = MotionEvent.ACTION_CANCEL
            view.onTouchEvent(cancel)
        } finally {
            cancel.recycle()
        }
    }
}

/** Set on every control that carries [dropObscuredTouches], so a test can find the ones that do not. */
val DropsObscuredTouches = SemanticsPropertyKey<Boolean>("DropsObscuredTouches")

/** Drops every touch of a gesture from its first refused event ([ObscuredTouch.refuses]) until the gesture ends:
 * the control under it sees a consumed down (no press) or a consumed up (a cancel), and [ObscuredTouch.notice]
 * runs once. */
@OptIn(ExperimentalComposeUiApi::class)
fun Modifier.dropObscuredTouches(): Modifier =
    semantics { this[DropsObscuredTouches] = true }.composed {
        val context = LocalContext.current
        val gesture = remember { RefusedGesture() }
        // The app's one experimental opt-in: no public API but motionEventSpy reads an event's flags.
        motionEventSpy { if (gesture.judge(it)) ObscuredTouch.notice(context) }.pointerInput(gesture) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (gesture.refused) event.changes.forEach { it.consume() }
                }
            }
        }
    }

/** Whether the gesture in progress has had a refused event. Every event of a gesture carries the time of the
 * gesture's first down, so a refusal holds for exactly that gesture, whichever pointer this control sees first. */
private class RefusedGesture {
    private var refusedDownTime: Long? = null
    var refused = false
        private set

    /** Judges [event]; true only for the first refused event of its gesture. */
    fun judge(event: MotionEvent): Boolean {
        refused = event.downTime == refusedDownTime
        if (refused || !ObscuredTouch.refuses(event.flags, Build.VERSION.SDK_INT)) return false
        refusedDownTime = event.downTime
        refused = true
        return true
    }
}
