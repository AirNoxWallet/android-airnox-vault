package app.airnox.vault.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The hello builder against the desktop's vectors: the phone builds and the desktop parses, so the accepted
 * language is exactly what this builder emits. The refusals are the builder's: fail loud on our own bad input. */
class HostHelloUriTest {

    // The desktop's pinned build vector: token a0..af, tag = the (tokenA, static 00..1f) rendezvous KAT.
    private val tokenA = ByteArray(16) { (0xa0 + it).toByte() }
    private val katTag = "642e0d3c-4c29-484d-9800-9a219b15ef69"
    private val katUri = "airnox-vault://hello?v=1&t=oKGio6SlpqeoqaqrrK2urw&tag=$katTag"

    @Test
    fun `the pinned KAT hello builds byte for byte`() {
        assertEquals(katUri, HostHelloUri.build(tokenA, katTag))
    }

    @Test
    fun `the prefix constant matches what the builder emits`() {
        assertTrue(HostHelloUri.build(tokenA, katTag).startsWith(HostHelloUri.PREFIX))
        assertEquals("airnox-vault://hello?", HostHelloUri.PREFIX)
    }

    @Test
    fun `every RFC 4122 variant nibble is accepted`() {
        for (variant in "89ab") {
            val tag = StringBuilder(katTag).also { it[19] = variant }.toString()
            assertTrue(HostHelloUri.build(tokenA, tag).endsWith("&tag=$tag"))
        }
    }

    @Test
    fun `a wrong-size token throws rather than truncating or padding`() {
        // A silent fix-up would build a hello whose echo check fails on the desktop — undiagnosable by
        // construction (the desktop routes nothing for a token it did not mint, and says nothing).
        assertThrows(IllegalArgumentException::class.java) { HostHelloUri.build(ByteArray(15), katTag) }
        assertThrows(IllegalArgumentException::class.java) { HostHelloUri.build(ByteArray(17), katTag) }
        assertThrows(IllegalArgumentException::class.java) { HostHelloUri.build(ByteArray(0), katTag) }
    }

    @Test
    fun `every non-canonical tag of the desktop refusal suite throws`() {
        val refused = listOf(
            "642E0D3C-4C29-484D-9800-9A219B15EF69", // uppercase
            "642e0d3c4-c29-484d-9800-9a219b15ef69", // shifted dash
            "642e0d3c-4c29-184d-9800-9a219b15ef69", // wrong version nibble
            "642e0d3c-4c29-484d-7800-9a219b15ef69", // variant below the RFC 4122 range
            "642e0d3c-4c29-484d-c800-9a219b15ef69", // variant above it — pins the set from BOTH sides
            "642e0d3c-4c29-484d-9800-9a219b15ef6", // 35 chars
            "642e0d3c-4c29-484d-9800-9a219b15ef690", // 37 chars
            "642e0d3c04c29-484d-9800-9a219b15ef69", // a hex digit AT a dash position
            "642e0d3c-4c29-484d-9800-9a219b15ефг9", // non-ASCII where hex belongs
            "", // empty
        )
        for (tag in refused) {
            assertThrows(tag, IllegalArgumentException::class.java) { HostHelloUri.build(tokenA, tag) }
        }
    }

    @Test
    fun `the token rides as canonical unpadded base64url`() {
        // High-byte tokens exercise the url-safe alphabet ('-' and '_'), where a std-base64 slip ('+', '/')
        // or padding would emit a hello the desktop's canonical-decode gate refuses whole.
        val token = ByteArray(16) { i -> (0xf8 + i).toByte() } // f8..07 wraps through 0xff/0x00
        val uri = HostHelloUri.build(token, katTag)
        val t = uri.substringAfter("&t=").substringBefore("&tag=")
        assertEquals(22, t.length)
        assertTrue(t.none { it == '=' || it == '+' || it == '/' })
        assertEquals(
            java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(token),
            t,
        )
    }
}
