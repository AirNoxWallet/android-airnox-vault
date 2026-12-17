package app.airnox.vault.chain

import app.airnox.vault.chain.HumanHashInput.Canonical
import app.airnox.vault.chain.HumanHashInput.Kind
import app.airnox.vault.chain.HumanHashPictureVectors.LIBRARY_BECH32
import app.airnox.vault.chain.HumanHashPictureVectors.LIBRARY_BECH32_BINARY_TAG
import app.airnox.vault.chain.HumanHashPictureVectors.LIBRARY_BECH32_TEXT_TAG
import io.github.censync.hh.BaseDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** The digest cache behind [HumanHashPicture.fingerprint]: a hit skips the slow step, the bound holds, and above
 * all the KIND is part of the key, so a text input and a binary input with the same bytes never share a picture. */
class HumanHashDigestCacheTest {

    private fun input(n: Int, kind: Kind = Kind.BINARY) = Canonical(kind, byteArrayOf(n.toByte(), (n shr 8).toByte()))

    private fun counting(): Pair<(Canonical) -> BaseDigest, () -> Int> {
        var calls = 0
        val compute = { c: Canonical -> calls++; HumanHashPicture.baseDigest(c) }
        return compute to { calls }
    }

    @Test
    fun `a second look at one input does not compute it again`() {
        val cache = HumanHashDigestCache(4)
        val (compute, calls) = counting()
        val first = cache.get(input(1), compute)
        val again = cache.get(Canonical(Kind.BINARY, input(1).bytes()), compute) // an equal input, not the same one
        assertSame(first, again)
        assertEquals(1, calls())
    }

    @Test
    fun `text and binary with the same bytes are two entries with two digests`() {
        val cache = HumanHashDigestCache(4)
        val (compute, calls) = counting()
        val bytes = byteArrayOf(0x74, 0x62, 0x31)
        val text = cache.get(Canonical(Kind.TEXT, bytes), compute)
        val binary = cache.get(Canonical(Kind.BINARY, bytes), compute)
        assertEquals(2, calls())
        assertEquals(2, cache.size)
        assertEquals(HumanHashPicture.baseDigest(Canonical(Kind.TEXT, bytes)), text)
        assertEquals(HumanHashPicture.baseDigest(Canonical(Kind.BINARY, bytes)), binary)
        assertNotSame(text, binary)
        assert(text != binary)
    }

    @Test
    fun `the process-wide cache keeps hh-cpp's text and binary tags apart`() {
        // The same pair through the shared cache in either order: whichever kind is asked first must not become the
        // answer for the other.
        val text = HumanHashInput.of(NetworkType.BITCOIN, LIBRARY_BECH32)!!
        val binary = Canonical(Kind.BINARY, text.bytes())
        repeat(2) {
            assertEquals(tag(LIBRARY_BECH32_BINARY_TAG), HumanHashPicture.displayTag(HumanHashPicture.fingerprint(binary)))
            assertEquals(tag(LIBRARY_BECH32_TEXT_TAG), HumanHashPicture.displayTag(HumanHashPicture.fingerprint(text)))
        }
    }

    @Test
    fun `it holds at most its capacity, and drops the least recently used first`() {
        val cache = HumanHashDigestCache(3)
        val (compute, calls) = counting()
        for (n in 1..3) cache.get(input(n), compute)
        cache.get(input(1), compute) // 1 is now the most recently used; 2 is the eldest
        cache.get(input(4), compute) // evicts 2
        assertEquals(3, cache.size)
        assertEquals(4, calls())
        cache.get(input(1), compute)
        cache.get(input(3), compute)
        cache.get(input(4), compute)
        assertEquals("1, 3 and 4 were kept", 4, calls())
        cache.get(input(2), compute)
        assertEquals("2 was the one dropped", 5, calls())
    }

    @Test
    fun `the picture's own cache is bounded`() {
        assertEquals(HumanHashPicture.DIGEST_CACHE_CAPACITY, 32)
        val before = HumanHashPicture.digests.size
        for (n in 0 until HumanHashPicture.DIGEST_CACHE_CAPACITY + 5) {
            HumanHashPicture.fingerprint(input(1000 + n))
        }
        assertEquals(HumanHashPicture.DIGEST_CACHE_CAPACITY, HumanHashPicture.digests.size)
        assert(before <= HumanHashPicture.DIGEST_CACHE_CAPACITY)
    }

    @Test
    fun `threads that share it all get the right digest`() {
        val cache = HumanHashDigestCache(8)
        val inputs = (1..6).map { input(it) }
        val want = inputs.associateWith { HumanHashPicture.baseDigest(it) }
        val pool = Executors.newFixedThreadPool(4)
        val results = (0 until 48).map { i ->
            val c = inputs[i % inputs.size]
            pool.submit<Pair<Canonical, BaseDigest>> { c to cache.get(c, HumanHashPicture::baseDigest) }
        }
        pool.shutdown()
        assert(pool.awaitTermination(60, TimeUnit.SECONDS))
        for (r in results) {
            val (c, d) = r.get()
            assertEquals(want.getValue(c), d)
        }
        assertEquals(inputs.size, cache.size)
    }

    @Test
    fun `a cache must hold something`() {
        val refused = runCatching { HumanHashDigestCache(0) }.exceptionOrNull()
        assertEquals(IllegalArgumentException::class.java, refused?.javaClass)
        assertNull(runCatching { HumanHashDigestCache(1) }.exceptionOrNull())
    }

    private fun tag(six: String): String = six.substring(0, 3) + "-" + six.substring(3)
}
