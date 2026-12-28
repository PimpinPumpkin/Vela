package app.vela.ui

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The 11-28 motion rules from a recorded feed replay: never reverse, never catch up past 80 km/h,
 * speed over a 90 s window, the right pass of an out-and-back shape, trains from Transitous beside
 * a bus-only feed. Davis, California.
 */
class VehicleMotionReplayTest {

    private val degM = 6_371_000.0 * Math.PI / 180.0
    private val lat0 = 38.5449

    @Test fun drawnAheadWithNoSpeedStandsInsteadOfRollingBack() {
        // A stopped vehicle drawn ahead of its fix settles onto it in at most 30 s (it used to stand off it, infinite decay).
        assertEquals(30.0, VehicleMotion.decayS(400.0, 0.0), 1e-9)
        assertEquals(400.0, VehicleMotion.eased(400.0, 0.0, VehicleMotion.decayS(400.0, 0.0)), 1e-9)
        assertEquals(200.0, VehicleMotion.eased(400.0, 15.0, VehicleMotion.decayS(400.0, 0.0)), 1e-9) // a glide, half way at half time
        assertEquals(0.0, VehicleMotion.eased(400.0, 31.0, VehicleMotion.decayS(400.0, 0.0)), 1e-9)
        assertEquals(2.5, VehicleMotion.decayS(20.0, 0.0), 1e-9) // a short gap settles quickly
    }

    @Test fun drawnAheadSlowsDownAtMostToAStop() {
        for (v in listOf(0.5, 3.0, 8.0, 19.0)) for (gap in listOf(20.0, 300.0, 800.0)) {
            val d = VehicleMotion.decayS(gap, v)
            // The smoothstep's peak rate is 1.5 * gap / d: never above the speed, so the sum never goes negative.
            assertTrue("v=$v gap=$gap", 1.5 * gap / d <= v + 1e-9)
        }
    }

    @Test fun catchingUpNeverPassesEightyKmhUnlessTheVehicleDoes() {
        for (v in listOf(0.0, 5.0, 12.2, 20.0)) for (gap in listOf(-50.0, -400.0, -1_900.0)) {
            val d = VehicleMotion.decayS(gap, v)
            val peak = v + 1.5 * Math.abs(gap) / d
            assertTrue("v=$v gap=$gap peak=$peak", peak <= Math.max(VehicleMotion.CATCHUP_TOP_MPS, v + VehicleMotion.MIN_CATCHUP_MPS) + 1e-9)
        }
        // A vehicle already at 25 m/s catches up 2 m/s faster, no more.
        val d = VehicleMotion.decayS(-200.0, 25.0)
        assertEquals(2.0, 1.5 * 200.0 / d, 1e-9)
    }

    @Test fun speedComesFromTheNinetySecondWindow() {
        val hd = doubleArrayOf(0.0, 500.0, 900.0, 900.0)
        val ht = longArrayOf(1000L, 1030L, 1060L, 1090L)
        // New fix at 1120 s, still at 900 m (standing at a stop): the newest fix at least 90 s old is the
        // one at 1030 s (500 m), so 400 m in 90 s, not the last pair's 0 or the burst's 16.7 m/s.
        assertEquals(400.0 / 90.0, VehicleMotion.windowSpeed(hd, ht, 4, 900.0, 1120L)!!, 1e-9)
        // Younger than the window: from the oldest kept fix.
        assertEquals(500.0 / 30.0, VehicleMotion.windowSpeed(hd, ht, 1, 500.0, 1030L)!!, 1e-9)
        assertNull(VehicleMotion.windowSpeed(hd, ht, 0, 500.0, 1030L))
        assertEquals(0.0, VehicleMotion.windowSpeed(hd, ht, 4, 100.0, 1200L)!!, 1e-9) // never negative
    }

    // ---- An out-and-back street: east 2 km, a U-turn loop, and back west 4 m beside it ----

    private fun lngAt(m: Double) = -121.80 + m / (degM * Math.cos(Math.toRadians(lat0)))
    private val backLat = lat0 + 4.0 / degM

    private fun outAndBack(): LiveVehicles.ShapeTrack {
        val pts = listOf(LatLng(lat0, lngAt(0.0)), LatLng(lat0, lngAt(2_000.0)), LatLng(backLat, lngAt(2_000.0)), LatLng(backLat, lngAt(0.0)))
        val (cum, total) = VehicleTrack.trackLengths(pts)
        return LiveVehicles.ShapeTrack(pts, cum.toDoubleArray(), total)
    }

