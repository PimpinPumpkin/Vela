package app.vela.core.transit

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Side offset and line snap for drawn transit vehicles (San Francisco grid, 37.77, -122.42). */
class VehiclePlacementTest {
    private val lat0 = 37.77
    private val lng0 = -122.42
    private val mLat = 111_320.0
    private val mLng = 111_320.0 * Math.cos(Math.toRadians(37.77))

    private fun p(eastM: Double, northM: Double) = LatLng(lat0 + northM / mLat, lng0 + eastM / mLng)

    @Test fun northboundShiftsEastInRightHandTraffic() {
        val out = VehiclePlacement.offsetRight(listOf(p(0.0, 0.0), p(0.0, 100.0), p(0.0, 200.0)), 2.0)
        for (q in out) assertEquals(2.0, (q.lng - lng0) * mLng, 0.01)
        assertEquals(0.0, (out[1].lat - lat0) * mLat - 100.0, 0.01)
    }

    @Test fun southboundShiftsWestSoTheTwoDirectionsSeparate() {
        val north = VehiclePlacement.offsetRight(listOf(p(0.0, 0.0), p(0.0, 100.0)), 1.75)
        val south = VehiclePlacement.offsetRight(listOf(p(0.0, 100.0), p(0.0, 0.0)), 1.75)
        val gap = (north[0].lng - south[1].lng) * mLng
        assertEquals(3.5, gap, 0.01)
    }

    @Test fun leftHandTrafficFlipsTheSide() {
        val out = VehiclePlacement.offsetRight(listOf(p(0.0, 0.0), p(0.0, 100.0)), VehiclePlacement.sideM(VehiclePlacement.KIND_ROAD, true))
        assertTrue((out[0].lng - lng0) * mLng < -1.7)
    }

    @Test fun cornerKeepsTheOffsetDistanceFromBothLegs() {
        // East 100 m then north 100 m (a left turn, so the right side is the outside): the corner moves to (102, -2) mitered.
        val line = listOf(p(0.0, 0.0), p(100.0, 0.0), p(100.0, 100.0))
        val out = VehiclePlacement.offsetRight(line, 2.0)
        assertEquals(2.0, Math.hypot((out[0].lng - lng0) * mLng, (out[0].lat - lat0) * mLat), 0.01)
        assertEquals(102.0, (out[1].lng - lng0) * mLng, 0.01)
        assertEquals(-2.0, (out[1].lat - lat0) * mLat, 0.01)
    }

    @Test fun sameVertexCountAndShortInputsPassThrough() {
        val line = listOf(p(0.0, 0.0), p(0.0, 50.0), p(10.0, 90.0), p(40.0, 120.0))
        assertEquals(line.size, VehiclePlacement.offsetRight(line, 1.75).size)
        val one = listOf(p(0.0, 0.0))
        assertTrue(one === VehiclePlacement.offsetRight(one, 2.0))
    }

    @Test fun snapMovesAFixOntoTheNearestRoadAndReadsItsDirection() {
        val road = listOf(p(-200.0, 0.0), p(200.0, 0.0)) // an east-west street
        val cross = listOf(p(0.0, -200.0), p(0.0, 200.0)) // a street 40 m away is not nearer
        val s = VehiclePlacement.snap(lat0 + 12.0 / mLat, lng0 + 3.0 / mLng, listOf(cross.map { LatLng(it.lat, it.lng + 40.0 / mLng) }, road), VehiclePlacement.SNAP_ROAD_M)
        assertNotNull(s)
        assertEquals(12.0, s!!.distM, 0.01)
        assertEquals(lat0, s.lat, 1e-7)
        assertEquals(90.0, s.bearing, 0.01)
    }

    @Test fun aFixFartherThanTheSnapRadiusStaysFree() {
        val road = listOf(p(-200.0, 0.0), p(200.0, 0.0))
        assertNull(VehiclePlacement.snap(lat0 + 30.0 / mLat, lng0, listOf(road), VehiclePlacement.SNAP_ROAD_M))
        assertNull(VehiclePlacement.snap(lat0 + 16.0 / mLat, lng0, listOf(road), VehiclePlacement.SNAP_RAIL_M))
    }

    // Two parallel tracks 4 m apart running north: the west one at x = 0, the east one at x = 4.
    private val west = listOf(p(0.0, -100.0), p(0.0, 100.0))
    private val east = listOf(p(4.0, -100.0), p(4.0, 100.0))

    @Test fun onTheWestTrackNorthboundTheOtherTrackIsOnTheRight() {
        val q = p(0.3, 0.0)
        assertEquals(1, VehiclePlacement.parallelSide(q.lat, q.lng, 0.0, listOf(west, east)))
    }

    @Test fun onTheEastTrackNorthboundTheOtherTrackIsOnTheLeft() {
        val q = p(4.0, 10.0)
        assertEquals(-1, VehiclePlacement.parallelSide(q.lat, q.lng, 0.0, listOf(west, east)))
    }

    @Test fun southboundFlipsTheAnswerAndACenterlineVehicleAbstains() {
        val q = p(0.0, 0.0)
        assertEquals(-1, VehiclePlacement.parallelSide(q.lat, q.lng, 180.0, listOf(west, east)))
        val mid = p(2.0, 0.0) // between the tracks, on neither
        assertEquals(0, VehiclePlacement.parallelSide(mid.lat, mid.lng, 0.0, listOf(west, east)))
        assertEquals(0, VehiclePlacement.parallelSide(q.lat, q.lng, 0.0, listOf(west))) // a single track has no pair
    }

    @Test fun aCrossingLineIsNotAParallelTrack() {
        val cross = listOf(p(-50.0, 4.0), p(50.0, 4.0))
        val q = p(0.0, 0.0)
        assertEquals(0, VehiclePlacement.parallelSide(q.lat, q.lng, 0.0, listOf(west, cross)))
    }

    @Test fun evidenceNeedsFiveAgreeingVotes() {
        val e = VehiclePlacement.RailEvidence()
        repeat(4) { e.vote(-1) }
        assertEquals(0, e.runSide)
        e.vote(-1)
        assertEquals(1, e.runSide) // the other track is on the left every time: right-hand running
        val mixed = VehiclePlacement.RailEvidence()
        repeat(5) { mixed.vote(1) }
        assertEquals(-1, mixed.runSide)
        repeat(3) { mixed.vote(-1) }
        assertEquals(0, mixed.runSide) // 5 of 8 is under 80 percent
    }
}
