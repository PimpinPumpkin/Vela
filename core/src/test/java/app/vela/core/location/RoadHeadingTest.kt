package app.vela.core.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** The snapped road's direction steering the no-route view (issue #1131), on made-up roads around
 *  a Davis fixture point. */
class RoadHeadingTest {
    private val lat0 = 38.5449
    private val lng0 = -121.7405
    private val ky = 111_320.0
    private val kx = 111_320.0 * cos(Math.toRadians(lat0))

    private fun road(en: List<Pair<Double, Double>>, oneway: Int = 0) = RoadSnap.Road(
        en.map { lat0 + it.second / ky }.toDoubleArray(),
        en.map { lng0 + it.first / kx }.toDoubleArray(),
        oneway, 0.0,
    )

    /** One fix as the app sends it with `roadHeading` on. */
    private fun fix(
        s: RoadSnap, e: Double, n: Double, speed: Double, course: Double?, roads: List<RoadSnap.Road>, ms: Long,
        span: Double = RoadSnap.HEADING_SPAN_M, vertexNotRival: Boolean = true,
    ) = s.onFix(lat0 + n / ky, lng0 + e / kx, speed, course, roads, ms, span, vertexNotRival = vertexNotRival)

    private fun off(a: Double, b: Double) = abs(((a - b) % 360.0 + 540.0) % 360.0 - 180.0)

    /** An east-west road traced the way imagery tracing leaves it: a vertex every 10 m, 1.5 m to
     *  either side in turn, so each piece runs 17 degrees off the road. */
    private val jagged = road((-50..50).map { k -> k * 10.0 to (if (k % 2 == 0) 1.5 else -1.5) })

    /** GPS course noise, the same every run: up to 8 degrees either way. */
    private fun noise(k: Int) = 8.0 * sin(k * 2.3)

    @Test fun `a jagged straight road holds the view still while the course wobbles`() {
        val s = RoadSnap()
        var worstCourse = 0.0; var worstView = 0.0
        for (k in 0 until 30) {
            val course = 90.0 + noise(k)
            assertTrue(fix(s, -150.0 + k * 12.0, 4.0, 12.0, course, listOf(jagged), k * 1000L))
            worstCourse = maxOf(worstCourse, off(course, 90.0))
            worstView = maxOf(worstView, off(s.heading(course), 90.0))
        }
        assertTrue("the course wobbled $worstCourse", worstCourse > 6.0)
        assertTrue("the view turned $worstView", worstView < 2.5)
    }

    @Test fun `one piece of a jagged line alone would turn the view`() {
        val s = RoadSnap()
        var worst = 0.0
        for (k in 0 until 30) {
            assertTrue(fix(s, -150.0 + k * 12.0, 4.0, 12.0, 90.0, listOf(jagged), k * 1000L, span = 0.0))
            worst = maxOf(worst, off(s.roadDeg, 90.0))
        }
        assertTrue("the pieces ran $worst off", worst > 15.0)
    }

    @Test fun `the line's own next piece is not a second road`() {
        // Without the rule a fix 1 m into a 10 m piece found the piece after next's end vertex 9 m
        // along, within AMBIGUOUS_M, and let go.
        assertFalse(fix(RoadSnap(), 1.0, 4.0, 12.0, 90.0, listOf(jagged), 0, vertexNotRival = false))
        assertTrue(fix(RoadSnap(), 1.0, 4.0, 12.0, 90.0, listOf(jagged), 0))
        // A road in two pieces, the fix 7 m before the split.
        val west = road(listOf(-500.0 to 0.0, 0.0 to 0.0))
        val east = road(listOf(0.0 to 0.0, 500.0 to 0.0))
        assertFalse(fix(RoadSnap(), -7.0, 3.0, 12.0, 90.0, listOf(west, east), 0, vertexNotRival = false))
        assertTrue(fix(RoadSnap(), -7.0, 3.0, 12.0, 90.0, listOf(west, east), 0))
        // Two parallel roads are still a guess.
        val north = road(listOf(-500.0 to 20.0, 500.0 to 20.0))
        assertFalse(fix(RoadSnap(), 0.0, 9.0, 12.0, 90.0, listOf(east, west, north), 0))
    }

    @Test fun `a curve gives its direction at the car`() {
        // A quarter circle of 150 m radius round (0, 0), from north to east, a vertex every 3 degrees.
        val radius = 150.0
        val arc = road((0..30).map { k -> val a = Math.toRadians(k * 3.0); radius * sin(a) to radius * cos(a) })
        for (deg in listOf(20.0, 45.0, 70.0)) {
            val a = Math.toRadians(deg)
            val s = RoadSnap()
            // Driving clockwise round it: the tangent there points at deg + 90.
            assertTrue(fix(s, (radius - 3.0) * sin(a), (radius - 3.0) * cos(a), 14.0, deg + 90.0, listOf(arc), 0))
            assertEquals(deg + 90.0, s.roadDeg, 1.0)
        }
    }

    @Test fun `a corner in the line ahead does not turn the view before it`() {
        // The line runs east, then turns north 5 m ahead of the car, which goes straight on.
        val corner = road(listOf(-200.0 to 0.0, 0.0 to 0.0, 0.0 to 200.0))
        val s = RoadSnap()
        assertTrue(fix(s, -5.0, 3.0, 12.0, 90.0, listOf(corner), 0))
        assertEquals(90.0, s.roadDeg, 0.5)
        assertEquals(90.0, s.heading(91.0), 0.5)
    }

