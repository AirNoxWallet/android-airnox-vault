package app.airnox.vault.transport

import android.app.KeyguardManager
import android.nfc.cardemulation.HostApduService
import android.os.Bundle
import app.airnox.vault.device.NfcResponderHolder

/** The HCE service of the product AID: it shuttles each command to [NfcResponderHolder] and returns its answer,
 * and owns nothing (Android creates and destroys it per field activation; the link lives in the holder). The
 * keyguard is read on every command, since the operating system's `requireDeviceUnlock` gates only a new SELECT. */
class SapHceService : HostApduService() {

    override fun onCreate() {
        super.onCreate()
        NfcResponderHolder.watchMainThread()
    }

    override fun processCommandApdu(commandApdu: ByteArray, extras: Bundle?): ByteArray {
        val trace = NfcResponderHolder.trace
        val arrived = trace?.arrived() ?: 0L
        val keyguard = getSystemService(KeyguardManager::class.java)
        val answer = NfcResponderHolder.answer(commandApdu, NfcApduGate.keyguardLocked(keyguard?.isKeyguardLocked))
        trace?.answered(arrived, commandApdu, answer)
        return answer
    }

    override fun onDeactivated(reason: Int) {
        val linkLoss = reason == DEACTIVATION_LINK_LOSS
        NfcResponderHolder.trace?.event(if (linkLoss) "deactivated: link loss" else "deactivated: deselected")
        NfcResponderHolder.fieldLost(linkLoss = linkLoss)
    }
}
