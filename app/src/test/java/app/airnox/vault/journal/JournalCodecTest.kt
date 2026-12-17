package app.airnox.vault.journal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.nio.ByteBuffer

/** The entry and segment codec: what reads back, what is cut, and every malformed shape it refuses. */
class JournalCodecTest {
    private fun sample(field: JournalField): Pair<String?, Long?> =
        if (field.text) ("v" + field.name.lowercase() + "é😀").take(field.bound) to null else null to (field.code * 1_000_003L)

    /** A record of [kind] with every entry field and two items of every item field. */
    private fun full(kind: JournalKind, outcome: JournalOutcome = kind.outcomes.first()): JournalRecord {
        val entryFields = JournalField.entries.filter { it.allowedIn(item = false) }
        val itemFields = JournalField.entries.filter { it.allowedIn(item = true) }
        fun texts(fs: List<JournalField>) = fs.filter { it.text }.associateWith { sample(it).first!! }
        fun numbers(fs: List<JournalField>) = fs.filter { !it.text }.associateWith { sample(it).second!! }
        val item = JournalItem(texts(itemFields), numbers(itemFields))
        return JournalRecord(1_700_000_000_123L, kind, outcome, texts(entryFields), numbers(entryFields), listOf(item, item))
    }

    private fun encoded(seq: Long = 7, record: JournalRecord = full(JournalKind.TX_SIGN)) =
        JournalCodec.encodeEntry(JournalEntry(seq, record))

    @Test fun everyKindAndOutcomeKeepsEveryField() {
        for (kind in JournalKind.entries) for (outcome in kind.outcomes) {
            val entry = JournalEntry(42, full(kind, outcome))
            assertEquals("$kind/$outcome", entry, JournalCodec.decodeEntry(JournalCodec.encodeEntry(entry)))
        }
    }

    @Test fun anEntryWithNoFieldsReadsBack() {
        val entry = JournalEntry(0, JournalRecord(0, JournalKind.JOURNAL_GAP, JournalOutcome.LOST))
        assertEquals(entry, JournalCodec.decodeEntry(JournalCodec.encodeEntry(entry)))
    }

    @Test fun everyShorterPrefixIsRefused() {
        val bytes = encoded()
        for (n in 0 until bytes.size) {
            assertThrows("prefix $n", IllegalArgumentException::class.java) { JournalCodec.decodeEntry(bytes.copyOf(n)) }
        }
    }

    @Test fun aTrailingByteIsRefused() {
        assertThrows(IllegalArgumentException::class.java) { JournalCodec.decodeEntry(encoded() + 0) }
    }

    @Test fun anUnknownRecordVersionIsRefused() {
        val bytes = encoded().also { it[0] = 2 }
        assertThrows(IllegalArgumentException::class.java) { JournalCodec.decodeEntry(bytes) }
    }

    @Test fun anUnknownKindOrOutcomeIsRefused() {
        assertThrows(IllegalArgumentException::class.java) { JournalCodec.decodeEntry(encoded().also { it[17] = 99 }) }
        assertThrows(IllegalArgumentException::class.java) { JournalCodec.decodeEntry(encoded().also { it[18] = 99 }) }
    }

    @Test fun anOutcomeItsKindDoesNotHaveIsRefused() {
        // TX_SIGN's outcome byte rewritten to PAIRED: both codes are known, the pair is not.
        val bytes = encoded().also { it[18] = JournalOutcome.PAIRED.code.toByte() }
        assertThrows(IllegalArgumentException::class.java) { JournalCodec.decodeEntry(bytes) }
    }

    /** An entry whose only field is [code] with a text of [length] bytes, [fill] each. */
    private fun oneText(code: Int, length: Int, fill: Byte = 'a'.code.toByte()): ByteArray =
        ByteBuffer.allocate(1 + 8 + 8 + 1 + 1 + 1 + 1 + 2 + length + 1).apply {
            put(1); putLong(1); putLong(1); put(JournalKind.WALLET_ADD.code.toByte()); put(JournalOutcome.CREATED.code.toByte())
            put(1); put(code.toByte()); putShort(length.toShort()); repeat(length) { put(fill) }; put(0)
        }.array()

