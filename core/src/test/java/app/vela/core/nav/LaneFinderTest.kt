package app.vela.core.nav

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos

/**
 * Synthetic junction approaches on an abstract grid (37.0, -122.0): a road heading east along the x axis toward a
 * maneuver at x = 0, painted with 1 m dashes every 2.35 m, curbs and a crosswalk.
 */
class LaneFinderTest {
    private val lat0 = 37.0
    private val lng0 = -122.0
    private val kx = 111_320.0 * cos(Math.toRadians(lat0))
    private val ky = 110_540.0
    private fun p(x: Double, y: Double) = LatLng(lat0 + y / ky, lng0 + x / kx)
    private fun toXY(q: LatLng) = doubleArrayOf((q.lng - lng0) * kx, (q.lat - lat0) * ky)

    /** The route: from x = -160 east to the maneuver at x = 0, then 15 m north (the turn). */
    private val approach = listOf(p(-160.0, 0.0), p(0.0, 0.0), p(0.0, 15.0))
    private val maneuverAlong = 160.0

    private fun dashes(y: Double, from: Double, to: Double): List<LaneFinder.PaintLine> {
        val out = ArrayList<LaneFinder.PaintLine>()
        var x = from
        while (x + 1.0 <= to) { out += LaneFinder.PaintLine(LaneFinder.Kind.DASH, listOf(p(x, y), p(x + 1.0, y))); x += 2.35 }
        return out
    }
    private fun solid(kind: LaneFinder.Kind, y: Double, from: Double, to: Double) =
        LaneFinder.PaintLine(kind, listOf(p(from, y), p(to, y)))
    /** Crosswalk bars across the road between x0 and x0 + 3 m. */
    private fun crosswalk(x0: Double, yLo: Double, yHi: Double): List<List<LatLng>> {
        val bars = ArrayList<List<LatLng>>()
        var y = yLo
        while (y < yHi) { bars += listOf(p(x0, y), p(x0 + 3.0, y), p(x0 + 3.0, y + 0.5), p(x0, y + 0.5), p(x0, y)); y += 1.0 }
        return bars
    }

    /** A one-way road 13.5 m wide (four 3.4 m lanes), the route line down its middle. */
    private fun oneWay4(): List<LaneFinder.PaintLine> =
        listOf(solid(LaneFinder.Kind.CURB, 6.75, -200.0, -8.0), solid(LaneFinder.Kind.CURB, -6.75, -200.0, -8.0)) +
            dashes(3.375, -200.0, -14.0) + dashes(0.0, -200.0, -14.0) + dashes(-3.375, -200.0, -14.0)

    @Test fun `four lanes on a one-way road map onto the route's list`() {
        val r = LaneFinder.find(approach, maneuverAlong, listOf(false, false, true, true), oneWay4(), crosswalk(-12.0, -6.5, 6.5))
        assertNull(r.reason, r.reason)
        assertEquals(4, r.paintLanes)
        assertEquals("crosswalk", r.stopBy)
        // The stop is the crosswalk's near side, 12 m before the maneuver.
        assertEquals(maneuverAlong - 12.0, r.stopAlong, 1.0)
        assertEquals(1, r.highlight.size)
        val ring = r.highlight[0].map { toXY(it) }
        // The two right lanes: from the middle dash (y = 0) to the right curb (y = -6.75), inset 0.2 m.
        assertEquals(-0.2, ring.maxOf { it[1] }, 0.05)
        assertEquals(-6.55, ring.minOf { it[1] }, 0.05)
        // From the stop line back about 60 m.
        assertEquals(-12.5, ring.maxOf { it[0] }, 0.6)
        assertTrue(ring.minOf { it[0] } < -60.0)
        assertTrue(r.lengthM >= 50.0)
    }

    @Test fun `a lane count that disagrees with the route is a reason, never a guess`() {
        val r = LaneFinder.find(approach, maneuverAlong, listOf(true, false, false), oneWay4(), crosswalk(-12.0, -6.5, 6.5))
        assertTrue(r.highlight.isEmpty())
        assertEquals(4, r.paintLanes)
        assertNotNull(r.reason)
        assertTrue(r.reason!!, r.reason!!.contains("4") && r.reason!!.contains("3"))
    }

    @Test fun `a two-way road counts only this direction's lanes, right of the yellow line`() {
        // Route line on the center line; two lanes each way, 3.3 m wide; a bike lane (1.6 m) on the right edge.
        val lines = listOf(
            solid(LaneFinder.Kind.CENTER, 0.0, -200.0, -14.0),
            solid(LaneFinder.Kind.CURB, 6.6, -200.0, -8.0),
            solid(LaneFinder.Kind.SOLID, -6.6, -200.0, -14.0),
            solid(LaneFinder.Kind.CURB, -8.2, -200.0, -8.0),
        ) + dashes(3.3, -200.0, -14.0) + dashes(-3.3, -200.0, -14.0)
        val r = LaneFinder.find(approach, maneuverAlong, listOf(true, false), lines, crosswalk(-12.0, -8.0, 6.5))
        assertNull(r.reason, r.reason)
        assertEquals(2, r.paintLanes)
        val ring = r.highlight[0].map { toXY(it) }
        // The left lane of this direction: between the yellow line and the dash.
        assertEquals(-0.2, ring.maxOf { it[1] }, 0.05)
        assertEquals(-3.1, ring.minOf { it[1] }, 0.05)
    }

    @Test fun `without a crosswalk the highlight ends where the lane paint ends`() {
        val r = LaneFinder.find(approach, maneuverAlong, listOf(false, false, false, true), oneWay4(), emptyList())
        assertNull(r.reason, r.reason)
        assertEquals("paint end", r.stopBy)
        // Dashes stop at x = -14; the stop sits within a few meters of that.
        assertTrue("stop at ${r.stopAlong - maneuverAlong}", r.stopAlong - maneuverAlong in -16.0..-10.0)
    }

    @Test fun `no paint at all is a reason`() {
        val r = LaneFinder.find(approach, maneuverAlong, listOf(true, false), emptyList(), emptyList())
        assertTrue(r.highlight.isEmpty())
        assertEquals("no lane paint", r.reason)
    }

    @Test fun `unmarked parking next to the curb makes the lane too wide, so nothing is drawn`() {
        // The right lane runs 6.8 m to the curb (a travel lane plus unmarked parking).
        val lines = listOf(solid(LaneFinder.Kind.CURB, 3.4, -200.0, -8.0), solid(LaneFinder.Kind.CURB, -6.8, -200.0, -8.0)) +
            dashes(0.0, -200.0, -14.0)
        val r = LaneFinder.find(approach, maneuverAlong, listOf(true, false), lines, crosswalk(-12.0, -6.5, 3.0))
        assertTrue(r.highlight.isEmpty())
        assertNotNull(r.reason)
    }

    @Test fun `tile copies of the same dash are one boundary`() {
        val lines = oneWay4() + dashes(0.02, -200.0, -14.0)
        val r = LaneFinder.find(approach, maneuverAlong, listOf(false, false, true, true), lines, crosswalk(-12.0, -6.5, 6.5))
        assertNull(r.reason, r.reason)
        assertEquals(4, r.paintLanes)
    }
}
