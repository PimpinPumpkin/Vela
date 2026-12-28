package app.vela.ui.nav

import app.vela.core.data.naming.NamedLine
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.nav.RouteProjection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The power saving view's route drawing. Fixtures in Davis, CA. */
class RouteSketchTest {
    private val east = listOf(LatLng(38.5449, -121.7700), LatLng(38.5449, -121.7500))
    private val northThenEast = listOf(LatLng(38.5400, -121.7600), LatLng(38.5440, -121.7600), LatLng(38.5440, -121.7500))

    @Test fun headingFollowsTheRoad() {
        val cum = RouteProjection.cumulative(northThenEast)
        assertEquals(0.0, RouteSketchMath.headingDeg(northThenEast, cum, 100.0)!!, 1.0)
        assertEquals(90.0, RouteSketchMath.headingDeg(northThenEast, cum, 600.0)!!, 1.0)
        // At the corner itself it is half way round, so the drawing turns instead of snapping.
        assertEquals(45.0, RouteSketchMath.headingDeg(northThenEast, cum, cum[1])!!, 3.0)
    }

    @Test fun headingOnAPoint() {
        val p = listOf(LatLng(38.5, -121.7), LatLng(38.5, -121.7))
        assertNull(RouteSketchMath.headingDeg(p, RouteProjection.cumulative(p), 0.0))
    }

    @Test fun stretchIsClampedAndKeepsCorners() {
        val cum = RouteProjection.cumulative(northThenEast)
        val s = RouteSketchMath.stretch(northThenEast, cum, -100.0, cum[1] + 100.0)
        assertEquals(northThenEast[0], s.first())
        assertTrue(northThenEast[1] in s)
        assertEquals(3, s.size)
    }

    @Test fun localIsMeters() {
        val (x, y) = RouteSketchMath.local(east[0], east[1])
        assertEquals(1741.0, x, 5.0)
        assertEquals(0.0, y, 0.01)
    }

    private fun man(at: LatLng, lights: List<Double> = emptyList(), atTurn: Boolean = false) =
        Maneuver(ManeuverType.TURN_RIGHT, "", at, 0.0, 0.0, lightsBeforeM = lights, lightAtTurn = atTurn)

    @Test fun lightsAheadOnly() {
        val cum = RouteProjection.cumulative(east)
        val turnAt = RouteProjection.pointAt(east, cum, 800.0)
        val ms = listOf(man(east[0]), man(turnAt, lights = listOf(100.0, 700.0), atTurn = true), man(east[1]))
        // From 200 m: the light 700 m before the turn (at 100 m) is behind; 700 m and the turn's own are ahead.
        val lights = RouteSketchMath.lightsAhead(east, cum, ms, 1, 200.0)
        assertEquals(2, lights.size)
        val along = lights.map { RouteProjection.alongMeters(east, cum, it)!! }
        assertEquals(700.0, along[0], 2.0)
        assertEquals(800.0, along[1], 2.0)
    }

    @Test fun glideMovesBetweenFixesAndSettles() {
        val g = Glide()
        val sec = 1_000_000_000L
        var t = 0L
        // A steady 20 m/s, a fix a second, frames between.
        for (i in 0..5) {
            t = i * sec
            g.fix(20.0 * i, t)
            if (i < 5) repeat(30) { t += 33_000_000; g.advance(t) }
        }
        repeat(15) { t += 33_000_000; g.advance(t) }
        // Half a second after the fix at 100 m the car is drawn about 10 m on.
        assertTrue("moved on: ${g.shown}", g.shown in 104.0..114.0)
        assertFalse(g.still)
        // It does not run on past MAX_AHEAD_S without a fix.
        repeat(200) { t += 33_000_000; g.advance(t) }
        assertTrue(g.shown <= 100.0 + 20.0 * Glide.MAX_AHEAD_S + 0.1)
    }

    @Test fun glideSnapsOnANewRoute() {
        val g = Glide()
        g.fix(5_000.0, 0)
        g.fix(10.0, 1_000_000_000L)
        assertEquals(10.0, g.shown, 0.001)
    }

    @Test fun glideStillWhenStopped() {
        val g = Glide()
        g.fix(50.0, 0)
        g.fix(50.0, 1_000_000_000L)
        assertTrue(g.still)
    }

