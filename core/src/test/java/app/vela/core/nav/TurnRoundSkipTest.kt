package app.vela.core.nav

import app.vela.core.config.TuneOverride
import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

/**
 * A route with a loop out and back near its start (a reroute can give one): right, left at the
 * loop's mouth, a U-turn, back to the mouth, right and left again onto the road it started on,
 * then on to a turn 400 m away. A car that turns round on that road short of the loop is placed
 * on the pass back by the against-pass rule, and the steps it jumped over are skipped with
 * nothing said (SPEC 4.6, Progress and off route, dial `againstPassSkip`). Davis fixture, drawn
 * in meters east and north, both passes on one center line as a router draws them.
 */
class TurnRoundSkipTest {
    private val lat = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat))
    private fun at(e: Double, n: Double) = LatLng(lat + n / 111_320.0, lng0 + e / mPerDegLng)

    @Before fun english() { NavStringsRegistry.setLocale(Locale.ENGLISH) }
    @After fun reset() { TuneOverride.reader = null }

    /** East 80 m, right 12 m, left and east 70 m, a U-turn, west 70 m, right 12 m, left and west
     *  400 m, then left and south 200 m. */
    private val route: Route = run {
        val poly = (0..8).map { at(it * 10.0, 0.0) } + listOf(at(80.0, -6.0), at(80.0, -12.0)) +
            (1..7).map { at(80.0 + it * 10.0, -12.0) } + (1..7).map { at(150.0 - it * 10.0, -12.0) } +
            listOf(at(80.0, -6.0), at(80.0, 0.0)) + (1..40).map { at(80.0 - it * 10.0, 0.0) } +
            (1..20).map { at(-320.0, -it * 10.0) }
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east on Covell Boulevard", at(0.0, 0.0), 80.0, 10.0, road = "Covell Boulevard"),
            Maneuver(ManeuverType.TURN_RIGHT, "Turn right onto Oak Avenue", at(80.0, 0.0), 12.0, 3.0, road = "Oak Avenue"),
            Maneuver(ManeuverType.TURN_LEFT, "Turn left onto Russell Boulevard", at(80.0, -12.0), 70.0, 10.0, road = "Russell Boulevard"),
            Maneuver(ManeuverType.UTURN, "Make a U-turn onto Russell Boulevard", at(150.0, -12.0), 70.0, 10.0, road = "Russell Boulevard"),
            Maneuver(ManeuverType.TURN_RIGHT, "Turn right onto Oak Avenue", at(80.0, -12.0), 12.0, 3.0, road = "Oak Avenue"),
            Maneuver(ManeuverType.TURN_LEFT, "Turn left onto Covell Boulevard", at(80.0, 0.0), 400.0, 40.0, road = "Covell Boulevard"),
            Maneuver(ManeuverType.TURN_LEFT, "Turn left onto F Street", at(-320.0, 0.0), 200.0, 20.0, road = "F Street"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", at(-320.0, -200.0), 0.0, 0.0),
        )
        Route(poly, listOf(RouteLeg(844.0, 96.0, null, ms)), 844.0, 96.0, null)
    }

    private class Heard(val fix: Int, val event: NavEvent)

    private fun drive(fixes: List<DoubleArray>): Triple<List<Heard>, NavState, List<Double>> {
        var st = NavState()
        val heard = ArrayList<Heard>()
        val progress = ArrayList<Double>()
        fixes.forEachIndexed { i, f ->
            val (s, ev) = NavEngine.update(route, st, at(f[0], f[1]), speedMps = f[2], bearingDeg = f[3], cornerQuiet = true)
            ev.forEach { heard += Heard(i, it) }
            progress += s.traveledM
            st = s
        }
        return Triple(heard, st, progress)
    }

    /** East in its lane to 74 m, short of the loop's mouth, its own U-turn, then west on the road
     *  it came on. [TURNED] is the first fix going west at 5 m/s or more. */
    private fun turnRound(): List<DoubleArray> =
        (0..8).map { doubleArrayOf(it * 8.0, -2.0, 8.0, 90.0) } +
            listOf(doubleArrayOf(70.0, -2.0, 4.0, 90.0), doubleArrayOf(74.0, 0.0, 3.0, 0.0), doubleArrayOf(72.0, 2.0, 4.0, 270.0)) +
            (1..25).map { doubleArrayOf(72.0 - it * 8.0, 2.0, 8.0, 270.0) }

    private val TURNED = 12

    /** The line of the turn at the loop's mouth on the way back, with the turn after it. */
    private val MOUTH = "Turn right onto Oak Avenue. Then you'll turn left onto Covell Boulevard"

    private fun lines(heard: List<Heard>, from: Int) = heard.filter { it.fix >= from }.mapNotNull { (it.event as? NavEvent.Speak)?.text }
    private fun buzzes(heard: List<Heard>, from: Int) = heard.filter { it.fix >= from }.mapNotNull { it.event as? NavEvent.Haptic }.filter { !it.approaching }
    private fun reroutes(heard: List<Heard>) = heard.filter { it.event == NavEvent.RerouteNeeded }.map { it.fix }

    @Test fun `a car that turns round short of the loop hears nothing for the turns it skipped`() {
        val (heard, st, progress) = drive(turnRound())
        // The jump to the pass back, past both turns at the mouth, is taken on the second fix.
        assertTrue("$progress", progress[TURNED] < 100.0 && progress[TURNED + 1] in 250.0..280.0)
        assertEquals(emptyList<Int>(), reroutes(heard))
        // Guidance goes on with the turn ahead: no line and no buzz for the steps it skipped.
        val after = lines(heard, TURNED)
        assertTrue("$after", after.none { "Oak Avenue" in it || "Covell Boulevard" in it || "U-turn" in it })
        assertEquals("$after", "In 400 meters, turn left onto F Street", after.firstOrNull())
        assertEquals(emptyList<NavEvent.Haptic>(), buzzes(heard, TURNED))
        assertEquals(6, st.stepIndex)
        assertTrue(!st.offRoute)
    }

    @Test fun `with the dial off the turn at the loop's mouth is said after the car turned round`() {
        TuneOverride.reader = { key -> if (key == "againstPassSkip") 0.0 else null }
        val (heard, st, _) = drive(turnRound())
        assertTrue("${lines(heard, TURNED)}", MOUTH in lines(heard, TURNED))
        assertTrue(buzzes(heard, TURNED).isNotEmpty())
        // The rest of the rule holds: on the route, no reroute.
        assertEquals(emptyList<Int>(), reroutes(heard))
        assertEquals(6, st.stepIndex)
    }

    @Test fun `a car that drives the loop as told hears each of its turns`() {
        // Along the line at 8 m/s, its course the line's own.
        val cum = NavEngine.cumulative(route.polyline)
        val fixes = (0..56).map { i ->
            val m = i * 8.0 + 1.0
            val p = RouteProjection.pointAt(route.polyline, cum, m)
            val q = RouteProjection.pointAt(route.polyline, cum, m + 1.0)
            val course = (Math.toDegrees(Math.atan2((q.lng - p.lng) * mPerDegLng, (q.lat - p.lat) * 111_320.0)) + 360.0) % 360.0
            doubleArrayOf((p.lng - lng0) * mPerDegLng, (p.lat - lat) * 111_320.0, 8.0, course)
        }
        val (heard, st, _) = drive(fixes)
        val said = lines(heard, 0)
        assertEquals(emptyList<Int>(), reroutes(heard))
        assertTrue("$said", said.any { it.startsWith("Make a U-turn") })
        assertTrue("$said", MOUTH in said)
        assertTrue("$said", "In 400 meters, turn left onto F Street" in said)
        assertEquals(6, st.stepIndex)
    }
}
