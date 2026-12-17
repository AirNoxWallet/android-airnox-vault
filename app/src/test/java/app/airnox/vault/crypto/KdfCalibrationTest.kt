package app.airnox.vault.crypto

import app.airnox.vault.crypto.SeedKeystore.KdfCost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** The calibration rule: INTERACTIVE's memory always, passes for about a second, inside [floor, seal ceiling] and
 * never past the core's 8-pass seal cap; and the six native values the bounds are read from. */
class KdfCalibrationTest {
    private val mib = 1L shl 20
    private val bounds = SeedKeystore.CostBounds(
        floor = KdfCost(2, 64 * mib),
        sealCeiling = KdfCost(8, 64 * mib),
        openCeiling = KdfCost(16, 256 * mib),
    )

    private fun chosenFor(probeMs: Long?, within: SeedKeystore.CostBounds = bounds): Pair<KdfCost, List<KdfCost>> {
        val asked = mutableListOf<KdfCost>()
        val cost = KdfCalibration.choose(within) { asked += it; probeMs }
        return cost to asked
    }

    @Test fun theProbeRunsTwoPassesAtTheSealMemory() {
        val (_, asked) = chosenFor(200)
        assertEquals(listOf(KdfCost(2, 64 * mib)), asked)
    }

    @Test fun passesFillAboutASecond() {
        assertEquals(KdfCost(8, 64 * mib), chosenFor(250).first) // 125 ms a pass
        assertEquals(KdfCost(5, 64 * mib), chosenFor(400).first) // 200 ms a pass
    }

    @Test fun aSlowDeviceStaysAtTheFloor() {
        assertEquals(KdfCost(2, 64 * mib), chosenFor(1_500).first)
        assertEquals(KdfCost(2, 64 * mib), chosenFor(5_000).first)
    }

    @Test fun aFastDeviceStopsAtTheSealCap() {
        assertEquals(KdfCost(8, 64 * mib), chosenFor(60).first) // 30 ms a pass would ask 33
        assertEquals(KdfCost(8, 64 * mib), chosenFor(0).first)
    }

    @Test fun theCapIsEightPassesExactly() {
        assertEquals(KdfCost(7, 64 * mib), chosenFor(266).first) // 133 ms a pass: 7, under the cap
        assertEquals(KdfCost(8, 64 * mib), chosenFor(248).first) // 124 ms a pass: 8, at the cap
        assertEquals(KdfCost(8, 64 * mib), chosenFor(222).first) // 111 ms a pass would ask 9
    }

    @Test fun theCapHoldsAgainstAWiderSealCeiling() {
        // Bounds that let a seal take the open ceiling's 16 passes still get 8: the core would refuse a ninth.
        val wide = bounds.copy(sealCeiling = KdfCost(16, 64 * mib))
        assertEquals(KdfCost(8, 64 * mib), chosenFor(60, wide).first)
        assertEquals(KdfCalibration.SEAL_MAX_PASSES, chosenFor(0, wide).first.opsLimit)
    }

    @Test fun aLowerSealCeilingStillWins() {
        val narrow = bounds.copy(sealCeiling = KdfCost(4, 64 * mib))
        assertEquals(KdfCost(4, 64 * mib), chosenFor(60, narrow).first)
    }

    @Test fun theBoundsAreReadFromSixNativeValues() {
        val b = SeedKeystore.CostBounds.of(longArrayOf(2, 64 * mib, 8, 64 * mib, 16, 64 * mib))
        assertEquals(KdfCost(2, 64 * mib), b.floor)
        assertEquals(KdfCost(8, 64 * mib), b.sealCeiling)
        assertEquals(KdfCost(16, 64 * mib), b.openCeiling)
        assertThrows(IllegalArgumentException::class.java) { SeedKeystore.CostBounds.of(longArrayOf(2, 64 * mib, 16, 64 * mib, 64 * mib)) }
    }

    @Test fun noMemoryForTheProbeLeavesTheFloor() {
        assertEquals(bounds.floor, chosenFor(null).first)
    }

    @Test fun memoryNeverExceedsTheSealCeilingWhateverTheOpenCeiling() {
        for (ms in listOf(0L, 100L, 1_000L, 10_000L)) assertEquals(64 * mib, chosenFor(ms).first.memLimit)
    }
}