    @Test fun sideRoadNamesWhereTheyMeetTheRoute() {
        val cum = RouteProjection.cumulative(east)
        // The route runs east along 38.5449. Two side roads go north from it, one twice (two
        // tile pieces), and the route's own road is in the tiles too.
        val lng1 = -121.7650; val lng2 = -121.7600
        val lines = listOf(
            NamedLine("B Street", null, "minor", listOf(LatLng(38.5449, lng1), LatLng(38.5460, lng1))),
            NamedLine("C Street", null, "minor", listOf(LatLng(38.5449, lng2), LatLng(38.5440, lng2))),
            NamedLine("C Street", null, "minor", listOf(LatLng(38.5449, lng2), LatLng(38.5470, lng2))),
            NamedLine("Covell Boulevard", null, "primary", east + listOf(LatLng(38.5449, -121.7400))),
            NamedLine("Off Ramp", null, "motorway", listOf(LatLng(38.5449, lng2), LatLng(38.5460, lng2)), link = true),
            NamedLine("Arboretum Bikeway", null, "path", listOf(LatLng(38.5449, -121.7550), LatLng(38.5460, -121.7550))),
        )
        val labels = RouteSketchMath.sideLabels(east, cum, lines, 0.0, 1_500.0)
        assertEquals(listOf("B Street", "C Street"), labels.map { it.name })
        val b = labels[0]
        assertEquals(435.0, b.alongM, 10.0)
        // The label sits on the side road, 45 m out from the route.
        assertEquals(45.0, RouteSketchMath.local(b.junction, b.anchor).second, 8.0)
        // Out of the stretch: none.
        assertTrue(RouteSketchMath.sideLabels(east, cum, lines, 1_000.0, 1_500.0).isEmpty())
    }

    @Test fun stopsAheadLikeLights() {
        val cum = RouteProjection.cumulative(east)
        val turnAt = RouteProjection.pointAt(east, cum, 600.0)
        val ms = listOf(
            man(east[0]),
            Maneuver(ManeuverType.TURN_LEFT, "", turnAt, 0.0, 0.0, lightsBeforeM = listOf(300.0), stopsBeforeM = listOf(200.0), stopAtTurn = true),
            man(east[1]),
        )
        val stops = RouteSketchMath.stopsAhead(east, cum, ms, 1, 100.0).map { RouteProjection.alongMeters(east, cum, it)!! }
        assertEquals(2, stops.size)
        assertEquals(400.0, stops[0], 2.0)
        assertEquals(600.0, stops[1], 2.0)
    }

    @Test fun tiltSeesTheRoadFromBehind() {
        val t = Tilt(540f, 1700f)
        // The car stays where it is, and a point beside it only slides sideways.
        assertEquals(540f, t.project(0f, 0f).x, 0.01f)
        assertEquals(1700f, t.project(0f, 0f).y, 0.01f)
        assertEquals(1700f, t.project(100f, 0f).y, 0.01f)
        // The top edge is TOP_M ahead.
        val top = t.project(0f, -(Tilt.TOP_M * t.pxPerM).toFloat())
        assertEquals(0f, top.y, 1f)
        // Far things are drawn closer together: equal steps ahead take less and less screen.
        val a = t.project(0f, -100f * t.pxPerM).y; val b = t.project(0f, -200f * t.pxPerM).y; val c = t.project(0f, -300f * t.pxPerM).y
        assertTrue(1700f - a > a - b && a - b > b - c)
        // And smaller: what stands 300 m ahead is drawn smaller than at the car.
        assertTrue(t.scaleAt(c) < t.scaleAt(a))
        assertEquals(1f, t.scaleAt(1700f), 0.001f)
    }

    private fun clip(xy: FloatArray, keep: Float): List<List<Pair<Float, Float>>> {
        val out = ArrayList<MutableList<Pair<Float, Float>>>()
        // Car at the origin heading north: forward is up the screen, y down, so (0, -1).
        RouteSketchMath.clipBehind(xy, 0f, 0f, 0f, -1f, keep, { x, y -> out += mutableListOf(x to y) }, { x, y -> out.last() += x to y })
        return out
    }

    @Test fun linesBehindTheCarAreCutOff() {
        // A road from 500 m behind to 500 m ahead: kept from 150 m behind.
        val through = clip(floatArrayOf(0f, 500f, 0f, -500f), 150f)
        assertEquals(1, through.size)
        assertEquals(150f, through[0][0].second, 0.01f)
        assertEquals(-500f, through[0][1].second, 0.01f)
        // Wholly behind: nothing. Wholly ahead: as it was.
        assertTrue(clip(floatArrayOf(-50f, 400f, 50f, 300f), 150f).isEmpty())
        assertEquals(listOf(listOf(-50f to -10f, 50f to -20f)), clip(floatArrayOf(-50f, -10f, 50f, -20f), 150f))
        // Out behind and back: two pieces.
        val uTurn = clip(floatArrayOf(-20f, 0f, -20f, 400f, 20f, 400f, 20f, 0f), 150f)
        assertEquals(2, uTurn.size)
        assertEquals(-20f to 150f, uTurn[0].last())
        assertEquals(20f to 150f, uTurn[1].first())
    }

    @Test fun routeSplitsAtTheCar() {
        val xy = floatArrayOf(0f, 0f, 0f, -100f, 100f, -100f)
        val along = floatArrayOf(0f, 100f, 200f)
        val (before, after) = RouteSketchMath.splitAt(xy, along, 150f)
        assertEquals(listOf(0f, 0f, 0f, -100f, 50f, -100f), before.toList())
        assertEquals(listOf(50f, -100f, 100f, -100f), after.toList())
        // Before the start, all ahead; past the end, all driven.
        assertEquals(0, RouteSketchMath.splitAt(xy, along, -5f).first.size)
        assertEquals(0, RouteSketchMath.splitAt(xy, along, 500f).second.size)
    }
}
