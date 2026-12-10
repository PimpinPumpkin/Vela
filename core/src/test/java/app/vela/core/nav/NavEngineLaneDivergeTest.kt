package app.vela.core.nav

import app.vela.core.data.RouteGeometry
import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.model.Diverge
import app.vela.core.model.Lane
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

/**
 * A drive's lane phrase waits while another ramp leaves the freeway to the same side before the
 * step (NavEngine.divergeBefore, Route.diverges): at that moment the step's lane leads there. A
 * freeway east through the Davis fixture, exit 4 to the right at 5 km, a right ramp splitting off
 * 400 m before it, 30 m/s, a fix a second.
 */
class NavEngineLaneDivergeTest {
    private val lat = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat))
    private fun pt(e: Double, n: Double = 0.0) = LatLng(lat + n / 111_320.0, lng0 + e / mPerDegLng)

    @Before fun setUp() { NavStringsRegistry.setLocale(Locale.US) }

    private val exitAt = 5000.0
    private fun route(vararg diverges: Diverge): Route {
        val poly = (0..600).map { pt(it * 10.0) }
        val gore = listOf(Lane(listOf("none"), false), Lane(listOf("none"), false), Lane(listOf("slight right"), true))
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east on I 80", pt(0.0), exitAt, 170.0, road = "I 80"),
            Maneuver(ManeuverType.RAMP_RIGHT, "Take exit 4 toward Covell Blvd", pt(exitAt), 1000.0, 60.0, lanes = gore, instructionNoRoad = "Take exit 4 toward Covell Blvd"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", pt(6000.0), 0.0, 0.0),
        )
        return Route(poly, listOf(RouteLeg(6000.0, 230.0, null, ms)), 6000.0, 230.0, null, diverges = diverges.toList())
    }

    /** The exit's lines on a drive at 30 m/s, each with the meters left to the exit. */
    private fun exitLines(r: Route, quiet: Boolean = true): List<Pair<Double, String>> {
        var st = NavState()
        val said = ArrayList<Pair<Double, String>>()
        var m = 0.0
        while (m < 5900.0) {
            val (s, ev) = NavEngine.update(r, st, pt(m), speedMps = 30.0, bearingDeg = 90.0, cornerQuiet = quiet)
            st = s
            ev.filterIsInstance<NavEvent.Speak>().forEach { if ("exit 4" in it.text) said += (exitAt - m) to it.text }
            m += 30.0
        }
        return said
    }

    @Test fun `a right ramp before the exit holds its lane phrase until it is passed`() {
        val lines = exitLines(route(Diverge(pt(exitAt - 400.0), left = false)))
        assertTrue("$lines", lines.size >= 2)
        // The far line, before the other ramp, names no lane.
        val far = lines.first()
        assertTrue("$lines", far.first > 400.0)
        assertFalse("$lines", "lane" in far.second)
        // Past it, the near line names the lane.
        assertTrue("$lines", lines.any { it.first < 400.0 && it.second.startsWith("Use the right lane to take exit 4") })
    }

    @Test fun `with no ramp before it, or one to the other side or at its own gore, the lane is said at once`() {
        fun firstLine(r: Route) = exitLines(r).first().second
        assertTrue(firstLine(route()).contains("Use the right lane", ignoreCase = true))
        assertTrue(firstLine(route(Diverge(pt(exitAt - 400.0), left = true))).contains("Use the right lane", ignoreCase = true))
        assertTrue(firstLine(route(Diverge(pt(exitAt - 40.0), left = false))).contains("Use the right lane", ignoreCase = true))
        // One off the line (where a hybrid's open route went another way) is not on the route.
        assertTrue(firstLine(route(Diverge(pt(exitAt - 400.0, 60.0), left = false))).contains("Use the right lane", ignoreCase = true))
        // Behind the car: a ramp it has passed.
        assertTrue(firstLine(route(Diverge(pt(1000.0), left = false))).contains("Use the right lane", ignoreCase = true))
    }

    @Test fun `walking and cycling keep their lanes`() {
        val lines = exitLines(route(Diverge(pt(exitAt - 400.0), left = false)), quiet = false)
        assertTrue("$lines", lines.first().second.contains("lane"))
    }

    @Test fun `the open router's freeway junctions give the diverges`() {
        fun ix(p: LatLng, bearings: String, entry: String, classes: String = "\"classes\":[\"motorway\"],") =
            """{"location":[${p.lng},${p.lat}],$classes"bearings":$bearings,"entry":$entry,"in":0,"out":1}"""
        val step = Json.parseToJsonElement("""{"maneuver":{"type":"depart","location":[${pt(0.0).lng},${pt(0.0).lat}]},"name":"","ref":"I 80","distance":5000.0,"duration":170.0,
            "intersections":[{"location":[${pt(0.0).lng},${pt(0.0).lat}],"bearings":[90],"entry":[true],"out":0},
              ${ix(pt(1000.0), "[270,90,110]", "[false,true,true]")},
              ${ix(pt(2000.0), "[270,90,250]", "[false,true,false]")},
              ${ix(pt(3000.0), "[270,90,70]", "[false,true,true]")},
              ${ix(pt(4000.0), "[270,90,0]", "[false,true,true]", classes = "")}]}""").jsonObject
        val d = RouteGeometry.divergesOf(step)
        // A ramp off to the right, and a branch to the left. Not the on-ramp joining from behind,
        // which cannot be entered, and not a junction off the freeway.
        assertEquals(listOf(false, true), d.map { it.left })
        assertEquals(pt(1000.0).lng, d[0].at.lng, 1e-6)
        assertEquals(pt(3000.0).lng, d[1].at.lng, 1e-6)
    }
}
