package app.airnox.vault.transport

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Kotlin half of the host-card cross-impl contract. */
class HostCardUriTest {

    // RFC 7748 6.1 — Alice's public key: the pk of the primary KAT card.
    private val alicePub = byteArrayOf(
        0x85.toByte(), 0x20, 0xf0.toByte(), 0x09, 0x89.toByte(), 0x30, 0xa7.toByte(), 0x54,
        0x74, 0x8b.toByte(), 0x7d, 0xdc.toByte(), 0xb4.toByte(), 0x3e, 0xf7.toByte(), 0x5a,
        0x0d, 0xbf.toByte(), 0x3a, 0x0d, 0x26, 0x38, 0x1a, 0xf4.toByte(),
        0xeb.toByte(), 0xa4.toByte(), 0xa9.toByte(), 0x8e.toByte(), 0xaa.toByte(), 0x9b.toByte(), 0x4e, 0x6a,
    )

    private val goodCard =
        "airnox-vault://host?v=1&pk=hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo" +
            "&t=AAECAwQFBgcICQoLDA0ODw&tr=ble,qr"

    @Test
    fun `the pinned KAT card parses to the exact fields`() {
        val card = HostCardUri.parse(goodCard)
        assertNotNull(card)
        assertArrayEquals(alicePub, card!!.staticPub)
        assertArrayEquals(ByteArray(16) { it.toByte() }, card.token)
        assertEquals(listOf(HostCardUri.Transport.BLE, HostCardUri.Transport.QR), card.transports)
    }

    @Test
    fun `the second KAT card parses to the exact fields`() {
        val card = HostCardUri.parse(
            "airnox-vault://host?v=1&pk=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8" +
                "&t=oKGio6SlpqeoqaqrrK2urw&tr=qr",
        )
        assertNotNull(card)
        assertArrayEquals(ByteArray(32) { it.toByte() }, card!!.staticPub)
        assertArrayEquals(ByteArray(16) { (0xa0 + it).toByte() }, card.token)
        assertEquals(listOf(HostCardUri.Transport.QR), card.transports)
    }

    @Test
    fun `key order does not matter`() {
        val card = HostCardUri.parse(
            "airnox-vault://host?tr=ble,qr&t=AAECAwQFBgcICQoLDA0ODw&v=1" +
                "&pk=hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo",
        )
        assertNotNull(card)
        assertArrayEquals(alicePub, card!!.staticPub)
    }

    @Test
    fun `unknown keys are ignored, even duplicated ones`() {
        assertNotNull(
            HostCardUri.parse(
                "airnox-vault://host?v=1&pk=hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo" +
                    "&t=AAECAwQFBgcICQoLDA0ODw&tr=qr&x=abc&x=def",
            ),
        )
    }

    @Test
    fun `an unknown well-formed transport is dropped, the card still parses`() {
        val card = HostCardUri.parse(
            "airnox-vault://host?v=1&pk=hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo" +
                "&t=AAECAwQFBgcICQoLDA0ODw&tr=ble,zz9,qr",
        )
        assertNotNull(card)
        assertEquals(listOf(HostCardUri.Transport.BLE, HostCardUri.Transport.QR), card!!.transports)
    }

    @Test
    fun `an empty tr is a well-formed card that offers no link`() {
        val card = HostCardUri.parse(
            "airnox-vault://host?v=1&pk=hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo" +
                "&t=AAECAwQFBgcICQoLDA0ODw&tr=",
        )
        assertNotNull(card)
        assertTrue(card!!.transports.isEmpty())
    }

    @Test
    fun `single-link and only-unknown-link cards parse`() {
        // Literal parse-halves of the desktop round-trip sets (pk = 0x40..0x5f, t = 0x10..0x1f): a card
        // offering ONE link, and a card whose only link this parser does not speak — which parses to an
        // EMPTY list (the caller decides what to tell the user), not to a refusal.
        val base = "airnox-vault://host?v=1&pk=QEFCQ0RFRkdISUpLTE1OT1BRUlNUVVZXWFlaW1xdXl8" +
            "&t=EBESExQVFhcYGRobHB0eHw&tr="
        assertEquals(listOf(HostCardUri.Transport.BLE), HostCardUri.parse(base + "ble")!!.transports)
        assertEquals(listOf(HostCardUri.Transport.NFC), HostCardUri.parse(base + "nfc")!!.transports)
        assertTrue(HostCardUri.parse(base + "zz9")!!.transports.isEmpty())
    }

    @Test
    fun `transport order is preserved, not sorted`() {
        val card = HostCardUri.parse(
            "airnox-vault://host?v=1&pk=hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo" +
                "&t=AAECAwQFBgcICQoLDA0ODw&tr=qr,ble,nfc",
        )
        assertNotNull(card)
        assertEquals(
            listOf(HostCardUri.Transport.QR, HostCardUri.Transport.BLE, HostCardUri.Transport.NFC),
            card!!.transports,
        )
    }