    @Test fun aTextOfItsBoundReadsAndOnePastIsRefused() {
        val name = JournalField.WALLET_NAME
        assertEquals("a".repeat(name.bound), JournalCodec.decodeEntry(oneText(name.code, name.bound)).record.texts[name])
        assertThrows(IllegalArgumentException::class.java) { JournalCodec.decodeEntry(oneText(name.code, name.bound + 1)) }
        assertThrows(IllegalArgumentException::class.java) { JournalCodec.decodeEntry(oneText(name.code, name.bound * 3 + 1)) }
    }

    @Test fun aLengthPastTheBytesIsRefused() {
        val bytes = oneText(JournalField.WALLET_NAME.code, 4).also { it[22] = 0x7f }
        assertThrows(IllegalArgumentException::class.java) { JournalCodec.decodeEntry(bytes) }
    }

    @Test fun aTextThatIsNotUtf8IsRefused() {
        val bytes = oneText(JournalField.WALLET_NAME.code, 2, 0xff.toByte())
        assertThrows(IllegalArgumentException::class.java) { JournalCodec.decodeEntry(bytes) }
    }

    @Test fun anUnknownFieldOrAFieldOutOfScopeIsRefused() {
        assertThrows(IllegalArgumentException::class.java) { JournalCodec.decodeEntry(oneText(99, 1)) }
        // FROM is an item field: on the entry it is a writer's mistake, read as malformed.
        assertThrows(IllegalArgumentException::class.java) { JournalCodec.decodeEntry(oneText(JournalField.FROM.code, 1)) }
    }

    @Test fun fieldsOutOfOrderOrTwiceAreRefused() {
        fun twoFields(a: Int, b: Int) = ByteBuffer.allocate(1 + 8 + 8 + 1 + 1 + 1 + 2 * (1 + 2 + 1) + 1).apply {
            put(1); putLong(1); putLong(1); put(JournalKind.WALLET_ADD.code.toByte()); put(JournalOutcome.CREATED.code.toByte())
            put(2); put(a.toByte()); putShort(1); put('a'.code.toByte()); put(b.toByte()); putShort(1); put('b'.code.toByte()); put(0)
        }.array()
        val id = JournalField.WALLET_ID.code
        val name = JournalField.WALLET_NAME.code
        assertEquals(2, JournalCodec.decodeEntry(twoFields(id, name)).record.texts.size)
        assertThrows(IllegalArgumentException::class.java) { JournalCodec.decodeEntry(twoFields(name, id)) }
        assertThrows(IllegalArgumentException::class.java) { JournalCodec.decodeEntry(twoFields(id, id)) }
    }

    @Test fun moreItemsThanTheBoundAreRefusedOnRead() {
        val bytes = encoded(record = JournalRecord(1, JournalKind.PAIR, JournalOutcome.PAIRED))
        bytes[bytes.size - 1] = (JournalRecord.MAX_ITEMS + 1).toByte()
        val padded = bytes + ByteArray(JournalRecord.MAX_ITEMS + 1) // each item: zero fields
        assertThrows(IllegalArgumentException::class.java) { JournalCodec.decodeEntry(padded) }
    }

    @Test fun anOverlongTextIsCutWithAMarkNotRefused() {
        val r = JournalRecord.of(1, JournalKind.WALLET_ADD, JournalOutcome.CREATED,
            texts = mapOf(JournalField.WALLET_NAME to "x".repeat(500)))
        val name = r.texts.getValue(JournalField.WALLET_NAME)
        assertEquals(NAME_BOUND, name.length)
        assertEquals(CUT_MARK, name.last())
        assertEquals(r, JournalCodec.decodeEntry(JournalCodec.encodeEntry(JournalEntry(1, r))).record)
    }

    private val uint256Max = "115792089237316195423570985008687907853269984665640564039457584007913129639935"

    private fun signed(amount: String, fee: String) = JournalRecord.of(1, JournalKind.TX_SIGN, JournalOutcome.SIGNED,
        items = listOf(JournalItem(mapOf(JournalField.AMOUNT to amount, JournalField.UNIT to "token", JournalField.FEE to fee))))

    private fun readBack(r: JournalRecord) = JournalCodec.decodeEntry(JournalCodec.encodeEntry(JournalEntry(1, r))).record