    private fun withFeed(block: (LiveVehicles.Feed) -> Unit) {
        val feed = LiveVehicles.Feed("davis-outback", 38.3, -122.0, 38.9, -121.2, "", "")
        LiveVehicles.glides.clear()
        LiveVehicles.indexes[feed.id] = mapOf("t1" to LiveVehicles.TripInfo("5", 3, "Davis", "s1"))
        LiveVehicles.shapeIndexes[feed.id] = mapOf("s1" to outAndBack())
        try { block(feed) } finally {
            LiveVehicles.glides.clear()
            LiveVehicles.indexes.remove(feed.id)
            LiveVehicles.shapeIndexes.remove(feed.id)
            LiveVehicles.feedHasRail.remove(feed.id)
        }
    }

    /** A fix on the WESTBOUND street (the shape's way back), [m] meters from the west end, 2 m north of it. */
    private fun westFix(m: Double, ts: Long) = LiveVehicles.Fix("v1", "t1", "5", backLat + 2.0 / degM, lngAt(m), ts)

    @Test fun passesOfAnOutAndBackShapeAreBothFound() {
        val t = outAndBack()
        val passes = VehicleTrack.shapePasses(lat0 + 3.0 / degM, lngAt(1_000.0), t.pts, t.cumM, 60.0)
        assertEquals(2, passes.size)
        // Nearest first: the way back (1 m off) before the way out (3 m off).
        assertTrue(passes[0].offM < passes[1].offM)
        assertEquals(t.totalM - 1_000.0, passes[0].distM, 1.0)
        assertEquals(1_000.0, passes[1].distM, 1.0)
    }

    @Test fun aBusSeatedOnTheWrongPassIsReseatedAndKeepsGoingForward() = withFeed { feed ->
        // Driving west on the way back. The first fix sits 2 m from the westbound line and 6 m from the eastbound
        // one, but the projection is made near the eastbound start of the shape by a nudge: put the first fix
        // exactly between, so the nearer-pass pick may be either; then force the wrong pass by hand.
        LiveVehicles.acceptInto(feed, listOf(westFix(1_500.0, 1000L)), 1000L, 10_000L, 1000.0)
        val g = LiveVehicles.glides.getValue("v1")
        val t = outAndBack()
        // Seat it on the eastbound pass (what a first fix without a direction can do).
        g.predD0 = 1_500.0; g.predD1 = 1_500.0; g.predOff0 = 6.0; g.predOff1 = 6.0; g.predSpeed = 0.0
        val seat0 = g.seatGen
        // 30 s later it is 300 m farther west: on the eastbound pass that reads 300 m BACKWARDS.
        LiveVehicles.acceptInto(feed, listOf(westFix(1_200.0, 1030L)), 1030L, 40_000L, 1030.0)
        assertNotEquals("re-seated", seat0, g.seatGen)
        val wayBack1200 = t.totalM - 1_200.0
        assertEquals(wayBack1200, g.predD1, 5.0)
        assertEquals(10.0, g.predSpeed, 0.5)
        // From here it never moves backwards along its track.
        var prev = LiveVehicles.predictedAlong(g, 40_000L, 1030.0)
        var t2 = 40_050L
        while (t2 <= 100_000L) {
            val d = LiveVehicles.predictedAlong(g, t2, 1030.0 + (t2 - 40_000L) / 1000.0)
            assertTrue("never backwards at $t2", d >= prev - 1e-6)
            prev = d; t2 += 50L
        }
    }

    @Test fun aBusDrivingForwardOnItsPassIsNotReseated() = withFeed { feed ->
        LiveVehicles.acceptInto(feed, listOf(westFix(1_500.0, 1000L)), 1000L, 10_000L, 1000.0)
        val g = LiveVehicles.glides.getValue("v1")
        val seat0 = g.seatGen
        LiveVehicles.acceptInto(feed, listOf(westFix(1_200.0, 1030L)), 1030L, 40_000L, 1030.0)
        assertEquals(seat0, g.seatGen)
        assertEquals(10.0, g.predSpeed, 0.5)
    }

    @Test fun aBusOnlyFeedLeavesTheTrainsToTransitous() = withFeed { feed ->
        LiveVehicles.acceptInto(feed, listOf(westFix(1_500.0, 1000L)), 1000L, 10_000L, 1000.0)
        assertFalse(LiveVehicles.feedHasRail.getValue(feed.id))
        LiveVehicles.indexes[feed.id] = mapOf("t1" to LiveVehicles.TripInfo("Blue", 0, "Downtown", "s1"))
        LiveVehicles.acceptInto(feed, listOf(westFix(1_400.0, 1030L)), 1030L, 40_000L, 1030.0)
        assertTrue(LiveVehicles.feedHasRail.getValue(feed.id))
        assertTrue(LiveVehicles.isRailType(900))
        assertFalse(LiveVehicles.isRailType(3))
        assertFalse(LiveVehicles.isRailType(700))
    }
}
