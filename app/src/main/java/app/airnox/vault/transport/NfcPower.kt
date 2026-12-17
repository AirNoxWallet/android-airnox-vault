package app.airnox.vault.transport

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.nfc.NfcAdapter
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** Whether THIS PHONE can take an NFC card's tap now: no NFC card emulation (no NFC hardware, or NFC without host
 * card emulation), NFC switched off, or on. A point-in-time read of unauthenticated local state, like the
 * Bluetooth radio's readiness: it changes what a screen says and offers, never trust. */
enum class NfcReadiness { ABSENT, OFF, ON }

/** The NFC adapter's state now. NFC without host card emulation reads ABSENT: the card answers only through it. */
fun Context.nfcReadiness(): NfcReadiness {
    if (!packageManager.hasSystemFeature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION)) return NfcReadiness.ABSENT
    val adapter = NfcAdapter.getDefaultAdapter(this) ?: return NfcReadiness.ABSENT
    return if (adapter.isEnabled) NfcReadiness.ON else NfcReadiness.OFF
}

/** NFC's state as a flow: [nfcReadiness] once the receiver is registered, then again on every
 * ACTION_ADAPTER_STATE_CHANGED, so a switch from the quick-settings shade, which does not pause the screen, is
 * seen. */
fun Context.nfcReadinessUpdates(): Flow<NfcReadiness> = callbackFlow {
    val context = applicationContext
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action != NfcAdapter.ACTION_ADAPTER_STATE_CHANGED) return
            trySend(context.nfcReadiness())
        }
    }
    ContextCompat.registerReceiver(
        context,
        receiver,
        IntentFilter(NfcAdapter.ACTION_ADAPTER_STATE_CHANGED),
        // Exported: the NFC service sends this broadcast from its own uid, not the system's, and a receiver that is
        // not exported never hears it. It is a protected broadcast no app can send, and the receiver only re-reads
        // the adapter, so a forged one could change nothing.
        ContextCompat.RECEIVER_EXPORTED,
    )
    // Read AFTER registering, so a switch in the gap between a first read and the registration is not missed.
    trySend(context.nfcReadiness())
    awaitClose { runCatching { context.unregisterReceiver(receiver) } }
}