    @Test fun aUint256AmountIsKeptWholeAndOneDigitMoreIsCut() {
        val whole = signed(uint256Max, "1")
        assertEquals("stored whole", uint256Max, whole.items.single().texts[JournalField.AMOUNT])
        assertEquals("read whole", whole, readBack(whole))
        val past = signed(uint256Max + "0", "1").items.single()
        assertEquals("one digit more is cut with its mark", uint256Max.dropLast(1) + CUT_MARK, past.texts[JournalField.AMOUNT])
    }

    @Test fun aFeeOfAUint256PriceTimesAUint64LimitIsKeptWholeAndOneDigitMoreIsCut() {
        val cap = BigInteger(uint256Max).multiply(BigInteger("18446744073709551615")).toString()
        val widest = "9".repeat(98)
        for (fee in listOf(cap, widest)) {
            val whole = signed("1", fee)
            assertEquals("stored whole: ${fee.length} digits", fee, whole.items.single().texts[JournalField.FEE])
            assertEquals("read whole: ${fee.length} digits", whole, readBack(whole))
        }
        val past = signed(uint256Max + "0", widest + "9").items.single()
        assertEquals("one digit more is cut with its mark", widest.dropLast(1) + CUT_MARK, past.texts[JournalField.FEE])
        assertEquals("the amount keeps its own bound", uint256Max.dropLast(1) + CUT_MARK, past.texts[JournalField.AMOUNT])
    }

    @Test fun anEntryWrittenWhenAFeeWasCutAt78ReadsBackUnchanged() {
        // Laid out by hand as the writer did when FEE shared AMOUNT's bound: the amount whole, the fee cut at 78.
        val texts = linkedMapOf(
            JournalField.AMOUNT to uint256Max, JournalField.UNIT to "token", JournalField.FEE to uint256Max.dropLast(1) + CUT_MARK,
        )
        val utf8 = texts.map { (field, value) -> field to value.toByteArray(Charsets.UTF_8) }
        val bytes = ByteBuffer.allocate(1 + 8 + 8 + 1 + 1 + 1 + 1 + 1 + utf8.sumOf { 1 + 2 + it.second.size }).apply {
            put(1); putLong(9); putLong(1_700_000_000_123L)
            put(JournalKind.TX_SIGN.code.toByte()); put(JournalOutcome.SIGNED.code.toByte()); put(0); put(1)
            put(utf8.size.toByte()); utf8.forEach { (field, value) -> put(field.code.toByte()); putShort(value.size.toShort()); put(value) }
        }.array()
        val entry = JournalCodec.decodeEntry(bytes)
        assertEquals(9L, entry.seq)
        assertEquals(texts, entry.record.items.single().texts)
        assertTrue("written again byte for byte", bytes.contentEquals(JournalCodec.encodeEntry(entry)))
    }

    @Test fun aCutNeverSplitsASurrogatePair() {
        val face = "😀"
        val cut = JournalRecord.cut("a".repeat(NAME_BOUND - 2) + face + "tail", NAME_BOUND)
        assertEquals("a".repeat(NAME_BOUND - 2) + CUT_MARK, cut)
        assertFalse(Character.isHighSurrogate(cut[cut.length - 2]))
        assertEquals("short", JournalRecord.cut("short", NAME_BOUND))
    }

    @Test fun itemsPastTheBoundAreDroppedAndCounted() {
        val items = List(20) { JournalItem(mapOf(JournalField.TO to "0x$it")) }
        val r = JournalRecord.of(1, JournalKind.TX_SIGN, JournalOutcome.SIGNED, items = items)
        assertEquals(JournalRecord.MAX_ITEMS, r.items.size)
        assertEquals(20L, r.numbers[JournalField.ITEMS_TOTAL])
        assertEquals(null, JournalRecord.of(1, JournalKind.TX_SIGN, JournalOutcome.SIGNED, items = items.take(3))
            .numbers[JournalField.ITEMS_TOTAL])
    }

