package app.vela.core.nav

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
 * A drive's far line for an exit approached in a slowdown (NavEngine.update, FAR_HOLD_M): the far
 * band is held at what it was on the approach, so braking for traffic in the last kilometer does
 * not pull the first line in to the 400 m floor. A freeway east through the Davis fixture, exit
 * 4 at 5 km, a fix a second.
 */
class NavEngineFarHoldTest {
    private val lat = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat))
    private fun pt(e: Double) = LatLng(lat, lng0 + e / mPerDegLng)

    @Before fun setUp() { NavStringsRegistry.setLocale(Locale.US) }
    @After fun reset() { SpokenDetail.mode = SpokenDetail.Mode.FULL }

    private val exitAt = 5000.0
    private val route: Route = run {
        val poly = (0..600).map { pt(it * 10.0) }
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east on I 80", pt(0.0), exitAt, 170.0, road = "I 80"),
            Maneuver(ManeuverType.RAMP_RIGHT, "Take exit 4 toward Covell Blvd", pt(exitAt), 1000.0, 60.0, instructionNoRoad = "Take exit 4 toward Covell Blvd"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", pt(6000.0), 0.0, 0.0),
        )
        Route(poly, listOf(RouteLeg(6000.0, 230.0, null, ms)), 6000.0, 230.0, null)
    }

    /** Drives [r] with a fix a second at [speed] (m/s at meters along); each line with the meters
     *  left to the exit. */
    private fun drive(r: Route, quiet: Boolean, speed: (Double) -> Double): List<Pair<Double, String>> {
        var st = NavState()
        val said = ArrayList<Pair<Double, String>>()
        var m = 0.0
        while (m < 5900.0) {
            val v = speed(m)
            val (s, ev) = NavEngine.update(r, st, pt(m), speedMps = v, bearingDeg = 90.0, cornerQuiet = quiet)
            st = s
            ev.filterIsInstance<NavEvent.Speak>().forEach { said += (exitAt - m) to it.text }
            if (st.arrived) break
            m += v
        }
        return said
    }

    /** 30 m/s, braking from 1.2 km before the exit to a 4 m/s crawl 600 m before it. */
    private fun slowdown(m: Double): Double = when {
        m < exitAt - 1200.0 -> 30.0
        m < exitAt - 600.0 -> 30.0 - 26.0 * (m - (exitAt - 1200.0)) / 600.0
        else -> 4.0
    }

    @Test fun `an exit approached in a slowdown keeps its far line from cruising speed`() {
        val said = drive(route, quiet = true, speed = ::slowdown)
        val exitLines = said.filter { "exit 4" in it.second }
        assertTrue("$said", exitLines.isNotEmpty())
        val first = exitLines.first()
        // Held at 35 s of 30 m/s (1050 m). Without the hold it came at the 400 m floor.
        assertTrue("first exit line ${first.first.toInt()} m out: $said", first.first >= 800.0)
        assertTrue("$said", first.second.startsWith("In "))
        // Its near line still comes at the crawl's own near band.
        assertTrue("$said", exitLines.drop(1).any { it.first <= 160.0 })
    }

    @Test fun `the speed before the step before is not held`() {
        // A freeway exit at 2 km, then a right turn 460 m down the ramp: the 30 m/s of the last
        // fixes before the gore is not the turn's band. On the ramp the car does 12 m/s (420 m, 400).
        val poly = (0..300).map { pt(it * 10.0) }
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east on I 80", pt(0.0), 2000.0, 70.0, road = "I 80"),
            Maneuver(ManeuverType.RAMP_RIGHT, "Take exit 4 toward Covell Blvd", pt(2000.0), 460.0, 40.0),
            Maneuver(ManeuverType.TURN_RIGHT, "Turn right onto Covell Blvd", pt(2460.0), 540.0, 45.0, road = "Covell Blvd", instructionNoRoad = "Turn right"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", pt(3000.0), 0.0, 0.0),
        )
        val r = Route(poly, listOf(RouteLeg(3000.0, 155.0, null, ms)), 3000.0, 155.0, null)
        var st = NavState()
        val said = ArrayList<Pair<Double, String>>()
        var m = 0.0
        while (m < 2900.0) {
            val v = if (m < 2000.0) 30.0 else 12.0
            val (s, ev) = NavEngine.update(r, st, pt(m), speedMps = v, bearingDeg = 90.0, cornerQuiet = true)
            st = s
            ev.filterIsInstance<NavEvent.Speak>().forEach { said += m to it.text }
            m += v
        }
        val first = said.first { "Covell Blvd" in it.second && "exit" !in it.second }
        assertTrue("first line for the turn at ${first.first.toInt()} m: $said", 2460.0 - first.first <= 410.0)
    }

    @Test fun `a town turn keeps the live band`() {
        // The same slowdown before a right turn in town: its far line follows the speed.
        val town = route.copy(legs = route.legs.map { leg ->
            leg.copy(maneuvers = leg.maneuvers.map { m ->
                if (m.type == ManeuverType.RAMP_RIGHT) m.copy(type = ManeuverType.TURN_RIGHT, instruction = "Turn right onto Covell Blvd", road = "Covell Blvd", instructionNoRoad = "Turn right") else m
            })
        })
        val said = drive(town, quiet = true, speed = ::slowdown)
        val first = said.first { "Covell Blvd" in it.second }
        assertTrue("first line for the turn ${first.first.toInt()} m out: $said", first.first <= 400.0)
    }

    @Test fun `a crawl from the start keeps the live band`() {
        val said = drive(route, quiet = true) { 4.0 }
        val first = said.first { "exit 4" in it.second }
        assertTrue("first exit line ${first.first.toInt()} m out: $said", first.first <= 400.0)
    }

    @Test fun `a walk or ride keeps the live band`() {
        // The same slowdown with no corner quiet (walking, cycling): the band follows the speed.
        val said = drive(route, quiet = false, speed = ::slowdown)
        val first = said.first { "exit 4" in it.second }
        assertTrue("first exit line ${first.first.toInt()} m out: $said", first.first < 800.0)
    }

    @Test fun `a route swapped in on the same exit keeps the held band`() {
        var st = NavState()
        var m = 0.0
        while (m < exitAt - 1500.0) {
            st = NavEngine.update(route, st, pt(m), speedMps = 30.0, bearingDeg = 90.0, cornerQuiet = true).first
            m += 30.0
        }
        assertEquals(1, st.farHeldStep)
        assertEquals(1050.0, st.farHeldM, 0.1)
        // A re-check's route from the car down the same line takes the band over.
        val poly = (0..((6000.0 - m) / 10).toInt()).map { pt(m + it * 10.0) }
        val again = Route(
            poly,
            listOf(RouteLeg(6000.0 - m, 100.0, null, listOf(
                Maneuver(ManeuverType.DEPART, "Head east on I 80", pt(m), exitAt - m, 50.0, road = "I 80"),
                Maneuver(ManeuverType.RAMP_RIGHT, "Take exit 4 toward Covell Blvd", pt(exitAt), 1000.0, 60.0, instructionNoRoad = "Take exit 4 toward Covell Blvd"),
                Maneuver(ManeuverType.ARRIVE, "Arrive", pt(6000.0), 0.0, 0.0),
            ))),
            6000.0 - m, 100.0, null,
        )
        val carried = NavEngine.carrySaid(route, st, again, pt(m), NavState())
        assertEquals(1, carried.stepIndex)
        assertEquals(1, carried.farHeldStep)
        assertEquals(1050.0, carried.farHeldM, 0.1)
        // Then at a crawl the exit's first line still comes at the held distance.
        var s2 = carried
        val said = ArrayList<Pair<Double, String>>()
        while (m < exitAt) {
            val (s, ev) = NavEngine.update(again, s2, pt(m), speedMps = 4.0, bearingDeg = 90.0, cornerQuiet = true)
            s2 = s
            ev.filterIsInstance<NavEvent.Speak>().forEach { said += (exitAt - m) to it.text }
            m += 4.0
        }
        assertTrue("$said", said.first { "exit 4" in it.second }.first >= 800.0)
    }
}
