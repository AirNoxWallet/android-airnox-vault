package app.airnox.vault.transport

/** Which desktop a BLE responder answers as, decided before the first handshake message and never again. It is
 * routing, never trust: a forged name costs one attempt that fails closed. */
class DesktopPin private constructor(
    private val allowed: List<ByteArray>,
    chosen: ByteArray?,
) {
    // Whether the pin was decided before any hint ([single]); such a pin is never released.
    private val fixed = chosen != null

    @Volatile
    private var chosenStatic: ByteArray? = chosen

    /** The static this responder opens its session under, or null while it is still waiting to be named. */
    fun chosen(): ByteArray? = chosenStatic

    /** True while a [RoutingHint] would decide something this phone cannot decide on its own. */
    fun needsHint(): Boolean = chosenStatic == null

    /** Takes [named] as the pin if it is one of the paired statics this pin was built from. True when the pin is
     * [named] afterwards. */
    fun accept(named: ByteArray): Boolean {
        val already = chosenStatic
        if (already != null) return already.contentEquals(named)
        if (allowed.none { it.contentEquals(named) }) return false
        chosenStatic = named.copyOf() // a copy: the caller's array came off the wire and is theirs to reuse
        return true
    }

    /** The static a blind routing hint names: [resolve] says which of this pin's statics wrote [hint] (an index
     * into the list it is given). */
    fun namedBy(hint: ByteArray, resolve: (ByteArray, List<ByteArray>) -> Int?): ByteArray? =
        resolve(hint, allowed)?.let { allowed.getOrNull(it)?.copyOf() }

    /** Whether [named] is one of the statics this pin may ever take, chosen or not. */
    fun knows(named: ByteArray): Boolean = allowed.any { it.contentEquals(named) }

    /** The central that named the pin left: forget a name a hint chose. A pin built [single] keeps its desktop. */
    fun release() {
        if (!fixed) chosenStatic = null
    }

    companion object {
        /** The ordinary case: this phone knows the desktop, and only that one may ever be named. */
        fun single(desktopStatic: ByteArray): DesktopPin =
            DesktopPin(listOf(desktopStatic.copyOf()), desktopStatic.copyOf())

        /** Several paired desktops and no card: unpinned until one of [candidates] names itself. An EMPTY
         * candidate list is a pin nothing can ever set, which is the right answer for a phone with no paired
         * desktop at all. */
        fun awaitingName(candidates: List<ByteArray>): DesktopPin =
            DesktopPin(candidates.map { it.copyOf() }, null)
    }
}
