package app.vela.core.data

import app.vela.core.data.naming.NamedLine
import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.RouteSource
import app.vela.core.nav.WalkDials
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

/**
 * The open foot router's walk where the sidewalks are mapped as ways of their own (SPEC 4.3,
 * Walking): every turn is bare and a crossing between the two sidewalks is a pair of turns
 * ("Turn right, then turn left"). Davis fixture: Russell Boulevard runs east, its sidewalks 12 m
 * either side of it, 24 m apart.
 */
class WalkStepsTest {
    private val lat0 = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat0))
    private fun pt(e: Double, n: Double) = LatLng(lat0 + n / 111_320.0, lng0 + e / mPerDegLng)

    @Before fun english() = NavStringsRegistry.setLocale(Locale.ENGLISH)

    private val russell = NamedLine("Russell Boulevard", null, "secondary", listOf(pt(-100.0, 0.0), pt(600.0, 0.0)))

    /** East 200 m on the north sidewalk, across [gap] meters to the south one, then east 200 m. */
    private fun crossing(gap: Double = 24.0): Route {
        val half = gap / 2
        val line = (0..20).map { pt(it * 10.0, half) } + (1 until gap.toInt()).map { pt(200.0, half - it) } + (0..20).map { pt(200.0 + it * 10.0, -half) }
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Start your route", pt(0.0, half), 200.0, 143.0),
            Maneuver(ManeuverType.TURN_RIGHT, "Turn right", pt(200.0, half), gap, gap / 1.4),
            Maneuver(ManeuverType.TURN_LEFT, "Turn left", pt(200.0, -half), 200.0, 143.0),
            Maneuver(ManeuverType.ARRIVE, "Arrive at your destination", pt(400.0, -half), 0.0, 0.0),
        )
        val len = 400.0 + gap
        return Route(line, listOf(RouteLeg(len, len / 1.4, null, ms)), len, len / 1.4, null, source = RouteSource.OSRM)
    }

    private fun types(r: Route) = r.maneuvers.map { it.type }

    @Test fun `the router's own steps turn twice to cross between the sidewalks`() {
        // What a walk said before: "Turn right, then turn left", both bare. A ride's 15 m jog
        // leaves a 24 m crossing as it is.
        val r = crossing()
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.TURN_RIGHT, ManeuverType.TURN_LEFT, ManeuverType.ARRIVE), types(r))
        assertEquals(0, WalkSteps.namedSteps(r))
        assertEquals(types(r), types(TrackRide.withoutJogs(r)))
    }

    @Test fun `a crossing between the sidewalks is no turn on a walk`() {
        val out = WalkSteps.tidy(crossing(), lines = null, jogM = WalkDials.JOG_M)
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.ARRIVE), types(out))
        assertEquals(424.0, out.maneuvers.first().distanceMeters, 0.5)
        assertEquals(RouteSource.OSRM, out.source)
        assertTrue(out.made, "walkJogs=2" in out.made)
        assertEquals(crossing().polyline, out.polyline) // the line itself never moves
    }

    @Test fun `the walk takes the street's name from the tiles`() {
        val out = WalkSteps.tidy(crossing(), lines = listOf(russell), jogM = WalkDials.JOG_M)
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.ARRIVE), types(out))
        assertEquals("Russell Boulevard", out.maneuvers.first().road)
        assertTrue(out.maneuvers.first().instruction, out.maneuvers.first().instruction.endsWith("Russell Boulevard"))
        assertEquals(RouteSource.OSRM, out.source)
        assertTrue(out.made, "walkNamed" in out.made)
    }

    @Test fun `an offset farther than the jog is a real pair of turns`() {
        val out = WalkSteps.tidy(crossing(gap = 40.0), lines = null, jogM = WalkDials.JOG_M)
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.TURN_RIGHT, ManeuverType.TURN_LEFT, ManeuverType.ARRIVE), types(out))
    }

    @Test fun `tiles that name nothing more and switches off leave the walk alone`() {
        val far = NamedLine("Fifth Street", null, "minor", listOf(pt(-100.0, 400.0), pt(600.0, 400.0)))
        val r = crossing()
        assertSame(r, WalkSteps.tidy(r, lines = listOf(far), jogM = null))
        assertSame(r, WalkSteps.tidy(r, lines = null, jogM = null))
    }

    @Test fun `a walk with a ferry keeps the router's steps`() {
        val r = crossing()
        val leg = r.legs.first()
        val ferry = leg.maneuvers.toMutableList().also { it[2] = it[2].copy(type = ManeuverType.CONTINUE, instruction = NavStringsRegistry.current().ferry()) }
        val withFerry = r.copy(legs = listOf(leg.copy(maneuvers = ferry)))
        assertEquals(false, WalkSteps.nameable(withFerry))
    }
}
