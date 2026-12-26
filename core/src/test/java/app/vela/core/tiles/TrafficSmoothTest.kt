package app.vela.core.tiles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrafficSmoothTest {
    /** One sample per 10 m; [spec] is `class x count` pairs. */
    private fun seq(vararg spec: Pair<Int, Int>): IntArray = spec.flatMap { (c, n) -> List(n) { c } }.toIntArray()
    private fun runCount(a: IntArray) = a.indices.count { it == 0 || a[it] != a[it - 1] }
    private fun smooth(a: IntArray, minM: Double = 120.0) = TrafficSmooth.smooth(a, 10.0, minM)

    @Test fun alternatingSpeckleBecomesOneRun() {
        val a = IntArray(60) { if (it % 4 == 3) 3 else if (it % 4 == 1) 2 else 1 }
        assertTrue(runCount(a) > 30)
        val out = smooth(a)
        assertTrue("runs ${runCount(out)}", runCount(out) <= 2) // long runs only, none under the 120 m minimum
        var i = 0
        while (i < out.size) { var j = i; while (j + 1 < out.size && out[j + 1] == out[i]) j++; assertTrue(j - i + 1 >= 12); i = j + 1 }
    }

    @Test fun aRealRedStretchSurvives() {
        val out = smooth(seq(1 to 40, 3 to 30, 1 to 40))
        assertEquals(3, runCount(out))
        assertEquals(30, out.count { it == 3 })
    }

    @Test fun aFortyMeterAmberBlipDisappears() {
        val out = smooth(seq(1 to 40, 2 to 4, 1 to 40))
        assertEquals(1, runCount(out))
        assertTrue(out.all { it == 1 })
    }

    @Test fun aShortNoDataGapInsideARunIsBridged() {
        val out = smooth(seq(1 to 30, 0 to 5, 1 to 30))
        assertTrue(out.all { it == 1 })
    }

    @Test fun aLongGapStays() {
        val out = smooth(seq(1 to 30, 0 to 20, 1 to 30))
        assertEquals(20, out.count { it == 0 })
    }

    @Test fun aShortWorseRunBetweenDifferentNeighborsTakesTheWorseNeighbor() {
        val out = smooth(seq(1 to 40, 4 to 3, 2 to 40))
        assertTrue(out.none { it == 4 })
        assertEquals(40 + 3, out.count { it == 2 }) // worse than both: takes the worse of the two (amber)
        assertEquals(40, out.count { it == 1 })
    }

    @Test fun aShortMiddleRunTakesTheLongerNeighborWhenNotWorseThanBoth() {
        val out = smooth(seq(3 to 50, 1 to 3, 2 to 20))
        assertEquals(53, out.count { it == 3 })
        assertEquals(20, out.count { it == 2 })
    }

    @Test fun hysteresisHalvesTheHoldForATwoClassChange() {
        // 7 samples = 70 m: a one-class change (green to amber) needs 120 m and goes, a green-to-red change needs 60 m and holds
        assertTrue(smooth(seq(1 to 40, 2 to 7, 1 to 40)).all { it == 1 })
        val out = smooth(seq(1 to 40, 3 to 7, 1 to 40))
        assertEquals(7, out.count { it == 3 })
        // the same 70 m run between a worse and a better neighbor is a one-class change on one side: needs the full length
        assertTrue(smooth(seq(3 to 40, 2 to 7, 1 to 40)).count { it == 2 } == 0)
    }

    @Test fun minimumLengthScalesWithZoom() {
        assertEquals(120.0, TrafficSmooth.minRunMeters(11.0), 1e-9)
        assertEquals(120.0, TrafficSmooth.minRunMeters(12.0), 1e-9)
        assertEquals(90.0, TrafficSmooth.minRunMeters(13.0), 1e-9)
        assertEquals(60.0, TrafficSmooth.minRunMeters(14.0), 1e-9)
        assertEquals(60.0, TrafficSmooth.minRunMeters(17.0), 1e-9)
    }

    @Test fun aWholeShortRoadAndTheEdgesAreKept() {
        assertEquals(1, runCount(smooth(seq(3 to 4))))
        val out = smooth(seq(3 to 3, 1 to 40))
        assertTrue(out.all { it == 1 }) // a short end run joins its only neighbor
    }

    @Test fun noParametersLeavesTheSamplesAlone() {
        val a = seq(1 to 3, 3 to 1, 1 to 3)
        assertEquals(a.toList(), TrafficSmooth.smooth(a, 0.0, 0.0).toList())
    }

    @Test fun smallerRoadsJoinAsTheMapZoomsIn() {
        assertEquals(TrafficRoads.TRUNK, TrafficRoads.maxRank(7.0))
        assertEquals(TrafficRoads.PRIMARY, TrafficRoads.maxRank(12.9))
        assertEquals(TrafficRoads.SECONDARY, TrafficRoads.maxRank(13.0))
        assertEquals(TrafficRoads.SECONDARY, TrafficRoads.maxRank(14.4))
        assertEquals(TrafficRoads.TERTIARY, TrafficRoads.maxRank(14.5))
        assertTrue(TrafficRoads.isMajor(TrafficRoads.PRIMARY) && !TrafficRoads.isMajor(TrafficRoads.SECONDARY) && !TrafficRoads.isMajor(-1))
        assertEquals(-1, TrafficRoads.rank("minor"))
        assertEquals(-1, TrafficRoads.rank("service"))
    }

    @Test fun lineWidthByZoom() {
        assertEquals(2.5, TrafficRoads.lineWidthDp(9.0), 1e-9)
        assertEquals(2.5, TrafficRoads.lineWidthDp(11.0), 1e-9)
        assertEquals(3.5, TrafficRoads.lineWidthDp(14.0), 1e-9)
        assertEquals(5.0, TrafficRoads.lineWidthDp(17.0), 1e-9)
    }
}
