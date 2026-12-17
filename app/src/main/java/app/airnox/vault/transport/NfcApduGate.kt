package app.airnox.vault.transport

/** What the HCE service answers to one command before the link sees it, and the SELECT's answer. `6A82` means the
 * phone has to be unlocked, `6985` that the app has to stay in front. */
object NfcApduGate {

    /** Whether this app may serve the link now, as the host's arming decides it. */
    enum class Readiness {
        /** No unlocked vault (or nothing to serve): the desktop says "unlock". */
        LOCKED,

        /** Unlocked, but not in front, or another link holds the phone: the desktop says "keep it in front". */
        BACKGROUND,

        /** The wallet choice after a pairing ("Share wallets") is up: the desktop says no wallet is chosen yet. */
        WALLET_CHOICE,

        /** Open, unlocked and in front, no other link: the card answers. */
        ARMED,
    }

    sealed interface Route {
        /** The SELECT of the product AID on a serving phone: answer [NfcIdentity]. */
        data object Identity : Route

        /** A link command on a serving phone: the card answers it. */
        data object Card : Route

        /** Refused before the link, with this status word and no body. */
        data class Refuse(val sw: Int) : Route
    }

    const val SW_NOT_FOUND = 0x6A82
    const val SW_CONDITIONS_REFUSED = 0x6985

    /** The wallet choice is still pending: the gate's own answer, never the card's. */
    const val SW_WALLET_CHOICE_PENDING = 0x6984

    /** [slotTakenElsewhere] is asked only for an OPEN: whether a link other than the card's own holds the slot. */
    fun route(
        capdu: ByteArray,
        aid: ByteArray,
        readiness: Readiness,
        keyguardLocked: Boolean,
        slotTakenElsewhere: () -> Boolean = { false },
    ): Route {
        val select = selectedAid(capdu)
        if (select != null && !select.contentEquals(aid)) return Route.Refuse(SW_NOT_FOUND)
        return when {
            keyguardLocked || readiness == Readiness.LOCKED -> Route.Refuse(SW_NOT_FOUND)
            readiness == Readiness.BACKGROUND -> Route.Refuse(SW_CONDITIONS_REFUSED)
            readiness == Readiness.WALLET_CHOICE -> Route.Refuse(SW_WALLET_CHOICE_PENDING)
            select != null -> Route.Identity
            isOpen(capdu) && slotTakenElsewhere() -> Route.Refuse(SW_CONDITIONS_REFUSED)
            else -> Route.Card
        }
    }

    /** Whether [capdu] is the link's OPEN (`80 03`): the command that would take the slot. */
    fun isOpen(capdu: ByteArray): Boolean =
        capdu.size >= 2 && capdu[0] == CLA_LINK.toByte() && capdu[1] == INS_OPEN.toByte()

    private const val CLA_LINK = 0x80
    private const val INS_OPEN = 0x03

    /** Whether the keyguard is locked, as read ([reading]); no reading (no keyguard service) counts as locked. */
    fun keyguardLocked(reading: Boolean?): Boolean = reading ?: true

    /** A status word alone, as a Response-APDU. */
    fun status(sw: Int): ByteArray = byteArrayOf((sw shr 8).toByte(), sw.toByte())

    /** The AID a SELECT-by-name command (`00 A4 04 00 Lc <aid> [Le]`) names, or null for any other command. */
    fun selectedAid(capdu: ByteArray): ByteArray? {
        if (capdu.size < 5 || capdu[0].toInt() != 0x00 || capdu[1].toInt() != 0xA4.toByte().toInt()) return null
        if (capdu[2].toInt() != 0x04 || capdu[3].toInt() != 0x00) return null
        val lc = capdu[4].toInt() and 0xFF
        if (lc == 0 || capdu.size != 5 + lc && capdu.size != 6 + lc) return null
        return capdu.copyOfRange(5, 5 + lc)
    }
}

/** The SELECT answer: the protocol versions the app speaks and the card's kind. No app name, no version and
 * nothing kept per phone, so a listener never learns which phone or build this is. */
object NfcIdentity {
    const val SAP_MIN = 1
    const val SAP_MAX = 1

    /** The size of the challenge in bytes. */
    const val CHALLENGE_SIZE = 16

    /** The whole Response-APDU: the range above, [challenge] and `9000`. */
    fun answer(challenge: ByteArray): ByteArray {
        require(challenge.size == CHALLENGE_SIZE) { "a challenge is $CHALLENGE_SIZE bytes" }
        return u16(SAP_MIN) + u16(SAP_MAX) + challenge + NfcApduGate.status(0x9000)
    }

    private fun u16(v: Int): ByteArray = byteArrayOf((v shr 8).toByte(), v.toByte())
}
