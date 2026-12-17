package app.airnox.vault.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** Pure-JVM coverage (no native library) for [NativePeerStore.Peer]'s content equality. Peer is a public
 * data-carrier holding a ByteArray static, so it MUST compare by content, not identity — the UI + tests rely on
 * two Peers with the same bytes being equal. */
class NativePeerStorePeerTest {

    private fun peer(
        static: ByteArray = ByteArray(32) { it.toByte() },
        name: String = "desktop",
        bound: Set<String> = setOf("wi:aa", "wi:bb"),
        pro: Boolean = false,
        lastSeen: Long = 1_700_000_000L,
        transport: SapPairingSession.Transport = SapPairingSession.Transport.QR,
        counter: ULong? = 5uL,
    ) = NativePeerStore.Peer(static, name, bound, pro, lastSeen, transport, counter)

    @Test
    fun equalContentIsEqualDespiteDistinctByteArrayInstances() {
        val a = peer(static = ByteArray(32) { it.toByte() })
        val b = peer(static = ByteArray(32) { it.toByte() }) // a DIFFERENT array instance, same bytes
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
    }

    @Test
    fun eachFieldParticipatesInEquality() {
        val base = peer()
        assertNotEquals(base, peer(static = ByteArray(32) { (it + 1).toByte() }))
        assertNotEquals(base, peer(name = "other"))
        assertNotEquals(base, peer(bound = setOf("wi:aa")))
        assertNotEquals(base, peer(pro = true))
        assertNotEquals(base, peer(lastSeen = 1L))
        assertNotEquals(base, peer(transport = SapPairingSession.Transport.BLE))
        assertNotEquals(base, peer(counter = null)) // never-contacted differs from a floor of 5
        assertNotEquals(base, peer(counter = 6uL))
    }
}
