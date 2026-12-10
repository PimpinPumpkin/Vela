package app.vela.core.nav

import app.vela.core.config.TuneOverride
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A route that comes back along the road it went out on (a U-turn ahead, as a reroute out of a
 * lot can give): a car that turns round on its own and drives the way of the pass back is placed
 * on that pass, not read as driving against the pass out (SPEC 4.6, Progress and off route,
 * dial `againstPassM`). Davis fixture, drawn in meters east and north.
 */
class AgainstPassTest {
    private val lat = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat))
    private fun at(e: Double, n: Double) = LatLng(lat + n / 111_320.0, lng0 + e / mPerDegLng)

    @After fun reset() { TuneOverride.reader = null }

    /** East 300 m, a U-turn into the other lane, west 500 m, then right and north 300 m. */
    private fun route(): Route {
        val poly = (0..30).map { at(it * 10.0, 0.0) } + listOf(at(300.0, -6.0)) +
            (1..50).map { at(300.0 - it * 10.0, -6.0) } + (1..30).map { at(-200.0, -6.0 + it * 10.0) }
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east on Covell Boulevard", at(0.0, 0.0), 300.0, 30.0, road = "Covell Boulevard"),
            Maneuver(ManeuverType.UTURN, "Make a U-turn onto Covell Boulevard", at(300.0, 0.0), 506.0, 50.0, road = "Covell Boulevard"),
            Maneuver(ManeuverType.TURN_RIGHT, "Turn right onto F Street", at(-200.0, -6.0), 300.0, 30.0, road = "F Street"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", at(-200.0, 294.0), 0.0, 0.0),
        )
        return Route(poly, listOf(RouteLeg(1106.0, 110.0, null, ms)), 1106.0, 110.0, null)
    }

    /** East along the route to 100 m, the car's own turn round, then west in the other lane. */
    private fun drive(): Pair<List<Int>, NavState> {
        val fixes = (0..12).map { doubleArrayOf(it * 8.0, 0.0, 8.0, 90.0) } +
            listOf(doubleArrayOf(100.0, -2.0, 3.0, 180.0), doubleArrayOf(98.0, -5.0, 4.0, 250.0)) +
            (1..20).map { doubleArrayOf(98.0 - it * 8.0, -6.0, 8.0, 270.0) }
        var st = NavState()
        val asked = ArrayList<Int>()
        fixes.forEachIndexed { i, f ->
            val (s, ev) = NavEngine.update(route(), st, at(f[0], f[1]), speedMps = f[2], bearingDeg = f[3], cornerQuiet = true)
            if (ev.any { it == NavEvent.RerouteNeeded }) asked += i
            st = s
        }
        return asked to st
    }

    @Test fun `a car on the pass back, going its way, is on the route`() {
        val (asked, st) = drive()
        assertEquals(emptyList<Int>(), asked)
        // On the pass back, 300 m out and 200 m back, short of the right turn.
        assertTrue("${st.traveledM}", st.traveledM in 640.0..720.0)
        assertEquals(2, st.stepIndex)
        assertTrue(!st.offRoute)
    }

    @Test fun `with the dial off the car is held on the pass out and rerouted`() {
        TuneOverride.reader = { key -> if (key == "againstPassM") 0.0 else null }
        val (asked, _) = drive()
        assertTrue("$asked", asked.isNotEmpty())
    }
}
