package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.distanceTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A route that leaves its road and comes back onto it ([RouteGeometry.loopsBack]). Made-up roads
 * in the Davis fixture box: a divided highway runs north at x = 0, its southbound side 18 m west.
 */
class LoopBackTest {
    private val lat = 38.56
    private val lng = -121.72
    private val mLat = 111_320.0
    private val mLng = mLat * Math.cos(Math.toRadians(lat))

    /** A point [east] and [north] meters from the car. */
    private fun p(east: Double, north: Double) = LatLng(lat + north / mLat, lng + east / mLng)

    /** A route through the corners [xy], with a point every 5 m as a router's line has, and a
     *  step of each type at the corner of its index; each step runs to the next. */
    private fun route(xy: List<Pair<Double, Double>>, steps: List<Pair<ManeuverType, Int>> = emptyList(), seconds: Double = 600.0): Route {
        val corners = xy.map { (x, y) -> p(x, y) }
        val poly = ArrayList<LatLng>()
        poly += corners.first()
        for ((a, b) in corners.zipWithNext()) {
            val n = maxOf(1, (a.distanceTo(b) / 5.0).toInt())
            for (k in 1..n) poly += LatLng(a.lat + (b.lat - a.lat) * k / n, a.lng + (b.lng - a.lng) * k / n)
        }
        val at = DoubleArray(corners.size)
        for (i in 1 until corners.size) at[i] = at[i - 1] + corners[i - 1].distanceTo(corners[i])
        val placed = listOf(ManeuverType.DEPART to 0) + steps + (ManeuverType.ARRIVE to corners.lastIndex)
        val ms = placed.mapIndexed { i, (type, c) ->
            val next = placed.getOrNull(i + 1)?.second?.let { at[it] } ?: at[c]
            Maneuver(type, type.name, corners[c], next - at[c], (next - at[c]) / 20.0)
        }
        val total = at.last()
        return Route(poly, listOf(RouteLeg(total, seconds, null, ms)), total, seconds, null)
    }

    private val track = (0..60).map { p(0.0, -300.0 + it * 5.0) }
    private val now = { r: Route -> RouteGeometry.startsAgainst(r.polyline, 0.0) || RouteGeometry.startsBehind(r.polyline, 0.0) }
    private val turns = { r: Route ->
        val leg = r.legs.firstOrNull()?.distanceMeters ?: Double.MAX_VALUE
        now(r) || RouteGeometry.goesBack(r.polyline, track) || RouteGeometry.doublesBack(r.polyline, leg) || RouteGeometry.loopsBack(r, leg)
    }

    /** Off at the next exit, round a small block in six short turns, and back down the far side. */
    private fun roundTheBlock(seconds: Double = 2676.0) = route(
        listOf(
            0.0 to 0.0, 0.0 to 2400.0, 40.0 to 2500.0, 60.0 to 2600.0, 110.0 to 2600.0, 110.0 to 2660.0,
            50.0 to 2660.0, 50.0 to 2630.0, -30.0 to 2630.0, -18.0 to 2500.0, -18.0 to 2400.0, -18.0 to -2000.0,
        ),
        listOf(
            ManeuverType.RAMP_RIGHT to 1, ManeuverType.TURN_RIGHT to 3, ManeuverType.TURN_LEFT to 4, ManeuverType.TURN_LEFT to 5,
            ManeuverType.TURN_LEFT to 6, ManeuverType.TURN_RIGHT to 7, ManeuverType.TURN_LEFT to 8, ManeuverType.MERGE to 10,
        ),
        seconds,
    )

    /** Off at the same exit, one left at the end of the ramp, over the bridge and back down. */
    private fun oneTurnRound(seconds: Double = 2603.0) = route(
        listOf(0.0 to 0.0, 0.0 to 2400.0, 40.0 to 2500.0, 60.0 to 2600.0, -30.0 to 2600.0, -18.0 to 2500.0, -18.0 to 2400.0, -18.0 to -2000.0),
        listOf(ManeuverType.RAMP_RIGHT to 1, ManeuverType.TURN_LEFT to 3, ManeuverType.TURN_LEFT to 4, ManeuverType.MERGE to 6),
        seconds,
    )

