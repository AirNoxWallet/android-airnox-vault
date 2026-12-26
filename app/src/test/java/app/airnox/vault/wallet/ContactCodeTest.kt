package app.airnox.vault.wallet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The contact code parser against the desktop's hand-over vectors, the payment codes a site shows, and what it must
 * refuse. A scanned text is the symbol's bytes, one character each, so every vector goes through [scanned]. */
class ContactCodeTest {
    private val alice = "0x52908400098527886E0F7030069857D2E4169EE7"
    private val prefix = "airnox:contact?v=1&addr=$alice"

    // The text the scanner gives for a symbol holding [code]'s UTF-8 bytes.
    private fun scanned(code: String): String = String(code.toByteArray(Charsets.UTF_8), Charsets.ISO_8859_1)

    private fun parse(code: String): ScannedContact? = ContactCode.parse(scanned(code))

    @Test
    fun `the desktop's full hand-over code gives every field`() {
        val read = parse("$prefix&title=Alice%20%26%20Bob&notes=Rent%0A50%25%20%3D%20ok&color=%232196F3&icon=beer")
        assertEquals(ScannedContact(alice, "Alice & Bob", "Rent\n50% = ok", "#2196F3", "beer"), read)
    }

    @Test
    fun `a code with the title alone leaves the rest empty`() {
        assertEquals(ScannedContact(alice, "Alice"), parse("$prefix&title=Alice"))
    }

    @Test
    fun `the marks the desktop leaves unescaped are read as they are`() {
        assertEquals("a-b.c_d~e/?:@!$'()*,;", parse("$prefix&title=a-b.c_d~e/?:@!$'()*,;")?.title)
    }

    @Test
    fun `text above ASCII rides as raw UTF-8 and is read as UTF-8`() {
        val read = parse("$prefix&title=Алиса&notes=a%2Bb/c%20%231%20\uD83D\uDE00")
        assertEquals("Алиса", read?.title)
        assertEquals("a+b/c #1 \uD83D\uDE00", read?.notes)
    }

    @Test
    fun `both line breaks are unescaped`() {
        assertEquals("a\r\nb", parse("$prefix&title=Alice&notes=a%0D%0Ab")?.notes)
    }

    @Test
    fun `a lower-case colour is stored upper case and a colour that is none is dropped`() {
        assertEquals("#2196F3", parse("$prefix&title=A&color=%232196f3")?.color)
        assertEquals("", parse("$prefix&title=A&color=red")?.color)
        assertEquals("", parse("$prefix&title=A&color=%23219")?.color)
    }

    @Test
    fun `an icon outside the set is dropped`() {
        assertEquals("", parse("$prefix&title=A&icon=nuke")?.icon)
        assertEquals("shield-alt", parse("$prefix&title=A&icon=shield-alt")?.icon)
    }

    @Test
    fun `an unknown key is passed over`() {
        assertEquals(ScannedContact(alice, "A"), parse("$prefix&title=A&later=1"))
    }

    @Test
    fun `a hand-over code of another version, without an address or with a key twice is refused`() {
        assertNull(parse("airnox:contact?v=2&addr=$alice&title=A"))
        assertNull(parse("airnox:contact?addr=$alice&title=A"))
        assertNull(parse("airnox:contact?v=1&title=A"))
        assertNull(parse("airnox:contact?v=1&addr=&title=A"))
        assertNull(parse("$prefix&title=A&title=B"))
        assertNull(parse("$prefix&title"))
        assertNull(parse("$prefix&=A"))
    }

    @Test
    fun `a broken escape or broken UTF-8 is refused, never repaired`() {
        assertNull(parse("$prefix&title=A%2"))
        assertNull(parse("$prefix&title=A%"))
        assertNull(parse("$prefix&title=A%ZZ"))
        assertNull(parse("$prefix&title=%FF%FE"))
        assertNull(ContactCode.parse("$prefix&title=\u00C3"))
    }

    @Test
    fun `an address in a hand-over code is an address's text and nothing more`() {
        assertNull(parse("airnox:contact?v=1&addr=0x52%20908&title=A"))
        assertNull(parse("airnox:contact?v=1&addr=${"a".repeat(129)}&title=A"))
        assertEquals("a".repeat(128), parse("airnox:contact?v=1&addr=${"a".repeat(128)}&title=A")?.address)
    }

    @Test
    fun `a payment code gives its address alone`() {
        val btc = "bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq"
        assertEquals(ScannedContact(btc), parse("bitcoin:$btc?amount=0.1&label=Shop"))
        assertEquals(ScannedContact(btc.uppercase()), parse("BITCOIN:${btc.uppercase()}"))
        assertEquals(ScannedContact(alice), parse("ethereum:$alice"))
        assertEquals(ScannedContact(alice), parse("ethereum:pay-$alice@137?value=1e18"))
        val sol = "7EcDhSYGxXyscszYEp35KHN8vvw3svAuLKTzXwCFLtV"
        assertEquals(ScannedContact(sol), parse("solana:$sol?amount=1&memo=x"))
        val ton = "EQCD39VS5jcptHL8vMjEXrzGaRcCVYto7HUn4bpAOg8xqB2N"
        assertEquals(ScannedContact(ton), parse("ton://transfer/$ton?amount=1"))
        val tron = "TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t"
        assertEquals(ScannedContact(tron), parse("tron:$tron"))
        assertEquals(ScannedContact(alice), parse("sui:$alice"))
    }

    @Test
    fun `an EIP-681 call names a contract, not a payee, and is refused`() {
        assertNull(parse("ethereum:$alice/transfer?address=0x8e23ee67d1332ad560396262c48ffbb01f93d052&uint256=1"))
        assertNull(parse("ethereum:$alice@1/transfer"))
    }

    @Test
    fun `a payment code with no address is refused`() {
        assertNull(parse("bitcoin:"))
        assertNull(parse("bitcoin:?amount=1"))
        assertNull(parse("ton://transfer/"))
    }

    @Test
    fun `a bare address is taken as it is spelled`() {
        assertEquals(ScannedContact(alice), parse(alice))
        assertEquals(ScannedContact("TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t"), parse("TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t"))
    }

    @Test
    fun `what is no contact is refused`() {
        assertNull(parse(""))
        assertNull(parse("hello world"))
        assertNull(parse("https://example.org/pay"))
        assertNull(parse("airnox-vault://host?v=1&pk=AAAA&t=BBBB&tr=qr"))
        assertNull(parse("WIFI:T:WPA;S:net;P:pw;;"))
        assertNull(parse("a".repeat(129)))
        assertNull(parse("$prefix&title=A&notes=${"n".repeat(ContactCode.MAX_LENGTH)}"))
        assertNull(ContactCode.parse("0x5290\u0416"))
    }
}
