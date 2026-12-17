package app.airnox.vault.transport

/** The GATT profile the desktop drives. The phone is the peripheral: it advertises a derived service UUID
 * ([RendezvousUuid]), takes one frame per write on [RX_UUID] and pushes one per notification on [TX_UUID].
 * [CONTROL_UUID] carries transport signalling only. */
object BleProfile {
    const val RX_UUID = "161dc9a1-aef3-4129-a2ad-739318c49795"
    const val TX_UUID = "a6c903c0-e070-405d-ad7b-0a3bd905e458"
    const val CONTROL_UUID = "c29519bf-4366-48e4-a415-ea2e9a80ab68"

    /** Where a central writes ONE [RoutingHint] before the handshake, naming which desktop it is. Its own
     * characteristic, not RX: what lands here is not a layer-1 frame and must never reach the SAP pipe — a hint
     * written to RX would be handed to an endpoint expecting msg1. */
    const val HINT_UUID = "fe293c76-c9cf-44d5-a212-4d4c68105c39"

    // ATT protocol constants (Bluetooth Core specification, Vol 3 Part F).
    const val ATT_HEADER_SIZE = 3 // opcode (1) + attribute handle (2)
    const val ATT_DEFAULT_MTU = 23 // the pre-exchange default every link starts at
    const val ATT_MAX_MTU = 517 // the largest value a GATT client may request

    /** The longest attribute value a notification may carry (`GATT_MAX_ATTR_LEN`); Android refuses a longer one. */
    const val GATT_MAX_ATTR_LEN = 512

    /** The 14 bytes every frame carries before its payload. */
    const val FRAME_HEADER_SIZE = 14

    /** The frame payload the ATT-default MTU admits: 23 - 3 - 14 = 6. The floor for an unknown MTU. */
    const val MIN_FRAME_PAYLOAD = (ATT_DEFAULT_MTU - ATT_HEADER_SIZE) - FRAME_HEADER_SIZE

    /** The largest frame payload one GATT PDU carries at the negotiated ATT MTU [mtu]. */
    fun maxFramePayload(mtu: Int): Int {
        if (mtu < ATT_DEFAULT_MTU) return MIN_FRAME_PAYLOAD
        val clamped = minOf(mtu, ATT_MAX_MTU)
        return minOf(clamped - ATT_HEADER_SIZE, GATT_MAX_ATTR_LEN) - FRAME_HEADER_SIZE
    }
}