    @Test fun aWritersMistakeIsRefusedAtConstruction() {
        assertThrows(IllegalArgumentException::class.java) { JournalRecord(1, JournalKind.PAIR, JournalOutcome.SIGNED) }
        assertThrows(IllegalArgumentException::class.java) {
            JournalRecord(1, JournalKind.PAIR, JournalOutcome.PAIRED, numbers = mapOf(JournalField.PEER_NAME to 1L))
        }
        assertThrows(IllegalArgumentException::class.java) {
            JournalRecord(1, JournalKind.PAIR, JournalOutcome.PAIRED, texts = mapOf(JournalField.TO to "x"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            JournalRecord(1, JournalKind.PAIR, JournalOutcome.PAIRED, texts = mapOf(JournalField.PEER_NAME to "x".repeat(65)))
        }
    }

    @Test fun aSegmentReadsBackInOrder() {
        val entries = List(JournalCodec.SEGMENT_ENTRIES) { JournalEntry(128L + it, full(JournalKind.MSG_SIGN)) }
        assertEquals(entries, JournalCodec.decodeSegment(128, JournalCodec.encodeSegment(128, entries)))
    }

    @Test fun aSegmentRefusesItsMalformedShapes() {
        val one = listOf(JournalEntry(64, full(JournalKind.PAIR)))
        val good = JournalCodec.encodeSegment(64, one)
        // Another place than its name and seal say.
        assertThrows(IllegalArgumentException::class.java) { JournalCodec.decodeSegment(0, good) }
        // A count past the segment's bound, an empty one, and a count past the bytes.
        for (count in listOf(JournalCodec.SEGMENT_ENTRIES + 1, 0, 2)) {
            val bytes = good.copyOf().also { ByteBuffer.wrap(it).putShort(9, count.toShort()) }
            assertThrows("count $count", IllegalArgumentException::class.java) { JournalCodec.decodeSegment(64, bytes) }
        }
        assertThrows(IllegalArgumentException::class.java) { JournalCodec.decodeSegment(64, good + 0) }
        for (n in 0 until good.size) {
            assertThrows("prefix $n", IllegalArgumentException::class.java) { JournalCodec.decodeSegment(64, good.copyOf(n)) }
        }
        // An entry whose seq is not its place in the segment.
        assertThrows(IllegalArgumentException::class.java) {
            JournalCodec.encodeSegment(64, listOf(JournalEntry(65, full(JournalKind.PAIR))))
        }
        val skewed = JournalCodec.encodeSegment(65, listOf(JournalEntry(65, full(JournalKind.PAIR))))
            .also { ByteBuffer.wrap(it).putLong(1, 64) }
        assertThrows(IllegalArgumentException::class.java) { JournalCodec.decodeSegment(64, skewed) }
    }

    @Test fun aSegmentHoldingMoreThanItsBoundIsRefused() {
        val over = JournalCodec.SEGMENT_ENTRIES + 1
        val bodies = List(over) { JournalCodec.encodeEntry(JournalEntry(it.toLong(), full(JournalKind.PAIR))) }
        val bytes = ByteBuffer.allocate(1 + 8 + 2 + bodies.sumOf { 2 + it.size }).apply {
            put(JournalCodec.SEGMENT_VERSION.toByte()); putLong(0); putShort(over.toShort())
            bodies.forEach { putShort(it.size.toShort()); put(it) }
        }.array()
        assertThrows(IllegalArgumentException::class.java) { JournalCodec.decodeSegment(0, bytes) }
    }

    @Test fun aNewerSegmentVersionIsNotCorrupt() {
        val bytes = JournalCodec.encodeSegment(0, listOf(JournalEntry(0, full(JournalKind.PAIR)))).also { it[0] = 2 }
        assertThrows(JournalNewerFormatException::class.java) { JournalCodec.decodeSegment(0, bytes) }
        assertThrows(IllegalArgumentException::class.java) { JournalCodec.decodeSegment(0, bytes.also { it[0] = 0 }) }
    }

    // ── the entry cap: whatever `of` builds fits, and only an entry that would not fit is cut ──────────────────────

    private val wholeAscii = setOf(JournalField.AMOUNT, JournalField.FEE, JournalField.TO, JournalField.FROM, JournalField.DIGEST)

    @Test fun theWorstCaseEntryFitsAndRoundTrips() {
        for (kind in JournalKind.entries) for (outcome in kind.outcomes) {
            val record = JournalWorstCase.record(kind, outcome)
            val entry = JournalEntry(Long.MAX_VALUE, record)
            val bytes = JournalCodec.encodeEntry(entry)
            assertTrue("$kind/$outcome: ${bytes.size} bytes", bytes.size <= JournalCodec.MAX_ENTRY_BYTES)
            assertEquals("$kind/$outcome", entry, JournalCodec.decodeEntry(bytes))
            assertEquals("$kind/$outcome: every item kept", JournalRecord.MAX_ITEMS, record.items.size)
        }
    }

    @Test fun theSchemaBudgetFitsTheCap() {
        fun scope(item: Boolean): Int {
            val fields = JournalField.entries.filter { it.allowedIn(item) }
            assertTrue("a field count is one byte", fields.size <= 255)
            return 1 + fields.sumOf { if (it.text) 1 + 2 + it.bound else 1 + 8 }
        }
        val budget = 1 + 8 + 8 + 1 + 1 + scope(item = false) + 1 + JournalRecord.MAX_ITEMS * scope(item = true)
        // Every text at its bound in ASCII is the budget itself: the sum above is the encoder's.
        val ascii = JournalWorstCase.record(fill = 'a')
        assertEquals(budget, JournalCodec.encodeEntry(JournalEntry(0, ascii)).size)
        assertTrue("every bound read as bytes: $budget", budget <= JournalCodec.MAX_ENTRY_BYTES)
    }

    // An all-ASCII record at every bound, grown to [size] bytes by widening item URNs: '中' adds two bytes, 'é' one.
    private fun grownTo(size: Int): Triple<Map<JournalField, String>, Map<JournalField, Long>, List<JournalItem>> {
        val (entryTexts, entryNumbers) = JournalWorstCase.fields(item = false, fill = 'a')
        val (itemTexts, itemNumbers) = JournalWorstCase.fields(item = true, fill = 'a')
        val base = JournalCodec.encodeEntry(JournalEntry(0, JournalWorstCase.record(fill = 'a'))).size
        var more = size - base
        val bound = JournalField.URN.bound
        val items = List(JournalRecord.MAX_ITEMS) {
            val add = minOf(more, 2 * bound)
            more -= add
            val urn = "中".repeat(add / 2) + "é".repeat(add % 2) + "a".repeat(bound - add / 2 - add % 2)
            JournalItem(itemTexts + (JournalField.URN to urn), itemNumbers)
        }
        assertEquals("grown to $size", 0, more)
        return Triple(entryTexts, entryNumbers, items)
    }

    @Test fun aFittingEntryIsNeverCut() {
        val (entryTexts, entryNumbers) = JournalWorstCase.fields(item = false, fill = 'a')
        val (itemTexts, itemNumbers) = JournalWorstCase.fields(item = true, fill = 'a')
        val items = List(JournalRecord.MAX_ITEMS) { JournalItem(itemTexts, itemNumbers) }
        val ascii = JournalRecord.of(1, JournalKind.TX_SIGN, JournalOutcome.SIGNED, entryTexts, entryNumbers, items)
        assertEquals("all ASCII at every bound", JournalRecord(1, JournalKind.TX_SIGN, JournalOutcome.SIGNED, entryTexts, entryNumbers, items), ascii)

        val (texts, numbers, atCap) = grownTo(JournalCodec.MAX_ENTRY_BYTES)
        val exact = JournalRecord.of(1, JournalKind.TX_SIGN, JournalOutcome.SIGNED, texts, numbers, atCap)
        assertEquals("multi-byte, exactly at the cap", JournalRecord(1, JournalKind.TX_SIGN, JournalOutcome.SIGNED, texts, numbers, atCap), exact)
        assertEquals(JournalCodec.MAX_ENTRY_BYTES, JournalCodec.encodeEntry(JournalEntry(1, exact)).size)

        val (_, _, past) = grownTo(JournalCodec.MAX_ENTRY_BYTES + 1)
        val cut = JournalRecord.of(1, JournalKind.TX_SIGN, JournalOutcome.SIGNED, texts, numbers, past)
        assertTrue("one byte past the cap fits", JournalCodec.encodeEntry(JournalEntry(1, cut)).size <= JournalCodec.MAX_ENTRY_BYTES)
        assertEquals("only the multi-byte texts are cut", past.map { it.texts - JournalField.URN }, cut.items.map { it.texts - JournalField.URN })
        assertEquals(texts, cut.texts)
        assertTrue(cut.items.any { it.texts.getValue(JournalField.URN).last() == CUT_MARK })
    }

    @Test fun anOverflowCutKeepsAsciiWhole() {
        val record = JournalWorstCase.record(ascii = wholeAscii)
        assertTrue(JournalCodec.encodeEntry(JournalEntry(1, record)).size <= JournalCodec.MAX_ENTRY_BYTES)
        for ((field, value) in JournalWorstCase.texts(record)) {
            if (field in wholeAscii) {
                assertEquals("$field whole", "7".repeat(field.bound), value)
            } else {
                assertTrue("$field within its bound in bytes", JournalWorstCase.utf8(value) <= field.bound)
                assertEquals("$field marked", CUT_MARK, value.last())
            }
        }
        assertEquals("the entry's texts are cut too", setOf(true), record.texts.values.map { it.last() == CUT_MARK }.toSet())
    }

    @Test fun aByteCutNeverSplitsACodePoint() {
        val bound = 32
        for (wide in listOf("😀", "中", "é")) for (k in 20..bound) {
            val value = "a".repeat(k) + wide + "中".repeat(10)
            val cut = JournalRecord.cutBytes(value, bound)
            val kept = cut.dropLast(1)
            assertEquals("$wide at $k: marked", CUT_MARK, cut.last())
            assertTrue("$wide at $k: ${JournalWorstCase.utf8(cut)} bytes", JournalWorstCase.utf8(cut) <= bound)
            assertTrue("$wide at $k: a prefix", value.startsWith(kept))
            assertEquals("$wide at $k: whole code points", kept, String(kept.toByteArray(Charsets.UTF_8), Charsets.UTF_8))
            val next = String(Character.toChars(value.codePointAt(kept.length)))
            assertTrue("$wide at $k: as much as fits", JournalWorstCase.utf8(kept + next + CUT_MARK) > bound)
        }
        val exact = "中".repeat(10) + "aa"
        assertEquals("exactly the bound is kept", exact, JournalRecord.cutBytes(exact, bound))
        assertEquals("中".repeat(9) + CUT_MARK, JournalRecord.cutBytes(exact + "a", bound))
        assertEquals("ascii", "a".repeat(bound), JournalRecord.cutBytes("a".repeat(bound), bound))
    }

    @Test fun encodedSizeIsTheEncodersSize() {
        val records = JournalKind.entries.flatMap { kind -> kind.outcomes.map { full(kind, it) } } + listOf(
            JournalRecord(1, JournalKind.PAIR, JournalOutcome.PAIRED),
            JournalWorstCase.record(fill = 'a'),
            JournalRecord(1, JournalKind.PAIR, JournalOutcome.PAIRED, texts = mapOf(JournalField.PEER_NAME to "\uD800x\uDC00")),
            JournalRecord(2, JournalKind.TX_SIGN, JournalOutcome.SIGNED, items = listOf(JournalItem(), JournalItem())),
        )
        for (r in records) for (seq in listOf(0L, Long.MAX_VALUE)) {
            assertEquals("${r.kind}/${r.outcome}", JournalCodec.encodeEntry(JournalEntry(seq, r)).size, JournalCodec.encodedSize(r))
        }
    }

    @Test fun aV1SegmentStillReads() {
        // Laid out by hand from the format: a pairing, and a signature whose wallet name is multi-byte.
        val golden = hex(
            "010000000000000040000200520100000000000000400000018bcfe5687b041003030020303132333435363738396162" +
                "636465663031323334353637383961626364656604000e4f6666696365206465736b746f700500000000000000010000" +
                "d30100000000000000410000018bcfe569c8010203020015d09ad0bed188d0b5d0bbd191d0ba20e4b8ade69687060000" +
                "00000000000707000b6e743a65766d3a63693a31010429002a3078313131313131313131313131313131313131313131" +
                "313131313131313131313131313131313131312a004e3131353739323038393233373331363139353432333537303938" +
                "353030383638373930373835333236393938343636353634303536343033393435373538343030373931333132393633" +
                "393933352b0005746f6b656e2d00053231303030",
        )
        val pair = JournalRecord.of(
            1_700_000_000_123L, JournalKind.PAIR, JournalOutcome.PAIRED,
            texts = mapOf(JournalField.PEER_ID to "0123456789abcdef0123456789abcdef", JournalField.PEER_NAME to "Office desktop"),
            numbers = mapOf(JournalField.TRANSPORT to 1L),
        )
        val sign = JournalRecord.of(
            1_700_000_000_456L, JournalKind.TX_SIGN, JournalOutcome.SIGNED,
            texts = mapOf(JournalField.WALLET_NAME to "Кошелёк 中文", JournalField.NETWORK to "nt:evm:ci:1"),
            numbers = mapOf(JournalField.REQ_ID to 7L),
            items = listOf(
                JournalItem(
                    mapOf(
                        JournalField.TO to "0x" + "1".repeat(40), JournalField.AMOUNT to uint256Max,
                        JournalField.UNIT to "token", JournalField.FEE to "21000",
                    ),
                ),
            ),
        )
        val entries = listOf(JournalEntry(64, pair), JournalEntry(65, sign))
        assertEquals(entries, JournalCodec.decodeSegment(64, golden))
        assertTrue("written again byte for byte", golden.contentEquals(JournalCodec.encodeSegment(64, entries)))
    }

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    @Test fun theImportantFilterKeepsDecisionsAndDropsTheTechnicalEnds() {
        fun important(kind: JournalKind, outcome: JournalOutcome) = JournalRecord(1, kind, outcome).important
        assertTrue(important(JournalKind.TX_SIGN, JournalOutcome.SIGNED))
        assertTrue(important(JournalKind.TX_SIGN, JournalOutcome.APPROVED))
        assertTrue(important(JournalKind.MSG_SIGN, JournalOutcome.DECLINED))
        assertTrue(important(JournalKind.TX_SIGN, JournalOutcome.JOURNAL_REFUSED))
        assertFalse(important(JournalKind.TX_SIGN, JournalOutcome.TIMED_OUT))
        assertFalse(important(JournalKind.TX_SIGN, JournalOutcome.LINK_CLOSED))
        assertFalse(important(JournalKind.TX_BROADCAST, JournalOutcome.REPORTED))
        assertFalse(important(JournalKind.ADDRESS_VERIFY, JournalOutcome.CONFIRMED))
        assertFalse(important(JournalKind.WALLET_RENAME, JournalOutcome.RENAMED))
        assertFalse(important(JournalKind.WALLET_MARK, JournalOutcome.MARKED_COLD))
        assertFalse(important(JournalKind.WALLET_MARK, JournalOutcome.MARKED_HOT))
        assertTrue(important(JournalKind.PAIR, JournalOutcome.SAS_REFUSED))
        assertTrue(important(JournalKind.WALLET_DELETE, JournalOutcome.DELETED))
        assertTrue(important(JournalKind.UNLOCK_LOCKOUT, JournalOutcome.LOCKED_OUT))
        for (kind in JournalKind.entries) assertTrue("$kind", kind.outcomes.containsAll(kind.important))
    }

    @Test fun theCodesOnDiskAreUniqueAndFixed() {
        for (codes in listOf(JournalKind.entries.map { it.code }, JournalOutcome.entries.map { it.code },
            JournalField.entries.map { it.code })) {
            assertEquals(codes.size, codes.toSet().size)
            assertTrue(codes.all { it in 1..255 })
        }
        assertEquals((1..18).toList(), JournalKind.entries.map { it.code })
        assertEquals((1..35).toList(), JournalOutcome.entries.map { it.code })
        assertEquals(1, JournalField.WALLET_ID.code)
        assertEquals(46, JournalField.DIGEST.code)
    }

    @Test fun aRecordCarriesOnlyTextNumbersAndItsVocabulary() {
        val allowed = setOf(Long::class.javaPrimitiveType, JournalKind::class.java, JournalOutcome::class.java,
            Map::class.java, List::class.java)
        for (type in listOf(JournalRecord::class.java, JournalItem::class.java, JournalEntry::class.java)) {
            for (c in type.declaredConstructors) for (p in c.parameterTypes) {
                assertTrue("$type takes $p", p in allowed || p == JournalRecord::class.java ||
                    p == Int::class.javaPrimitiveType || p.name == "kotlin.jvm.internal.DefaultConstructorMarker")
            }
        }
    }
}
