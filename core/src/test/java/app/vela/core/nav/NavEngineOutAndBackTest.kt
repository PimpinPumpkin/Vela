package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.distanceTo
import org.junit.Assert.assertTrue
import org.junit.Test

/** A road driven out and back: east 600 m to a roundabout, round it, and west again down the
 *  same centerline (a U-turn by roundabout). Progress must go round the ring, not jump to the
 *  way back while still on the way in. */
class NavEngineOutAndBackTest {
    private fun p(dLat: Double, dLng: Double) = LatLng(38.54 + dLat, -121.74 + dLng)
    private val out = (0..12).map { p(0.0, it * 0.000575) }                       // 50 m apart, east
    private val ring = listOf(p(0.0002, 0.0071), p(0.0004, 0.0074), p(0.0002, 0.0077), p(-0.0002, 0.0077), p(-0.0004, 0.0074), p(-0.0002, 0.0071))
    private val back = (12 downTo 0).map { p(0.0, it * 0.000575) } + listOf(p(-0.005, 0.0))
    private val line = out + ring + back
    private fun man(type: ManeuverType, at: LatLng, d: Double) = Maneuver(type, type.name, at, d, d / 10)
    private val total = line.zipWithNext { a, b -> a.distanceTo(b) }.sum()
    private val route = Route(
        polyline = line,
        legs = listOf(RouteLeg(total, total / 10, null, listOf(
            man(ManeuverType.DEPART, line.first(), 600.0),
            man(ManeuverType.ROUNDABOUT, out.last(), 200.0),
            man(ManeuverType.EXIT_ROUNDABOUT, back.first(), 600.0),
            man(ManeuverType.TURN_LEFT, p(0.0, 0.0), total - 1400.0),
            man(ManeuverType.ARRIVE, line.last(), 0.0),
        ))),
        distanceMeters = total, durationSeconds = total / 10, durationInTrafficSeconds = null,
    )

    @Test fun progressGoesRoundTheRing() {
        val cum = NavEngine.cumulative(line)
        var state = NavState()
        var at = 0.0
        var last = 0.0
        while (at <= total - 100.0) { // short of the end: arriving stops the count
            val fix = RouteProjection.pointAt(line, cum, at)
            state = NavEngine.update(route, state, fix, true).first
            assertTrue("at $at m the engine reads ${state.traveledM}", kotlin.math.abs(state.traveledM - at) < 40.0)
            assertTrue(state.traveledM >= last - 1.0)
            last = state.traveledM
            at += 20.0
        }
    }

    /** A divided highway north at x = 0, its far side 18 m west: on to the next exit, round a
     *  small block in six short turns and back down the far side. Davis fixture box. */
    private val mLng = 111_320.0 * Math.cos(Math.toRadians(38.56))
    private fun q(east: Double, north: Double) = LatLng(38.56 + north / 111_320.0, -121.72 + east / mLng)
    private val loopCorners = listOf(
        q(0.0, 0.0), q(0.0, 2400.0), q(40.0, 2500.0), q(60.0, 2600.0), q(110.0, 2600.0), q(110.0, 2660.0),
        q(50.0, 2660.0), q(50.0, 2630.0), q(-30.0, 2630.0), q(-18.0, 2500.0), q(-18.0, 2400.0), q(-18.0, -2000.0),
    )
    private val loopLine = loopCorners.zipWithNext().flatMap { (a, b) ->
        val n = maxOf(1, (a.distanceTo(b) / 10.0).toInt())
        (0 until n).map { k -> LatLng(a.lat + (b.lat - a.lat) * k / n, a.lng + (b.lng - a.lng) * k / n) }
    } + loopCorners.last()
    private val loopRoute: Route = run {
        val at = DoubleArray(loopCorners.size)
        for (i in 1 until loopCorners.size) at[i] = at[i - 1] + loopCorners[i - 1].distanceTo(loopCorners[i])
        val types = listOf(
            ManeuverType.DEPART to 0, ManeuverType.RAMP_RIGHT to 1, ManeuverType.TURN_RIGHT to 3, ManeuverType.TURN_LEFT to 4,
            ManeuverType.TURN_LEFT to 5, ManeuverType.TURN_LEFT to 6, ManeuverType.TURN_RIGHT to 7, ManeuverType.TURN_LEFT to 8,
            ManeuverType.MERGE to 10, ManeuverType.ARRIVE to 11,
        )
        val ms = types.mapIndexed { i, (t, c) -> man(t, loopCorners[c], (types.getOrNull(i + 1)?.second?.let { at[it] } ?: at[c]) - at[c]) }
        Route(loopLine, listOf(RouteLeg(at.last(), at.last() / 25, null, ms)), at.last(), at.last() / 25, null)
    }

    @Test fun progressStaysOnTheCarriagewayDriven() {
        // Both passes of the highway lie 18 m apart, and the fixes read 10 m toward the median, so
        // on either side the other pass is the nearer: progress keeps to the one driven, and the
        // step never goes back.
        val cum = NavEngine.cumulative(loopLine)
        val total = cum.last()
        val outEnd = cum[loopLine.indexOf(loopCorners[1])]
        val backFrom = cum[loopLine.indexOf(loopCorners[10])]
        var state = NavState()
        var at = 0.0
        var lastStep = 0
        while (at <= total - 200.0) {
            val on = RouteProjection.pointAt(loopLine, cum, at)
            val fix = when {
                at <= outEnd -> LatLng(on.lat, on.lng - 10.0 / mLng)
                at >= backFrom -> LatLng(on.lat, on.lng + 10.0 / mLng)
                else -> on
            }
            val ahead = RouteProjection.pointAt(loopLine, cum, minOf(at + 10.0, total))
            state = NavEngine.update(loopRoute, state, fix, false, speedMps = 25.0, bearingDeg = RouteCorners.bearing(on, ahead)).first
            assertTrue("at $at m the engine reads ${state.traveledM}", kotlin.math.abs(state.traveledM - at) < 40.0)
            assertTrue("step ${state.stepIndex} after $lastStep at $at m", state.stepIndex >= lastStep)
            lastStep = state.stepIndex
            at += 20.0
        }
    }
}
