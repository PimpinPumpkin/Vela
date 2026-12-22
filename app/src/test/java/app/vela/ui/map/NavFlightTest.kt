package app.vela.ui.map

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The camera flights of a drive ([NavFlight]). */
class NavFlightTest {
    private val view = NavFlight.View(720.0, 1604.0, 1.75)
    private val car = LatLng(38.5466, -121.7409)
    private val follow = NavFlight.Pose(38.546971, -121.741001, 17.3, 55.0, 347.0, doubleArrayOf(0.0, 545.0, 0.0, 0.0))
    private val fit = NavFlight.Pose(38.55675, -121.750635, 12.843, 0.0, 0.0, DoubleArray(4))

    private val north = NavFlight.Pose(car.lat, car.lng, 16.5, 0.0, 0.0, doubleArrayOf(0.0, 545.0, 0.0, 0.0))

    /** The car's place on the screen, px from the top left. */
    private fun onScreen(p: NavFlight.Pose, at: LatLng = car): Pair<Double, Double> {
        val s = NavFlight.carOnScreen(p, at, view)!!
        return view.widthPx / 2 + s[0] to (view.heightPx + p.padding[1] - p.padding[3]) / 2 - s[1]
    }

    private fun fly(plan: NavFlight.Plan, from: NavFlight.Pose, goal: NavFlight.Pose, stepMs: Long = 8L): List<NavFlight.Pose> {
        val f = NavFlight()
        f.start(plan, from, car, null, 0L)
        val out = ArrayList<NavFlight.Pose>()
        var t = 0L
        while (!f.landed) { t += stepMs; out += f.step(goal, car, view, t) }
        return out
    }

    @Test fun `the center that shows the car at a place is found again from it`() {
        val s = NavFlight.carOnScreen(follow, car, view)!!
        val c = NavFlight.centerFor(car, s[0], s[1], follow.zoom, follow.tilt, follow.bearing, view)
        assertEquals(follow.lat, c.lat, 1e-9)
        assertEquals(follow.lng, c.lng, 1e-9)
    }

    @Test fun `every flight lands exactly on its goal and never throws the car off the screen`() {
        for ((plan, from, goal) in listOf(
            Triple(NavFlight.OVERVIEW, follow, fit), Triple(NavFlight.BACK, fit, follow),
            Triple(NavFlight.START, fit, follow), Triple(NavFlight.START_ROLLING, fit, follow), Triple(NavFlight.RECENTER, fit, follow),
            Triple(NavFlight.WALK_START, fit, follow), Triple(NavFlight.NORTH_UP, follow, north), Triple(NavFlight.HEADING_UP, north, follow),
        )) {
            val path = fly(plan, from, goal)
            assertEquals(goal, path.last())
            var prev = onScreen(from)
            for (p in path) {
                val (x, y) = onScreen(p)
                assertTrue("car at $x, $y", x in 0.0..720.0 && y in 0.0..1390.0)
                if (plan !== NavFlight.RECENTER) assertTrue(kotlin.math.hypot(x - prev.first, y - prev.second) < 25.0)
                prev = x to y
            }
        }
    }

    @Test fun `the overview zooms out first and the way back zooms in evenly`() {
        val out = fly(NavFlight.OVERVIEW, follow, fit)
        fun share(ms: Int) = (follow.zoom - out[ms / 8].zoom) / (follow.zoom - fit.zoom)
        assertEquals(0.74, share(260), 0.04)
        assertTrue(out[260 / 8].tilt > 44.0) // the map levels later
        assertTrue(NavFlight.OVERVIEW.endMs in 2400..2650)
        val back = fly(NavFlight.BACK, fit, follow)
        assertEquals(0.525, (back[880 / 8].zoom - fit.zoom) / (follow.zoom - fit.zoom), 0.04)
    }

    @Test fun `re-center after a pan is over in an eighth of a second`() {
        val panned = NavFlight.Pose(follow.lat - 0.0009, follow.lng, follow.zoom, follow.tilt, follow.bearing, follow.padding)
        val path = fly(NavFlight.RECENTER, panned, follow)
        assertTrue(path[0].lat > panned.lat) // the first write already moves
        assertEquals(follow.lat, path[15].lat, 1e-7)
        assertEquals(follow.lng, path[15].lng, 1e-7)
    }

