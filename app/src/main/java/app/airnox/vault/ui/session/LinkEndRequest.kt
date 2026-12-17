package app.airnox.vault.ui.session

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/** A request to END the live desktop link from a screen that does not hold it. */
object LinkEndRequest {

    /** How many times a user has asked for the live link to end. Never reset. */
    var requests by mutableStateOf(0)
        private set

    /** The user asked. Whether anything is listening — or whether there is a link at all — is not decided here. */
    fun request() {
        requests++
    }
}

/** Acts on a [LinkEndRequest] while this composition owns a live link. The request is consumed whether or not it
 * is acted on, so it cannot end the next connection. */
@Composable
internal fun OnLinkEndRequested(centralConnected: Boolean, onEndLink: () -> Unit) {
    val asked = LinkEndRequest.requests
    // Deliberately un-keyed: the controller is rebuilt far more often than this screen is, and "has this
    // request been handled" must survive the rebuild rather than be reset by it.
    var seen by remember { mutableStateOf(asked) }
    // Keyed on the LINK as well as the count, and that is what makes the line below load-bearing rather than
    // decorative: the effect captures [centralConnected], so it must restart when it changes or it would go on
    // holding a value that is no longer true.
    LaunchedEffect(asked, centralConnected) {
        if (asked == seen) return@LaunchedEffect
        seen = asked
        if (centralConnected) onEndLink()
    }
}
