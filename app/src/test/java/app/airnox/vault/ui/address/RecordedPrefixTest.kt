package app.airnox.vault.ui.address

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** A chain's recorded addresses read back past the core's page limit: the core refuses a page of more than 100
 * leaves, and a refusal read as "nothing recorded" would put the next receiving address on an index already given
 * out. */
class RecordedPrefixTest {

    /** The core's answer, faked with its own rule: a page of 1..100 leaves, else a refusal (null). */
    private class CoreLike(
        private val declinesChange: Boolean = false,
        private val refusesFrom: Int = Int.MAX_VALUE,
    ) : AddressCoordinates {
        val asks = mutableListOf<Pair<Int, Int>>()
        override fun batchUrns(
            walletId: String,
            chainKey: String,
            account: Int,
            change: Boolean,
            start: Int,
            count: Int,
        ): List<String>? {
            asks += start to count
            if (count !in 1..100 || (change && declinesChange) || start >= refusesFrom) return null
            return (start until start + count).map { urn(it, change) }
        }
    }

    private fun read(core: CoreLike, recorded: Set<String>, bound: Int = recorded.size, change: Boolean = false) =
        recordedPrefix(core, "wi:test", "evm", account = 0, change = change, bound = bound) { it in recorded }

    @Test
    fun `101 recorded addresses read back whole and in order`() {
        val recorded = (0..100).map { urn(it) }
        val core = CoreLike()
        assertEquals(recorded, read(core, recorded.toSet()))
        assertEquals(listOf(0 to 100, 100 to 1), core.asks)
    }

    @Test
    fun `250 receiving addresses beside three change ones read back whole, and the next index is free`() {
        val receiving = (0 until 250).map { urn(it) }
        val all = receiving.toSet() + (0 until 3).map { urn(it, change = true) }
        val core = CoreLike()
        val prefix = read(core, all)
        assertEquals(receiving, prefix)
        assertEquals("pages of at most 100, up to the chain's whole count", listOf(0 to 100, 100 to 100, 200 to 53), core.asks)
        assertFalse("the next receiving index is the count, never a recorded one", urn(prefix.size) in all)
    }

    @Test
    fun `a gap ends the prefix and nothing past it is asked`() {
        val recorded = (0 until 250).filter { it != 50 }.map { urn(it) }.toSet()
        val core = CoreLike()
        assertEquals((0 until 50).map { urn(it) }, read(core, recorded))
        assertEquals(listOf(0 to 100), core.asks)
    }

    @Test
    fun `a branch the family declines has nothing recorded`() {
        val recorded = (0 until 150).map { urn(it) }.toSet()
        val core = CoreLike(declinesChange = true)
        assertTrue(read(core, recorded, change = true).isEmpty())
        assertEquals(listOf(0 to 100), core.asks)
    }

    @Test
    fun `a refused page past the first is an error, never an empty answer`() {
        val recorded = (0 until 150).map { urn(it) }.toSet()
        assertThrows(IllegalStateException::class.java) { read(CoreLike(refusesFrom = 100), recorded) }
    }

    @Test
    fun `nothing recorded asks nothing`() {
        val core = CoreLike()
        assertTrue(read(core, emptySet()).isEmpty())
        assertTrue(core.asks.isEmpty())
    }
}

/** A leaf's URN in the fake core: the branch and the index, which is all a prefix is read by. */
private fun urn(index: Int, change: Boolean = false) = "urn:test:${if (change) 1 else 0}:$index"