    @Test fun `round a block off the highway and back down its far side loops`() {
        val r = roundTheBlock()
        assertTrue(RouteGeometry.loopsBack(r))
        // The older tests see none of it: the far side is 18 m off and 2.4 km on.
        assertFalse(RouteGeometry.doublesBack(r.polyline))
        assertFalse(RouteGeometry.goesBack(r.polyline, track))
        assertFalse(RouteGeometry.startsAgainst(r.polyline, 0.0))
        // One turn round at the end of the ramp is how the road is meant to be turned on.
        assertFalse(RouteGeometry.loopsBack(oneTurnRound()))
        // Its line alone carries no steps to cluster.
        assertFalse(RouteGeometry.loopsBack(r.copy(legs = listOf(r.legs.single().copy(maneuvers = emptyList())))))
        // A reroute that takes it, Google's line or not, takes it as a stand-in for Google's.
        val open = { x: Route -> x.copy(source = app.vela.core.model.RouteSource.OSRM) }
        assertTrue(app.vela.core.nav.RouteHeal.reroutesStandIn(open(r), googleBack = true, googleElsewhere = false))
        assertFalse(app.vela.core.nav.RouteHeal.reroutesStandIn(open(oneTurnRound()), googleBack = true, googleElsewhere = false))
    }

    @Test fun `a loop off the highway and back on behind where it left loops`() {
        // Off at 1,500 m, round 200 m blocks and back on at 1,250 m: 250 m of the highway twice, the same way.
        val xy = listOf(
            0.0 to 0.0, 0.0 to 1500.0, 40.0 to 1600.0, 60.0 to 1700.0, 260.0 to 1700.0, 260.0 to 1100.0,
            60.0 to 1100.0, 20.0 to 1150.0, 0.0 to 1250.0, 0.0 to 3000.0,
        )
        val steps = listOf(
            ManeuverType.RAMP_RIGHT to 1, ManeuverType.TURN_RIGHT to 3, ManeuverType.TURN_RIGHT to 4,
            ManeuverType.TURN_RIGHT to 5, ManeuverType.RAMP_RIGHT to 6, ManeuverType.MERGE to 8,
        )
        val loop = route(xy, steps)
        assertTrue(RouteGeometry.loopsBack(loop))
        assertFalse("the same way, so not a U-turn", RouteGeometry.doublesBack(loop.polyline))
        // The line alone says it: no cluster of short turns here.
        assertTrue(RouteGeometry.loopsBack(route(xy)))
        // Past the first leg it is the next leg's, and too far on it is the re-checks'.
        assertFalse(RouteGeometry.loopsBack(loop, upToM = 1400.0))
        assertFalse(RouteGeometry.loopsBack(route(xy.map { (x, y) -> x to y + 4000.0 }.let { listOf(0.0 to 0.0) + it })))
    }

    @Test fun `a U-turn in the road is turning round, not a loop`() {
        val uturn = route(listOf(0.0 to 0.0, 0.0 to 600.0, -2.0 to 600.0, -2.0 to -300.0), listOf(ManeuverType.UTURN to 1))
        assertFalse(RouteGeometry.loopsBack(uturn))
        assertTrue(RouteGeometry.doublesBack(uturn.polyline))
        assertEquals(1, RouteGeometry.turnRank(uturn, turns, now))
    }

