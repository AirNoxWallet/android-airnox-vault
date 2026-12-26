package app.airnox.vault.device

import android.os.Looper
import android.os.SystemClock
import app.airnox.vault.BuildConfig
import app.airnox.vault.diag.Log
import app.airnox.vault.diag.LogcatSteps
import app.airnox.vault.transport.HostCardUri
import app.airnox.vault.transport.NfcApduGate
import app.airnox.vault.transport.NfcApduTrace
import app.airnox.vault.transport.NfcCardLink
import app.airnox.vault.transport.NfcIdentity
import app.airnox.vault.transport.SapPairingSession
import app.airnox.vault.transport.SapSession
import app.airnox.vault.transport.SlowDispatchWatch
import app.airnox.vault.ui.session.NfcHeldRequests
import app.airnox.vault.ui.shell.DeviceStatusHolder
import app.airnox.vault.wallet.VaultSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.runBlocking

/** The process-scoped NFC responder: one card and one [NfcResponder] for the life of the process, so a link
 * survives every HCE service instance and every field drop. */
object NfcResponderHolder : NfcPairingArming {
    private const val TAG = "AirNoxNfc"
    private const val TRACE_TAG = "AirNoxNfcTrace"

    /** A main-thread message this long is traced as slow: well under the time a reader waits for an answer. */
    private const val SLOW_MAIN_MESSAGE_US = 50_000L

    /** The per-command timing trace: debug builds only, null in a release (never a payload byte either way). */
    val trace: NfcApduTrace? =
        if (BuildConfig.DEBUG) NfcApduTrace(SystemClock::elapsedRealtimeNanos) { Log.d(TRACE_TAG, it) } else null

    @Volatile
    private var mainWatched = false

    /** What an NFC session holds for a person, and the answer's way back to the link; the host draws it. */
    val held: NfcHeldRequests by lazy {
        NfcHeldRequests(post = { SapDeviceLooperHolder.looper.post(it) }, flush = { responder.holder.flush() })
    }

    private val responder: NfcResponder by lazy {
        val looper = SapDeviceLooperHolder.looper
        NfcResponder(
            NfcCardLink.create(), AppPorts, { looper.post(it) }, { ms, block -> looper.postDelayed(ms, block) },
            LogcatSteps(TAG),
            trace = trace?.let { t -> { line: String -> t.event(line) } },
            heldHost = held,
        )
    }

    /** Whether the app serves the link now; the service reads it on every command. */
    val readiness: NfcApduGate.Readiness get() = responder.readiness

    override fun arm(card: HostCardUri.HostCard, onTraffic: () -> Unit, onEnd: (NfcPairingEnd) -> Unit) =
        responder.arm(card, onTraffic, onEnd)

    override fun disarm() = responder.disarm()

    /** The answer to one command the HCE service received, refusals included. Any thread; never blocks on a session. */
    fun answer(capdu: ByteArray, keyguardLocked: Boolean): ByteArray =
        responder.answer(capdu, NfcCardLink.AID, keyguardLocked) { NfcIdentity.answer(it) }

    /** Serve the link: name this phone to the paired desktops the coordinator reads now. */
    suspend fun arm() = responder.arm()

    /** Stop serving, saying [why] to the next command, and end the link's session. */
    fun disarm(why: NfcApduGate.Readiness) = responder.disarm(why)

    /** The host activity is being destroyed: stop serving unless it is only recreated for a configuration change. */
    fun hostGone(changingConfigurations: Boolean) = responder.hostGone(changingConfigurations)

    /** Debug builds: trace the main thread's slow messages from now on, once per process, so a late HCE answer can
     * be told from a busy main thread. */
    fun watchMainThread() {
        val t = trace ?: return
        if (mainWatched) return
        mainWatched = true
        val watch = SlowDispatchWatch(SystemClock::elapsedRealtimeNanos, SLOW_MAIN_MESSAGE_US) { t.event(it) }
        Looper.getMainLooper().setMessageLogging { watch.onLine(it) }
    }

    /** The field went away. The link and its session stay for the reader's return, within the absence limit. */
    fun fieldLost(linkLoss: Boolean) = responder.fieldLost(linkLoss)

    /** The vault, the coordinator and the single slot, as the responder reaches them. */
    private object AppPorts : NfcResponderPorts {
        override fun appPassword(): CharArray? = VaultSession.appPassword

        override suspend fun roster(): Pair<ByteArray, List<ByteArray>>? {
            val phone = DeviceCoordinatorHolder.identityPublic() ?: return null
            // A cancelled read is not an unreadable roster: it must not disarm the responder as a locked vault does.
            val paired = runCatching { DeviceCoordinatorHolder.pairedPeers().map { it.staticPub } }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull()
            return paired?.let { phone to it }
        }

        override fun slotOccupant(): Any? = SapSessionManagerHolder.manager.occupantNow()

        override fun awaitPendingRelease() {
            // The release before this one is asynchronous; a short wait, as on the BLE drive thread.
            runBlocking { SapSessionManagerHolder.awaitPendingRelease(SlotRelease.DRIVE_THREAD_WAIT_MS) }
        }

        override fun slotBusy(): Boolean = runBlocking { SapSessionManagerHolder.manager.isBusy() }

        override fun openSession(appPassword: CharArray, desktopStatic: ByteArray): NfcEndpoint? {
            val sessions = SapSessionManagerHolder.manager
            val driver = runBlocking {
                sessions.open(
                    appPassword = appPassword,
                    connectedStatic = desktopStatic,
                    transport = SapSession.Transport.NFC,
                    schemaMin = SessionParams.SCHEMA_MIN,
                    schemaMax = SessionParams.SCHEMA_MAX,
                    maxFramePayload = NfcCardLink.FRAME_PAYLOAD,
                    maxMessageSize = SessionParams.MAX_MESSAGE_SIZE,
                )
            } ?: return null
            return NfcSessionEndpoint(
                driver, sessions, release = { SapSessionManagerHolder.releaseAsync(it) },
                onServed = { DeviceStatusHolder.markServed() },
            )
        }

        override fun startPairing(appPassword: CharArray, card: HostCardUri.HostCard): NfcPairingLink? {
            val driver = runBlocking {
                SapSessionManagerHolder.manager.startPairing(
                    appPassword, SapPairingSession.Transport.NFC, NfcCardLink.FRAME_PAYLOAD,
                    SessionParams.MAX_MESSAGE_SIZE, card,
                )
            } ?: return null
            return NfcPairingLink(driver, driver::deliverInbound, driver::takeOutbound)
        }

        override fun openDecoy(appPassword: CharArray): NfcEndpoint = NfcDecoyEndpoint(
            runBlocking {
                DeviceCoordinatorHolder.openDecoySession(
                    appPassword, SapSession.Transport.NFC, SessionParams.SCHEMA_MIN, SessionParams.SCHEMA_MAX,
                    NfcCardLink.FRAME_PAYLOAD, SessionParams.MAX_MESSAGE_SIZE,
                )
            },
        )

        override fun releaseAsync(owned: Any) = SapSessionManagerHolder.releaseAsync(owned)

        override fun releaseAsyncOnHandoff(owner: Deferred<Any?>) = SapSessionManagerHolder.releaseAsyncOnHandoff(owner)
    }
}
