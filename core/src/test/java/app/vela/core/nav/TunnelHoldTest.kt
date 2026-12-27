package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Blind travel in a tunnel stops short of the next turn (#745). The engine takes a point within
 * [NavEngine.atTurnM] of a turn as at the turn: it says the line at the turn and moves the step on.
 * A point held only 15 m short did both for a car nobody could see. Davis fixture, in meters east
 * and north.
 */
class TunnelHoldTest {
    private val lat = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat))
    private fun at(e: Double, n: Double) = LatLng(lat + n / 111_320.0, lng0 + e / mPerDegLng)

    /** East 600 m, then right and south 400 m. */
    private fun route(): Route {
        val poly = (0..60).map { at(it * 10.0, 0.0) } + (1..40).map { at(600.0, -it * 10.0) }
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east on Covell Boulevard", at(0.0, 0.0), 600.0, 60.0, road = "Covell Boulevard"),
            Maneuver(ManeuverType.TURN_RIGHT, "Turn right onto F Street", at(600.0, 0.0), 400.0, 40.0, road = "F Street"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", at(600.0, -400.0), 0.0, 0.0),
        )
        return Route(poly, listOf(RouteLeg(1000.0, 100.0, null, ms)), 1000.0, 100.0, null)
    }

    /** Fixes east at [v] m/s from the start up to [stopM] meters along, the last one exactly there. */
    private fun driveTo(v: Double, stopM: Double): Pair<NavState, List<NavEvent>> {
        var st = NavState()
        val events = ArrayList<NavEvent>()
        var e = 0.0
        while (true) {
            val here = minOf(e, stopM)
            val (s, ev) = NavEngine.update(route(), st, at(here, 0.0), speedMps = v, bearingDeg = 90.0)
            st = s; events += ev
            if (here >= stopM) break
            e += v
        }
        return st to events
    }

    private fun saidTurn(events: List<NavEvent>) = events.filterIsInstance<NavEvent.Speak>().any { it.text.contains("Turn right", ignoreCase = true) && !it.text.contains("In ", ignoreCase = true) }

    @Test fun `a point held short of the at-the-turn distance keeps the turn ahead`() {
        for (v in listOf(4.0, 8.0, 15.0, 30.0)) {
            val hold = 600.0 - 15.0 - NavEngine.atTurnM(v)
            val (st, ev) = driveTo(v, hold)
            assertEquals("at $v m/s the step must stay on the right turn", 1, st.stepIndex)
            assertTrue("at $v m/s the line at the turn must not play", !saidTurn(ev))
        }
    }

    @Test fun `held only 15 m short, the engine took the turn at speed`() {
        // What blind travel did before: at 8 m/s the point 15 m out is inside the turn's distance.
        val (st, _) = driveTo(8.0, 600.0 - 15.0)
        assertEquals(2, st.stepIndex)
    }

    @Test fun `the distance grows with speed and stays inside the engine's bounds`() {
        assertEquals(25.0, NavEngine.atTurnM(0.0), 1e-9)
        assertEquals(25.0, NavEngine.atTurnM(8.0), 1e-9)
        assertEquals(50.0, NavEngine.atTurnM(20.0), 1e-9)
        assertEquals(90.0, NavEngine.atTurnM(60.0), 1e-9)
    }

    /** East 3 km on one road that changes its name at 1 km, then right. */
    private fun renamed(): Route {
        val poly = (0..300).map { at(it * 10.0, 0.0) } + (1..40).map { at(3000.0, -it * 10.0) }
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east on Covell Boulevard", at(0.0, 0.0), 1000.0, 50.0, road = "Covell Boulevard"),
            Maneuver(ManeuverType.CONTINUE, "Continue on Road 32A", at(1000.0, 0.0), 2000.0, 100.0, road = "Road 32A"),
            Maneuver(ManeuverType.TURN_RIGHT, "Turn right onto F Street", at(3000.0, 0.0), 400.0, 40.0, road = "F Street"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", at(3000.0, -400.0), 0.0, 0.0),
        )
        return Route(poly, listOf(RouteLeg(3400.0, 190.0, null, ms)), 3400.0, 190.0, null)
    }

    @Test fun `a change of name is no place to wait`() {
        assertEquals(3000.0, NavEngine.nextTurnM(renamed(), 0), 15.0)
        assertEquals(3000.0, NavEngine.nextTurnM(renamed(), 1), 15.0)
        assertEquals(3400.0, NavEngine.nextTurnM(renamed(), 3), 15.0)
    }

    @Test fun `fixes that come back behind the estimate or ahead of it are taken with no reroute`() {
        for (carAt in listOf(1200.0, 1700.0, 2300.0)) { // the estimate stands at 1,500 m
            var st = NavState()
            var e = 0.0
            while (e <= 1500.0) { st = NavEngine.update(renamed(), st, at(e, 0.0), speedMps = 20.0, bearingDeg = 90.0).first; e += 20.0 }
            for (k in 1..4) {
                st = NavEngine.update(renamed(), st, at(carAt + 20.0 * k, 3.0), speedMps = 20.0, bearingDeg = 90.0).first
                assertTrue("car at $carAt, fix $k", !st.offRoute && st.offRouteHits == 0)
            }
            assertEquals("progress is where the car is", carAt + 80.0, st.traveledM, 5.0)
            assertEquals("the turn is ahead", 2, st.stepIndex)
        }
    }
}