    @Test fun `a switchback road with a step at every bend does not loop`() {
        // Up a hillside: legs of 100 m that climb 40 m each, a sharp turn at every bend.
        val xy = ArrayList<Pair<Double, Double>>()
        xy += 0.0 to 0.0; xy += 0.0 to 200.0
        for (k in 1..8) xy += (if (k % 2 == 1) 100.0 else 0.0) to 200.0 + k * 40.0
        xy += 0.0 to 1200.0
        val steps = (1..8).map { (if (it % 2 == 1) ManeuverType.SHARP_LEFT else ManeuverType.SHARP_RIGHT) to it }
        val r = route(xy, steps)
        assertFalse(RouteGeometry.loopsBack(r))
        assertFalse(RouteGeometry.doublesBack(r.polyline))
    }

    @Test fun `an exit to another road, and a jog through a grid, do not loop`() {
        val exit = route(
            listOf(0.0 to 0.0, 0.0 to 1500.0, 40.0 to 1600.0, 60.0 to 1700.0, 3000.0 to 1700.0),
            listOf(ManeuverType.RAMP_RIGHT to 1, ManeuverType.TURN_RIGHT to 3),
        )
        assertFalse(RouteGeometry.loopsBack(exit))
        // Six short turns in a row through a town grid, then on: nothing comes back.
        val jog = route(
            listOf(0.0 to 0.0, 0.0 to 400.0, 80.0 to 400.0, 80.0 to 480.0, 160.0 to 480.0, 160.0 to 560.0, 240.0 to 560.0, 240.0 to 640.0, 240.0 to 2000.0),
            (2..7).map { (if (it % 2 == 0) ManeuverType.TURN_RIGHT else ManeuverType.TURN_LEFT) to it },
        )
        assertFalse(RouteGeometry.loopsBack(jog))
        // Round a block and away across the road it left, 60 degrees to it: not back along it.
        val across = route(
            listOf(0.0 to 0.0, 0.0 to 400.0, 60.0 to 400.0, 60.0 to 460.0, 30.0 to 460.0, 30.0 to 350.0, -316.4 to 150.0),
            (1..5).map { (if (it == 1) ManeuverType.TURN_RIGHT else ManeuverType.TURN_LEFT) to it },
        )
        assertFalse(RouteGeometry.loopsBack(across))
    }

    @Test fun `the way out of a lot at the start is not a loop`() {
        // Along an aisle 90 m, round its end in four turns and back out along the next aisle,
        // 12 m over, the same way: every route from this spot starts so.
        val aisles = listOf(0.0 to 0.0, 90.0 to 0.0, 90.0 to 30.0, 20.0 to 30.0, 20.0 to 12.0, 600.0 to 12.0)
        val steps = (1..4).map { ManeuverType.TURN_LEFT to it }
        assertFalse(RouteGeometry.loopsBack(route(aisles, steps)))
        // The same block 300 m along a road is round a block and back.
        assertTrue(RouteGeometry.loopsBack(route(listOf(-300.0 to 0.0) + aisles, steps.map { (t, i) -> t to i + 1 })))
    }

    @Test fun `a route round a block ranks below one turn round at the ramp`() {
        val loop = roundTheBlock()
        val direct = oneTurnRound()
        assertEquals(1, RouteGeometry.turnRank(loop, turns, now))
        assertEquals(0, RouteGeometry.turnRank(direct, turns, now))
        // Google's way round is kept; the open router's alternate that turns at the ramp leads its own.
        val (google, _) = RouteGeometry.forwardPick(listOf(direct), listOf(loop), turns, now)
        assertSame(direct, google.single())
        val openDirect = oneTurnRound(2740.0)
        assertSame(openDirect, RouteGeometry.forwardPick(emptyList(), listOf(loop, openDirect), turns, now).second.first())
        // Alone, the phone's or Google's answers lead with the one that does not loop.
        assertSame(openDirect, RouteGeometry.leastTurning(listOf(loop, openDirect)) { RouteGeometry.turnRank(it, turns, now) }.first())
        // Minutes more is not little: the loop stays first.
        assertSame(loop, RouteGeometry.forwardPick(emptyList(), listOf(loop, oneTurnRound(3500.0)), turns, now).second.first())
    }
}