    @Test fun `a stall pauses the flight instead of skipping it`() {
        val f = NavFlight()
        f.start(NavFlight.BACK, fit, car, null, 0L)
        val before = f.step(follow, car, view, 8L)
        val after = f.step(follow, car, view, 900L)
        assertTrue(after.zoom - before.zoom < 0.2)
        assertFalse(f.landed)
    }

    @Test fun `a new goal in the air bends the way without a jump`() {
        val f = NavFlight()
        f.start(NavFlight.START, fit, car, follow, 0L)
        var t = 0L
        var p = fit
        while (t < 480L) { t += 8L; p = f.step(follow, car, view, t) }
        val other = NavFlight.Pose(38.547, -121.741, 16.95, 55.0, 347.0, doubleArrayOf(0.0, 500.0, 0.0, 0.0))
        f.retarget(p, car, null, t)
        assertTrue(f.opening)
        assertNull(f.aim)
        val q = f.step(other, car, view, t + 8L)
        assertEquals(p.zoom, q.zoom, 0.12)
        val a = onScreen(p); val b = onScreen(q)
        assertTrue(kotlin.math.hypot(a.first - b.first, a.second - b.second) < 20.0)
        while (!f.landed) { t += 8L; p = f.step(other, car, view, t) }
        assertEquals(other, p)
    }

    @Test fun `a start from far away travels over a lift and still lands`() {
        val far = NavFlight.Pose(38.70, -121.30, 15.0, 0.0, 0.0, DoubleArray(4))
        assertNull(NavFlight.carOnScreen(far, car, view))
        val path = fly(NavFlight.START_ROLLING, far, follow)
        assertTrue(path.minOf { it.zoom } < 13.0)
        assertEquals(follow, path.last())
    }

    @Test fun `the overview fits the route into the free part of the screen`() {
        val pts = listOf(LatLng(38.5466, -121.7409), LatLng(38.5612, -121.7415), LatLng(38.5612, -121.7665))
        val p = NavFlight.overviewPose(pts, view, 70.0, 481.0, 182.0, 353.0)!!
        assertEquals(0.0, p.tilt, 0.0)
        assertEquals(0.0, p.bearing, 0.0)
        val xs = pts.map { onScreen(p, it) }
        assertEquals(70.0, xs.minOf { it.first }, 2.0)
        assertEquals(538.0, xs.maxOf { it.first }, 2.0)
        assertTrue(xs.all { it.second in 480.0..1252.0 })
        assertEquals((481.0 + 1604.0 - 353.0) / 2, (xs.minOf { it.second } + xs.maxOf { it.second }) / 2, 2.0)
    }

    @Test fun `a walk starts with the dive, turns last and is still by two and a half seconds`() {
        assertTrue(NavFlight.WALK_START.opening)
        assertEquals(2450, NavFlight.WALK_START.endMs)
        assertTrue(NavFlight.WALK_START.tilt.at(950.0) > 0.95)
        assertEquals(0.0, NavFlight.WALK_START.turn.at(1000.0), 1e-9)
        NavStart.walk = true
        try { assertTrue(NavStart.plan(1.2) === NavFlight.WALK_START) } finally { NavStart.walk = false }
        assertTrue(NavStart.plan(0.0) === NavFlight.START)
        assertTrue(NavStart.plan(9.0) === NavFlight.START_ROLLING)
    }

    @Test fun `the preview of a turn stands over it and finds it on the route`() {
        val line = listOf(LatLng(38.5449, -121.7405), LatLng(38.5480, -121.7405), LatLng(38.5480, -121.7450))
        assertEquals(344.0, stepAlongM(line, doubleArrayOf(0.0, 344.0, 735.0), LatLng(38.5481, -121.7406)), 0.0)
        val p = stepPreviewPose(line[1], 0.0)
        assertEquals(NAV_STEP_TILT, p.tilt, 0.0)
        assertEquals("north-up stays flat", 0.0, stepPreviewPose(line[1], null).tilt, 0.0)
        val path = fly(NavFlight.STEP, follow, p)
        assertEquals(p, path.last())
        assertTrue(NavFlight.STEP.endMs <= 1700)
    }
}
