package app.airnox.vault.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import androidx.annotation.RequiresApi
import app.airnox.vault.R
import app.airnox.vault.diag.StepLog
import app.airnox.vault.text.UiMessage
import java.util.UUID

/** The device half of the SAP BLE link (Noise Responder): a GATT PERIPHERAL advertising the SAP service and moving
 * layer-1 frames between the desktop central and a SAP endpoint. Every callback is marshalled onto [handler] under
 * [lock] and FENCED: a throw is logged, reported and drops the central. */
@SuppressLint("MissingPermission") // the caller acquires BLUETOOTH_ADVERTISE + BLUETOOTH_CONNECT before start()
class SapGattPeripheral(
    private val context: Context,
    private val listener: Listener,
    // The derived service UUID this window publishes and advertises. Required, with no default: there is no fixed
    // service UUID.
    private val serviceUuid: UUID,
    // Test only: stands in for the notifier, which needs a radio. Null in production.
    private val notifierOverride: BleFrameNotifier? = null,
    // TEST-ONLY advertiser seam, the notifier's mirror: the system advertiser is opaque (it reports a start failure
    // and nothing else), so the keepalive's DOING half — the refusal-path re-arm, the stop-then-start order, the
    // post-stop() cancels — can be observed in a unit test only here.
    private val advertiserOverride: BleAdvertiserPort? = null,
    // TEST-ONLY cadence: the production policy is [ADVERTISE_REARM_MS] (half a minute, a trade the live
    // logs forced — see the constant); a test that must SEE the periodic re-arm passes something short.
    private val rearmIntervalMs: Long = ADVERTISE_REARM_MS,
    // How long an adopted central may take to finish its handshake ([Listener.setupComplete]); a test passes less.
    private val setupDeadlineMs: Long = SETUP_DEADLINE_MS,
    // Every session-touching callback is marshalled onto this handler so the native endpoint is driven from ONE
    // thread — the GATT callbacks arrive on a Bluetooth binder thread, and a screen drives confirm/phase from its
    // own; the desktop serializes the same way on its Qt loop.
    private val handler: Handler = Handler(Looper.getMainLooper()),
    // Told the link's outbound mark after every completion the stack reports for the active central, on [handler]'s
    // thread under the peripheral's lock. A lambda, not a [Listener] method: those take no default body.
    private val onFramesSent: (OutboundMark) -> Unit = {},
    private val log: StepLog = StepLog {},
) {
    interface Listener {
        /** A central connected and the ATT MTU has settled at [mtu]. Return the SAP endpoint to drive — opened for
         * the BLE transport with a chunker budget of [BleProfile.maxFramePayload] of [mtu] — or null to refuse
         * this central (the peripheral disconnects it). */
        fun onCentralReady(mtu: Int): BleFrameSink?

        /** The active central went away (disconnect, refusal, or churn-drop): tear the endpoint down. */
        fun onCentralGone()

        /** A failure the person is told about, in this app's words ([NOT_AVAILABLE], [START_FAILED],
         * [ADVERTISE_FAILED], [SEND_FAILED], [LINK_FAILED]); the stack's own words go to the log. Noise from other
         * nearby devices (a second central, a flooding one) is never reported here. */
        fun onError(message: UiMessage)

        /** Whether the advertisement is on the air, as the stack last reported it: on a start, a re-arm, or a failure. */
        fun onAdvertising(on: Boolean)

        /** A connected device touched the SAP service and is now the one central; [onCentralGone] or a refusal ends it. */
        fun onCentralAttached()

        /** Whether the endpoint this central drives is past its handshake. */
        fun setupComplete(): Boolean

        /** True while this listener cannot choose which desktop to answer as and a [RoutingHint] would tell it.
         * The peripheral then holds the endpoint closed instead of dropping the central. */
        fun needsRoutingHint(): Boolean

        /** The connected central named [desktopStatic] as the identity it will hold in the handshake. */
        fun onRoutingHint(desktopStatic: ByteArray)

        /** The paired desktop a BLIND routing hint ([RoutingHint.BLIND_SIZE] bytes) names, or null when this
         * listener cannot tell: no rendezvous to resolve it under, or no paired desktop wrote it. */
        fun desktopNamedBlind(hint: ByteArray): ByteArray?
    }

    internal companion object {
        /** What [start] reports when it cannot use the radio: no adapter, the adapter OFF, or no LE advertiser. */
        val NOT_AVAILABLE: UiMessage = UiMessage.of(R.string.ble_peripheral_unavailable)

        /** The GATT server or the advertisement could not be started (a stack fault or a revoked permission). */
        val START_FAILED: UiMessage = UiMessage.of(R.string.ble_could_not_start)

        /** The stack refused the advertisement after [start] asked for it: nothing is on the air. */
        val ADVERTISE_FAILED: UiMessage = UiMessage.of(R.string.ble_advertise_failed)

        /** What the endpoint sealed could not be pushed to the central; it stays queued for a later flush. */
        val SEND_FAILED: UiMessage = UiMessage.of(R.string.ble_could_not_send)

        /** Driving the endpoint threw inside a GATT callback: the central was dropped. */
        val LINK_FAILED: UiMessage = UiMessage.of(R.string.ble_link_failed)

        // How long an adopted central has to finish the handshake. The desktop's msg1 follows its subscription within
        // a second or two and a routing hint comes before it, so a central silent this long is not finishing.
        internal const val SETUP_DEADLINE_MS: Long = 15_000L

        private val RX_UUID: UUID = UUID.fromString(BleProfile.RX_UUID)
        private val TX_UUID: UUID = UUID.fromString(BleProfile.TX_UUID)
        private val CONTROL_UUID: UUID = UUID.fromString(BleProfile.CONTROL_UUID)
        private val HINT_UUID: UUID = UUID.fromString(BleProfile.HINT_UUID)

        // The Client Characteristic Configuration Descriptor — the central writes it to enable TX notifications.
        private val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        // How often an OPEN AND UNOCCUPIED peripheral puts its advertisement back on the air.
        private const val ADVERTISE_REARM_MS: Long = 30_000L
    }

    private val lock = Any()

    // WHILE OPEN AND UNOCCUPIED, THE ADVERTISEMENT IS RE-ARMED. A connectable advertisement is consumed by the link
    // it invites and Android announces that to nobody, so "started advertising" is not a state the app can hold —
    // only an invariant it can keep.
    private val keepalive = AdvertiseKeepalive(rearmIntervalMs) { SystemClock.uptimeMillis() }
    private val keepaliveTick = Runnable { onKeepaliveTick() }

    // The adopted central's setup deadline; posted at adoption, removed with the connection.
    private val setupCheck = Runnable { fencedNow("setup deadline") { onSetupDeadlineLocked() } }

    private var server: BluetoothGattServer? = null
    private var txCharacteristic: BluetoothGattCharacteristic? = null

    // Which server a GATT callback came from: every start(), before it opens its server, and every stop() move
    // it, and [fenced] drops a callback posted under another value. Written under lock, read on the binder thread.
    @Volatile private var openEpoch = 0L
    // Set by stop(), cleared by a successful start(): a closed peripheral serves no callback. A peripheral
    // never started is not closed (guarded by lock).
    private var closed = false

    // Connected devices not adopted as the central, by address, with the MTU each settled (guarded by lock).
    private val unadopted = HashMap<String, Int>()

    // Per-connection state (guarded by lock).
    private var central: BluetoothDevice? = null
    private var currentMtu = BleProfile.ATT_DEFAULT_MTU
    private var notificationsEnabled = false
    private var pump: BleFramePump? = null
    // ONE routing hint per connection. A second write is dropped: the first one decided which record this
    // phone answers as, and letting a later write move that would make the choice the LAST writer's rather
    // than the connecting desktop's.
    private var routingHintTaken = false
    // When the adopted central last wrote to the service, the desktop's CONTROL keepalive included: what tells a
    // silent link from a live one ([lastInboundAtMs]). SystemClock.elapsedRealtime; 0 before any write.
    @Volatile private var lastInboundAt = 0L

    private val manager: BluetoothManager? =
        context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager

    // The one object the advertisement goes through: the test seam when handed one, else the adapter's own
    // LE advertiser (null on a stack without peripheral-role support, which isAvailable() names).
    private val advertiser: BleAdvertiserPort? =
        advertiserOverride ?: manager?.adapter?.bluetoothLeAdvertiser?.let(::SystemAdvertiser)

    /** Whether this device can be a BLE peripheral at all. False means the user has to be steered to QR. */
    fun isAvailable(): Boolean {
        val adapter = manager?.adapter ?: return false
        return adapter.isEnabled && advertiser != null
    }

    /** Open the GATT server, publish the SAP service, and start advertising the service UUID. */
    fun start(): Boolean = synchronized(lock) {
        if (!isAvailable()) {
            log.fault("SapGattPeripheral: the radio is off or cannot advertise")
            listener.onError(NOT_AVAILABLE)
            return false
        }
        val mgr = manager ?: run {
            // isAvailable() covers this today, but a silent false leaves the screen saying "Starting
            // Bluetooth…" with nothing to explain it.
            listener.onError(NOT_AVAILABLE)
            return false
        }
        // Every call below goes to the Bluetooth stack and can throw: a permission can be revoked at any moment, and
        // the stack can restart. It must not escape, because it would end the drive thread and the app with it.
        openEpoch++
        return try {
            val gattServer = mgr.openGattServer(context, serverCallback)
            if (gattServer == null) {
                log.fault("SapGattPeripheral: could not open the GATT server")
                listener.onError(START_FAILED)
                return false
            }
            val service = buildService()
            gattServer.addService(service)
            server = gattServer
            // The only write of this field, under the lock.
            txCharacteristic = service.getCharacteristic(TX_UUID)
            advertiser?.startAdvertising(advertiseSettings(), advertiseData(), advertiseCallback)
            keepalive.opened()
            scheduleKeepaliveLocked()
            // The UUID is in the line so that a change of the advertised one can be seen in a debug log.
            log("SapGattPeripheral: started (advertising the SAP service $serviceUuid)")
            closed = false
            true
        } catch (t: Throwable) {
            log.fault("SapGattPeripheral: start failed", t)
            runCatching { server?.close() }
            server = null
            txCharacteristic = null
            listener.onError(START_FAILED)
            false
        }
    }

    /** Stop advertising, drop any central, and close the GATT server. Safe to call more than once. */
    fun stop() = synchronized(lock) {
        // The keepalive goes FIRST and its pending post is dropped: a runnable left on the drive thread would
        // both outlive the peripheral it re-arms and keep that thread from joining (phone health F).
        keepalive.closed()
        handler.removeCallbacks(keepaliveTick)
        // Same binder-throw exposure as start(), and this one runs from a screen's disposal: an escaping
        // SecurityException there would crash the app on the way OUT of a perfectly good session.
        runCatching { advertiser?.stopAdvertising(advertiseCallback) }
        val dev = central
        val srv = server
        runCatching { if (dev != null && srv != null) srv.cancelConnection(dev) }
        runCatching { srv?.close() }
        server = null
        txCharacteristic = null
        openEpoch++
        closed = true
        unadopted.clear()
        resetConnectionLocked()
        log("SapGattPeripheral: stopped")
    }

    // ---- GATT service definition ------------------------------------------------------------------------

    // Pure: it only builds the service definition, so a test can read it without a radio.
    internal fun buildService(): BluetoothGattService {
        val service = BluetoothGattService(serviceUuid, BluetoothGattService.SERVICE_TYPE_PRIMARY)

        val rx = BluetoothGattCharacteristic(
            RX_UUID,
            BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            // Unencrypted, no bonding required BY DESIGN: SAP trusts the transport for nothing, so there is no
            // Just-Works pairing-downgrade surface. The Noise layer above authenticates everything.
            BluetoothGattCharacteristic.PERMISSION_WRITE,
        )

        val tx = BluetoothGattCharacteristic(
            TX_UUID,
            BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ,
        ).apply {
            addDescriptor(
                BluetoothGattDescriptor(
                    CCCD_UUID,
                    BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE,
                ),
            )
        }

        // CONTROL carries transport signalling only (keepalive, flow), never session, handshake or identity state;
        // this driver reads nothing from it. The PROPERTY is the negotiation, as for HINT: a desktop probes only a
        // characteristic that advertises Write.
        val control = BluetoothGattCharacteristic(
            CONTROL_UUID,
            BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE or
                BluetoothGattCharacteristic.PROPERTY_WRITE,
            BluetoothGattCharacteristic.PERMISSION_WRITE,
        )

        // Takes one routing hint per connection, before the handshake: which desktop is calling. What lands here must
        // never reach the protocol's frames.
        val hint = BluetoothGattCharacteristic(
            HINT_UUID,
            BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE,
        )

        service.addCharacteristic(rx)
        service.addCharacteristic(tx)
        service.addCharacteristic(control)
        service.addCharacteristic(hint)
        return service
    }

    /** The advertising radio settings. The low power shrinks when and how far the advertisement is heard, but it
     * is not a confidentiality control. */
    internal fun advertiseSettings(): AdvertiseSettings =
        AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_POWER)
            .setConnectable(true)
            .setTimeout(0)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_LOW)
            .build()

    // The advertisement carries the service UUID and nothing else: no wallet or identity data.
    internal fun advertiseData(): AdvertiseData =
        AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .addServiceUuid(ParcelUuid(serviceUuid))
            .build()

    // The stack answers on the MAIN looper; both answers move to [handler] like every other callback. One that lands
    // after [stop] (no server) reports nothing: the peripheral it was about is gone.
    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            fenced("advertise started") { if (server != null) listener.onAdvertising(true) }
        }

        override fun onStartFailure(errorCode: Int) {
            fenced("advertise failed") {
                log.fault("SapGattPeripheral: advertising failed to start (code $errorCode)")
                if (server != null) {
                    listener.onAdvertising(false)
                    listener.onError(ADVERTISE_FAILED)
                }
            }
        }
    }

    // ---- The notify path handed to BleFramePump ---------------------------------------------------------

    private val notifier = object : BleFrameNotifier {
        override fun notifyFrame(frame: ByteArray): Boolean {
            val srv = server ?: return false
            val tx = txCharacteristic ?: return false
            val dev = central ?: return false
            if (!notificationsEnabled) return false // the central has not written the CCCD yet
            return sendNotification(srv, dev, tx, frame)
        }
    }

    private fun sendNotification(
        srv: BluetoothGattServer,
        dev: BluetoothDevice,
        tx: BluetoothGattCharacteristic,
        frame: ByteArray,
    ): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // From API 33 the value is a parameter and the call reports acceptance with a status code.
            srv.notifyCharacteristicChanged(dev, tx, false, frame) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            run {
                tx.value = frame
                srv.notifyCharacteristicChanged(dev, tx, false)
            }
        }

    /** Pushes whatever the endpoint sealed since the last inbound write; false means nothing was sent. It blocks,
     * so call it on the drive thread. It never throws, so the caller can say that the answer has not left the
     * phone. */
    fun serviceOutbound(): Boolean = serviceOutboundMarked() != null

    /** When the adopted central last wrote anything to the service, on SystemClock.elapsedRealtime; 0 before any. */
    fun lastInboundAtMs(): Long = lastInboundAt

    /** [serviceOutbound], returning the link's [OutboundMark] after the drive, or null where that returns false. */
    fun serviceOutboundMarked(): OutboundMark? = synchronized(lock) {
        val p = pump ?: return@synchronized null
        try {
            p.serviceOutbound()
        } catch (t: Throwable) {
            // The throw happens inside the sink's pump, BEFORE the outbound frames are drained — so what was
            // sealed is still queued and a later flush can still carry it. Reported, never swallowed.
            log.fault("SapGattPeripheral: outbound service failed", t)
            listener.onError(SEND_FAILED)
            null
        }
    }

    // ---- Read answers: an unanswered read stalls the central ----

    /** What a read of characteristic [uuid] answers, or null when nothing may be read from it. */
    internal fun characteristicReadValue(uuid: UUID): ByteArray? = when (uuid) {
        // TX carries frames by NOTIFICATION and holds no value of its own. An empty read is the honest
        // answer for an attribute the service says is readable; refusing it would contradict the profile.
        TX_UUID -> ByteArray(0)
        // RX and CONTROL are write-only by declaration, so the stack refuses a read before it reaches us.
        // Answering null keeps that true if a permission is ever widened without a handler to match.
        else -> null
    }

    /** What a read of descriptor [uuid] answers under the current notify state, or null to refuse. */
    internal fun descriptorReadValue(uuid: UUID, enabled: Boolean): ByteArray? = when (uuid) {
        CCCD_UUID ->
            if (enabled) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            else BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
        else -> null
    }

    /** The status a write request is answered with. A PREPARED (long) write is refused: no attribute here takes
     * one, and a chunk is not a frame, a hint or a CCCD value, so it reaches none of them. */
    internal fun writeAnswerStatus(preparedWrite: Boolean): Int =
        if (preparedWrite) BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED else BluetoothGatt.GATT_SUCCESS

    /** Put a read answer on the wire, honouring the long-read offset. Caller holds [lock]. */
    private fun answerReadLocked(device: BluetoothDevice, requestId: Int, offset: Int, value: ByteArray?) {
        val srv = server ?: return
        when {
            value == null ->
                srv.sendResponse(device, requestId, BluetoothGatt.GATT_READ_NOT_PERMITTED, offset, null)
            offset > value.size ->
                srv.sendResponse(device, requestId, BluetoothGatt.GATT_INVALID_OFFSET, offset, null)
            else ->
                srv.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset,
                                 value.copyOfRange(offset, value.size))
        }
    }

    // ---- GATT server callbacks (Bluetooth binder thread) ------------------------------------------------

    private val serverCallback = object : BluetoothGattServerCallback() {
        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            fenced("connection state") {
                when (newState) {
                    BluetoothProfile.STATE_CONNECTED -> {
                        // Not yet a central: a watch's or another app's link reaches this server too.
                        if (sameDevice(central, device)) return@fenced
                        unadopted[deviceKey(device)] = BleProfile.ATT_DEFAULT_MTU
                        log("SapGattPeripheral: a device connected; served once it reaches the SAP service")
                    }
                    BluetoothProfile.STATE_DISCONNECTED -> {
                        unadopted.remove(deviceKey(device))
                        if (sameDevice(central, device)) {
                            log("SapGattPeripheral: central disconnected")
                            teardownConnectionLocked(device)
                        }
                    }
                }
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            fenced("mtu") {
                if (!sameDevice(central, device)) {
                    if (unadopted.containsKey(deviceKey(device))) unadopted[deviceKey(device)] = mtu
                    return@fenced
                }
                currentMtu = mtu
                log("SapGattPeripheral: MTU negotiated = $mtu (budget ${BleProfile.maxFramePayload(mtu)})")
                ensureEndpointOpenLocked(device)
            }
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray,
        ) {
            fenced("characteristic write") {
                if (sameDevice(central, device)) lastInboundAt = SystemClock.elapsedRealtime()
                // Answered FIRST: a refusal below drops the central, and the request must not wait out its ATT timeout.
                if (responseNeeded) {
                    server?.sendResponse(device, requestId, writeAnswerStatus(preparedWrite), offset, null)
                }
                if (preparedWrite) {
                    log("SapGattPeripheral: a prepared write on ${characteristic.uuid} refused")
                    return@fenced
                }
                if (characteristic.uuid == HINT_UUID && adoptLocked(device)) {
                    onRoutingHintWriteLocked(device, value)
                }
                if (characteristic.uuid == RX_UUID && adoptLocked(device)) {
                    // allowDefer = false: a frame means the central is past naming itself. A desktop that writes no
                    // hint sends a frame first, and it is refused at once rather than left waiting for a hint it will
                    // never send.
                    ensureEndpointOpenLocked(device, allowDefer = false)
                    val p = pump
                    if (p != null) {
                        val verdict = p.onRxWrite(deviceKey(device), value, SystemClock.elapsedRealtime())
                        if (verdict != BleInboundGate.Admit.ACCEPT) {
                            // Accepts are the hot path (silent); a refusal is one of [BleInboundGate]'s bounds.
                            log("RX write refused: $verdict (${value.size} B)")
                            if (p.shouldDisconnectCentral()) {
                                log("SapGattPeripheral: central dropped after repeated refused writes")
                                server?.cancelConnection(device)
                                teardownConnectionLocked(device)
                            }
                        }
                    }
                }
            }
        }

        override fun onExecuteWrite(device: BluetoothDevice, requestId: Int, execute: Boolean) {
            // Every prepared write was refused, so the queue is empty and executing or cancelling it succeeds trivially.
            fenced("execute write") { server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null) }
        }

        override fun onCharacteristicReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            characteristic: BluetoothGattCharacteristic,
        ) {
            fenced("characteristic read") {
                answerReadLocked(device, requestId, offset, characteristicReadValue(characteristic.uuid))
            }
        }

        override fun onDescriptorReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            descriptor: BluetoothGattDescriptor,
        ) {
            fenced("descriptor read") {
                answerReadLocked(device, requestId, offset, descriptorReadValue(descriptor.uuid, notificationsEnabled))
            }
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray,
        ) {
            fenced("descriptor write") {
                if (responseNeeded) {
                    server?.sendResponse(device, requestId, writeAnswerStatus(preparedWrite), offset, null)
                }
                if (!preparedWrite && descriptor.uuid == CCCD_UUID && adoptLocked(device)) {
                    notificationsEnabled =
                        value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                    log("SapGattPeripheral: TX notifications ${if (notificationsEnabled) "enabled" else "disabled"}")
                    ensureEndpointOpenLocked(device)
                    // A newly-enabled CCCD may unblock frames the notifier refused while it was off.
                    if (notificationsEnabled) pump?.serviceOutbound()
                }
            }
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            fenced("notification sent") {
                if (!sameDevice(central, device)) return@fenced
                val p = pump ?: return@fenced
                p.onNotificationSent(status == BluetoothGatt.GATT_SUCCESS)
                onFramesSent(p.mark())
            }
        }
    }

    /** Run [block] on [handler] under [lock], FENCED: an exception escaping a handler runnable kills the process,
     * and the sink's pump throws by contract (a failed durable write). */
    private fun fenced(what: String, block: () -> Unit) {
        val epoch = openEpoch
        handler.post {
            fencedNow(what) {
                if (closed || openEpoch != epoch) log("SapGattPeripheral: \"$what\" dropped: its server is closed")
                else block()
            }
        }
    }

    /** [fenced] inline, for a runnable already on [handler]. */
    private fun fencedNow(what: String, block: () -> Unit) = synchronized(lock) {
        try {
            block()
        } catch (t: Throwable) {
            log.fault("SapGattPeripheral: \"$what\" failed", t)
            listener.onError(LINK_FAILED)
            val dev = central
            if (dev != null) {
                runCatching { server?.cancelConnection(dev) }
                runCatching { teardownConnectionLocked(dev) }
                    .onFailure { log.fault("SapGattPeripheral: teardown after a failure failed", it) }
            }
        }
    }

    // ---- helpers (caller holds lock) --------------------------------------------------------------------

    /** Whether [device] is the central: it already is, or the slot is free and it takes it. Any other device is
     * refused. */
    private fun adoptLocked(device: BluetoothDevice): Boolean {
        if (sameDevice(central, device)) return true
        if (central != null) {
            log("SapGattPeripheral: a second central was refused")
            unadopted.remove(deviceKey(device))
            server?.cancelConnection(device)
            return false
        }
        central = device
        currentMtu = unadopted.remove(deviceKey(device)) ?: BleProfile.ATT_DEFAULT_MTU
        notificationsEnabled = false
        keepalive.centralAttached()
        scheduleKeepaliveLocked()
        handler.removeCallbacks(setupCheck)
        handler.postDelayed(setupCheck, setupDeadlineMs)
        log("SapGattPeripheral: central adopted (mtu=$currentMtu)")
        listener.onCentralAttached()
        return true
    }

    /** Take the routing hint on this connection, if that is what [value] is: a blind hint names a paired desktop
     * only to the listener ([Listener.desktopNamedBlind]). */
    private fun onRoutingHintWriteLocked(device: BluetoothDevice, value: ByteArray) {
        if (routingHintTaken) {
            log("SapGattPeripheral: a second routing hint on one connection — dropped")
            return
        }
        val blind = value.size == RoutingHint.BLIND_SIZE
        val named = (if (blind) listener.desktopNamedBlind(value) else null) ?: run {
            log("SapGattPeripheral: ${value.size} B on HINT that names no desktop this phone can tell — dropped")
            return
        }
        routingHintTaken = true
        log("SapGattPeripheral: the central named a desktop (routing hint)")
        listener.onRoutingHint(named)
        ensureEndpointOpenLocked(device, allowDefer = false)
    }

    private fun ensureEndpointOpenLocked(device: BluetoothDevice, allowDefer: Boolean = true) {
        if (pump != null) return
        if (allowDefer && !routingHintTaken && listener.needsRoutingHint()) {
            // The listener is paired with several desktops and cannot pick one yet. Hold the endpoint closed
            // WITHOUT dropping the central: the hint is written moments later, and the alternative — asking
            // now and dropping on the null — is precisely the refusal the hint exists to remove.
            log("SapGattPeripheral: waiting for the central to name which desktop it is")
            return
        }
        val sink = listener.onCentralReady(currentMtu)
        if (sink == null) {
            // The listener said why, in its own words, when it refused.
            log("SapGattPeripheral: no endpoint for the connected central; dropping it")
            server?.cancelConnection(device)
            resetConnectionLocked()
            // A REFUSED central still consumed the advertisement — the link came up, the controller just had nothing
            // to hand it (a busy slot mid-release, a locked app). The refusal does not end the window, so the slot is
            // free again the moment the cancelled connection drops.
            keepalive.centralGone()
            scheduleKeepaliveLocked()
            return
        }
        val p = BleFramePump(sink, notifierOverride ?: notifier, BleInboundGate())
        p.onConnected(deviceKey(device), SystemClock.elapsedRealtime())
        pump = p
    }

    private fun teardownConnectionLocked(device: BluetoothDevice) {
        pump?.onDisconnected(deviceKey(device))
        resetConnectionLocked()
        // The slot is free, so the advertisement is due back at once — but only if the LISTENER leaves the peripheral
        // open.
        keepalive.centralGone()
        listener.onCentralGone()
        scheduleKeepaliveLocked()
    }

    /** The adopted central's handshake ran out of time: drop it, unless the listener says it is past setup. */
    private fun onSetupDeadlineLocked() {
        val dev = central ?: return
        if (listener.setupComplete()) return
        log("SapGattPeripheral: the central did not finish its handshake in ${setupDeadlineMs} ms; dropping it")
        server?.cancelConnection(dev)
        teardownConnectionLocked(dev)
    }

    // ---- The advertisement keepalive --------------------------------------------------------------------

    private fun scheduleKeepaliveLocked() {
        handler.removeCallbacks(keepaliveTick)
        val delay = keepalive.delayUntilDue() ?: return
        handler.postDelayed(keepaliveTick, delay)
    }

    private fun onKeepaliveTick() = synchronized(lock) {
        if (keepalive.tick()) {
            reArmAdvertisingLocked()
        }
        scheduleKeepaliveLocked()
    }

    // Stop THEN start: startAdvertising over a live advertisement answers ADVERTISE_FAILED_ALREADY_STARTED, which
    // would surface a failure to the user on the very path that is repairing one.
    private fun reArmAdvertisingLocked() {
        runCatching {
            advertiser?.stopAdvertising(advertiseCallback)
            advertiser?.startAdvertising(advertiseSettings(), advertiseData(), advertiseCallback)
        }.onFailure { t ->
            log.fault("SapGattPeripheral: advertisement re-arm failed", t)
        }
    }

    private fun resetConnectionLocked() {
        handler.removeCallbacks(setupCheck)
        central = null
        currentMtu = BleProfile.ATT_DEFAULT_MTU
        notificationsEnabled = false
        pump = null
        routingHintTaken = false
    }

    private fun sameDevice(a: BluetoothDevice?, b: BluetoothDevice?): Boolean =
        a != null && b != null && a.address == b.address

    private fun deviceKey(device: BluetoothDevice): String = device.address

    /** The GATT server callback, for tests without a radio. */
    internal fun gattCallbackForTest(): BluetoothGattServerCallback = serverCallback

    /** Whether a keepalive tick is posted on the drive thread; for tests only. */
    @RequiresApi(Build.VERSION_CODES.Q)
    internal fun hasPendingKeepaliveForTest(): Boolean = handler.hasCallbacks(keepaliveTick)
}

/** The advertiser the peripheral drives — the seam between the keepalive's doing half and the radio. */
interface BleAdvertiserPort {
    fun startAdvertising(settings: AdvertiseSettings, data: AdvertiseData, callback: AdvertiseCallback)
    fun stopAdvertising(callback: AdvertiseCallback)
}

/** The production port: the adapter's own LE advertiser, call for call. */
@SuppressLint("MissingPermission") // the peripheral's contract: BLUETOOTH_ADVERTISE is held before start()
private class SystemAdvertiser(private val advertiser: BluetoothLeAdvertiser) : BleAdvertiserPort {
    override fun startAdvertising(settings: AdvertiseSettings, data: AdvertiseData, callback: AdvertiseCallback) =
        advertiser.startAdvertising(settings, data, callback)

    override fun stopAdvertising(callback: AdvertiseCallback) = advertiser.stopAdvertising(callback)
}