    @Test fun `a turn hands the view to the course`() {
        val eastWest = road(listOf(-500.0 to 0.0, 500.0 to 0.0))
        val northSouth = road(listOf(0.0 to -500.0, 0.0 to 500.0))
        val roads = listOf(eastWest, northSouth)
        val s = RoadSnap()
        assertTrue(fix(s, -60.0, 2.0, 12.0, 90.0, roads, 0))
        assertEquals(90.0, s.heading(90.0), 0.5)
        // Turning left at the corner: 28 degrees off the road, still snapped, the course wins.
        assertTrue(fix(s, -12.0, 3.0, 8.0, 62.0, roads, 1000))
        assertEquals(90.0, s.roadDeg, 0.5)
        assertEquals(62.0, s.heading(62.0), 0.0)
        // Halfway round no road runs the car's way: the course.
        fix(s, -4.0, 6.0, 7.0, 45.0, roads, 2000)
        assertTrue(s.roadDeg.isNaN())
        assertEquals(45.0, s.heading(45.0), 0.0)
        // On the cross street, the cross street's direction.
        assertTrue(fix(s, 2.0, 30.0, 9.0, 6.0, roads, 3000))
        assertEquals(0.0, s.roadDeg, 0.5)
        assertEquals(0.0, s.heading(6.0), 0.5)
    }

    @Test fun `between the road's direction and the course the view blends`() {
        assertEquals(90.0, RoadSnap.steer(90.0, 99.0), 1e-9)
        assertEquals(90.0 + 15.0 * (5.0 / 15.0), RoadSnap.steer(90.0, 105.0), 1e-9)
        assertEquals(116.0, RoadSnap.steer(90.0, 116.0), 1e-9)
        // Across north both ways.
        assertEquals(355.0, RoadSnap.steer(355.0, 3.0), 1e-9)
        assertEquals(5.0, RoadSnap.steer(5.0, 357.0), 1e-9)
        assertEquals(350.0 - 15.0 * (5.0 / 15.0), RoadSnap.steer(350.0, 335.0), 1e-9)
        // No road: the course, 0 to 360.
        assertEquals(270.0, RoadSnap.steer(Double.NaN, -90.0), 1e-9)
    }

    @Test fun `a fork gives no road direction`() {
        val main = road(listOf(-500.0 to 0.0, 500.0 to 0.0))
        val branch = road(listOf(0.0 to 0.0, 300.0 to 60.0))
        val s = RoadSnap()
        assertTrue(fix(s, -100.0, 3.0, 20.0, 90.0, listOf(main, branch), 0))
        assertEquals(90.0, s.roadDeg, 0.5)
        // Between the two 100 m past the split.
        fix(s, 100.0, 10.0, 20.0, 85.0, listOf(main, branch), 1000)
        assertTrue(s.roadDeg.isNaN())
        assertEquals(85.0, s.heading(85.0), 0.0)
    }

    @Test fun `a one-way road gives its own way, a two-way road the car's`() {
        // Points run east to west.
        val westbound = road(listOf(500.0 to 0.0, -500.0 to 0.0), oneway = 1)
        val s = RoadSnap()
        assertTrue(fix(s, 0.0, 3.0, 12.0, 266.0, listOf(westbound), 0))
        assertEquals(270.0, s.roadDeg, 0.5)
        // The same points marked one-way against their order run west to east.
        val eastbound = road(listOf(500.0 to 0.0, -500.0 to 0.0), oneway = -1)
        val e = RoadSnap()
        assertTrue(fix(e, 0.0, 3.0, 12.0, 94.0, listOf(eastbound), 0))
        assertEquals(90.0, e.roadDeg, 0.5)
        // Two-way: whichever way the car goes.
        val both = road(listOf(500.0 to 0.0, -500.0 to 0.0))
        val b = RoadSnap()
        assertTrue(fix(b, 0.0, 3.0, 12.0, 84.0, listOf(both), 0))
        assertEquals(90.0, b.roadDeg, 0.5)
        assertTrue(fix(b, 20.0, 3.0, 12.0, 275.0, listOf(both), 1000))
        assertEquals(270.0, b.roadDeg, 0.5)
    }

    @Test fun `stopped or slow, the course as before`() {
        val eastWest = road(listOf(-500.0 to 0.0, 500.0 to 0.0))
        val s = RoadSnap()
        assertTrue(fix(s, 0.0, 3.0, 12.0, 95.0, listOf(eastWest), 0))
        assertEquals(90.0, s.heading(95.0), 0.5)
        // At a light the snap holds the dot on the road, and the road no longer steers.
        assertTrue(fix(s, 2.0, 3.0, 0.0, null, listOf(eastWest), 1000))
        assertTrue(s.roadDeg.isNaN())
        // Rolling off under START_MPS: the course.
        fix(s, 4.0, 3.0, 3.0, 97.0, listOf(eastWest), 2000)
        assertTrue(s.roadDeg.isNaN())
        assertEquals(97.0, s.heading(97.0), 0.0)
        // A clear forgets it too.
        assertTrue(fix(s, 30.0, 3.0, 12.0, 95.0, listOf(eastWest), 3000))
        s.clear()
        assertTrue(s.roadDeg.isNaN())
    }
}
