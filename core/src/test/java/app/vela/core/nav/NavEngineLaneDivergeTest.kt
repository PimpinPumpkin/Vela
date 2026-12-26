package app.vela.core.nav

import app.vela.core.config.TuneOverride
import app.vela.core.data.RouteGeometry
import app.vela.core.data.ValhallaRouter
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

    private fun ix(p: LatLng, bearings: String, entry: String, classes: String = "\"classes\":[\"motorway\"],") =
        """{"location":[${p.lng},${p.lat}],$classes"bearings":$bearings,"entry":$entry,"in":0,"out":1}"""

    /** An open router's step east along the line with [junctions] after its own. */
    private fun step(vararg junctions: String) = Json.parseToJsonElement("""{"maneuver":{"type":"depart","location":[${pt(0.0).lng},${pt(0.0).lat}]},"name":"","ref":"I 80","distance":5000.0,"duration":170.0,
            "intersections":[{"location":[${pt(0.0).lng},${pt(0.0).lat}],"bearings":[90],"entry":[true],"out":0},${junctions.joinToString(",")}]}""").jsonObject

    @Test fun `the open router's freeway junctions give the diverges`() {
        val d = RouteGeometry.divergesOf(step(
            ix(pt(1000.0), "[270,90,110]", "[false,true,true]"),
            ix(pt(2000.0), "[270,90,250]", "[false,true,false]"),
            ix(pt(3000.0), "[270,90,70]", "[false,true,true]"),
            ix(pt(3500.0), "[270,90,120]", "[false,true,true]", classes = ""),
            ix(pt(4000.0), "[270,90,0]", "[false,true,true]", classes = ""),
        ))
        // A ramp off to the right, a branch to the left, and a road off to the right where the
        // router gives no class. Not the on-ramp joining from behind, which cannot be entered, and
        // not a road at 90 degrees.
        assertEquals(listOf(false, true, false), d.map { it.left })
        assertEquals(listOf(true, true, false), d.map { it.freeway })
        assertEquals(pt(1000.0).lng, d[0].at.lng, 1e-6)
        assertEquals(pt(3000.0).lng, d[1].at.lng, 1e-6)
        assertEquals(pt(3500.0).lng, d[2].at.lng, 1e-6)
    }

    // ---- The FOSSGIS server: no classes, the matcher's road pieces say which road it is ----

    /** The matcher's road pieces under the line: one beginning at each of [starts] meters, of [cls]. */
    private fun edges(cls: String?, vararg starts: Double): List<ValhallaRouter.Edge> =
        starts.mapIndexed { i, m -> ValhallaRouter.Edge(emptyList(), (starts.getOrNull(i + 1) ?: 6000.0) - m, pt(m), soft = false, roadClass = cls) }

    /** The freeway route's diverges as the open router gives them with no classes: a ramp off to
     *  the right 400 m before exit 4. */
    private fun classless() = RouteGeometry.divergesOf(step(ix(pt(exitAt - 400.0), "[270,90,110]", "[false,true,true]", classes = "")))

    @Test fun `with no class from the router, a freeway exit passed is a diverge once the matcher's piece there is a motorway`() {
        val raw = classless()
        assertEquals(listOf(false), raw.map { it.freeway })
        // As driven today on FOSSGIS: no diverge, so the lane is said 900 m out.
        val today = exitLines(route(*raw.toTypedArray()))
        assertTrue("$today", today.first().second.contains("use the right lane", ignoreCase = true))
        // The names check's road pieces mark it, and the lane phrase waits until it is passed.
        val r = ValhallaRouter.recheck(route(*raw.toTypedArray()), edges("motorway", 0.0, exitAt - 400.0, exitAt), keepUnplaced = true)
        assertEquals(listOf(true), r.diverges.map { it.freeway })
        val lines = exitLines(r)
        assertFalse("$lines", "lane" in lines.first().second)
        assertTrue("$lines", lines.any { it.first < 400.0 && it.second.startsWith("Use the right lane to take exit 4") })
    }

    @Test fun `a town street's side road is not a diverge`() {
        // A road leaving a town street 60 degrees off straight on passes the angle test; the
        // matcher's piece says the street is a secondary road, so it stays off the lane advice.
        val raw = RouteGeometry.divergesOf(step(ix(pt(exitAt - 400.0), "[270,90,150]", "[false,true,true]", classes = "")))
        assertEquals(1, raw.size)
        val r = ValhallaRouter.recheck(route(*raw.toTypedArray()), edges("secondary", 0.0, exitAt - 400.0, exitAt), keepUnplaced = true)
        assertEquals(listOf(false), r.diverges.map { it.freeway })
        assertEquals(exitLines(route()), exitLines(r))
        // A link to a town street is in that street's class, and a trunk road is not a freeway.
        for (cls in listOf("primary", "trunk", null)) {
            assertEquals(listOf(false), RouteGeometry.freewayDiverges(raw, edges(cls, 0.0, exitAt - 400.0), on = true, reachM = 15.0).map { it.freeway })
        }
    }

    @Test fun `a junction with no road piece starting at it stays as it was`() {
        val near = RouteGeometry.freewayDiverges(classless(), edges("motorway", 0.0, exitAt - 410.0), on = true, reachM = 15.0)
        assertEquals(listOf(true), near.map { it.freeway })
        val far = RouteGeometry.freewayDiverges(classless(), edges("motorway", 0.0, exitAt - 430.0, exitAt), on = true, reachM = 15.0)
        assertEquals(listOf(false), far.map { it.freeway })
        // The open router's own class stands whatever the pieces say.
        val classed = RouteGeometry.divergesOf(step(ix(pt(exitAt - 400.0), "[270,90,110]", "[false,true,true]")))
        assertEquals(listOf(true), RouteGeometry.freewayDiverges(classed, edges("secondary", 0.0, exitAt - 400.0), on = true, reachM = 15.0).map { it.freeway })
    }

    @Test fun `with the dial off the road pieces mark nothing, as before`() {
        assertEquals(listOf(false), RouteGeometry.freewayDiverges(classless(), edges("motorway", 0.0, exitAt - 400.0), on = false, reachM = 15.0).map { it.freeway })
        TuneOverride.reader = { key -> if (key == "divergeEdges") 0.0 else null }
        try {
            val r = ValhallaRouter.recheck(route(*classless().toTypedArray()), edges("motorway", 0.0, exitAt - 400.0, exitAt), keepUnplaced = true)
            assertEquals(listOf(false), r.diverges.map { it.freeway })
            assertEquals(exitLines(route()), exitLines(r))
        } finally { TuneOverride.reader = null }
    }

    @Test fun `the dials default on and clamp`() {
        assertTrue(RouteGeometry.divergeEdges())
        assertEquals(RouteGeometry.DIVERGE_EDGE_M, RouteGeometry.divergeEdgeM(), 0.0)
        for ((v, want) in listOf(1e9 to 50.0, 0.0 to 2.0, Double.NaN to RouteGeometry.DIVERGE_EDGE_M)) {
            TuneOverride.reader = { key -> if (key == "divergeEdgeM") v else null }
            try { assertEquals(want, RouteGeometry.divergeEdgeM(), 0.0) } finally { TuneOverride.reader = null }
        }
    }

    @Test fun `the road pieces' class is read from the matcher's reply`() {
        val line = app.vela.core.data.google.PolylineCodec.encode(listOf(pt(0.0), pt(100.0), pt(200.0)), 6)
        val e = ValhallaRouter.parseEdges("""{"shape":"$line","edges":[
            {"names":["I 80"],"length":0.1,"begin_shape_index":0,"road_class":"motorway","use":"road"},
            {"names":[],"length":0.1,"begin_shape_index":1}]}""")!!
        assertEquals(listOf("motorway", null), e.map { it.roadClass })
    }
}