    @Test
    fun `every refused vector of the desktop suite refuses here too`() {
        // The refused list the desktop's parser is tested with, in the same order.
        val refused = listOf(
            "", // empty
            "hello", // not a URI
            "airnox-vault://hello?t=AAECAwQFBgcICQoLDA0ODw&tag=x", // the HELLO symbol, not the card
            "AIRNOX-VAULT://host?v=1&pk=hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo&t=AAECAwQFBgcICQoLDA0ODw&tr=qr", // scheme case
            " airnox-vault://host?v=1&pk=hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo&t=AAECAwQFBgcICQoLDA0ODw&tr=qr", // leading junk
            // missing each required key
            "airnox-vault://host?pk=hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo&t=AAECAwQFBgcICQoLDA0ODw&tr=qr",
            "airnox-vault://host?v=1&t=AAECAwQFBgcICQoLDA0ODw&tr=qr",
            "airnox-vault://host?v=1&pk=hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo&tr=qr",
            "airnox-vault://host?v=1&pk=hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo&t=AAECAwQFBgcICQoLDA0ODw",
            // a version this parser does not speak
            "airnox-vault://host?v=2&pk=hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo&t=AAECAwQFBgcICQoLDA0ODw&tr=qr",
            "airnox-vault://host?v=&pk=hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo&t=AAECAwQFBgcICQoLDA0ODw&tr=qr",
            // duplicate KNOWN key
            "airnox-vault://host?v=1&v=1&pk=hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo&t=AAECAwQFBgcICQoLDA0ODw&tr=qr",
            "airnox-vault://host?v=1&pk=hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo" +
                "&pk=hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo&t=AAECAwQFBgcICQoLDA0ODw&tr=qr",
            // malformed query segments
            "airnox-vault://host?v=1&&pk=hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo&t=AAECAwQFBgcICQoLDA0ODw&tr=qr",
            "airnox-vault://host?v=1&pk&t=AAECAwQFBgcICQoLDA0ODw&tr=qr",
            "airnox-vault://host?v=1&=x&pk=hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo&t=AAECAwQFBgcICQoLDA0ODw&tr=qr",
            // pk: wrong length (42 / 44), padded form, an invalid character
            "airnox-vault://host?v=1&pk=hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTm&t=AAECAwQFBgcICQoLDA0ODw&tr=qr",
            "airnox-vault://host?v=1&pk=hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmoA&t=AAECAwQFBgcICQoLDA0ODw&tr=qr",
            "airnox-vault://host?v=1&pk=hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo=&t=AAECAwQFBgcICQoLDA0ODw&tr=qr",
            "airnox-vault://host?v=1&pk=hSDwCYkwp1R0i33ctD73Wg2+Og0mOBr066SpjqqbTmo&t=AAECAwQFBgcICQoLDA0ODw&tr=qr",
            // t: wrong length, NON-CANONICAL trailing bits ('w' -> 'x'), then the PADDED form (24
            // chars) — on the desktop that last one is the lone killer of a t-length-clause mutation
            "airnox-vault://host?v=1&pk=hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo&t=AAECAwQFBgcICQoLDA0OD&tr=qr",
            "airnox-vault://host?v=1&pk=hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo&t=AAECAwQFBgcICQoLDA0ODx&tr=qr",
            "airnox-vault://host?v=1&pk=hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo&t=AAECAwQFBgcICQoLDA0ODw==&tr=qr",
            // tr: empty element, trailing comma, duplicate known token, malformed tokens
            "airnox-vault://host?v=1&pk=hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo&t=AAECAwQFBgcICQoLDA0ODw&tr=ble,,qr",
            "airnox-vault://host?v=1&pk=hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo&t=AAECAwQFBgcICQoLDA0ODw&tr=ble,",
            "airnox-vault://host?v=1&pk=hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo&t=AAECAwQFBgcICQoLDA0ODw&tr=ble,ble",
            "airnox-vault://host?v=1&pk=hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo&t=AAECAwQFBgcICQoLDA0ODw&tr=BLE",
            "airnox-vault://host?v=1&pk=hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo&t=AAECAwQFBgcICQoLDA0ODw&tr=qr\n",
            // a query ending in its own separator
            "airnox-vault://host?v=1&pk=hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo&t=AAECAwQFBgcICQoLDA0ODw&tr=ble,qr&",
            // the prefix must sit at POSITION 0
            "XXXXXXXXXXairnox-vault://host?x=1&v=1&pk=hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo&t=AAECAwQFBgcICQoLDA0ODw&tr=qr",
            // NO percent-decoding — a stock URI parser would accept this as tr=ble,qr
            "airnox-vault://host?v=1&pk=hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo&t=AAECAwQFBgcICQoLDA0ODw&tr=ble%2Cqr",
            // a byte outside printable no-space ASCII, even inside an IGNORED value
            "airnox-vault://host?v=1&pk=hSDwCYkwp1R0i33ctD73Wg2_Og0mOBr066SpjqqbTmo&t=AAECAwQFBgcICQoLDA0ODw&tr=qr&x=a b",
        )
        for (text in refused) {
            assertNull("must refuse: <$text>", HostCardUri.parse(text))
        }
        // The baseline the refusals mutate away from parses — so the list can never pass vacuously.
        assertNotNull(HostCardUri.parse(goodCard))
    }

    @Test
    fun `the prefix constant matches the scanner-routing contract`() {
        assertEquals("airnox-vault://host?", HostCardUri.PREFIX)
        assertTrue(goodCard.startsWith(HostCardUri.PREFIX))
    }

    @Test
    fun `parsed cards compare by content, not by array identity`() {
        val a = HostCardUri.parse(goodCard)!!
        val b = HostCardUri.parse(goodCard)!!
        assertEquals(a, b) // two parses hold distinct arrays; a data-class-style reference compare would fail
        assertTrue(a.staticPub !== b.staticPub)
    }
}
