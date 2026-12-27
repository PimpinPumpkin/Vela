package app.vela.core.data.naming

import app.vela.core.config.TuneOverride
import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.model.ExitSign
import app.vela.core.model.Lane
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.PassLanes
import app.vela.core.model.ManeuverType
import app.vela.core.model.RoadRename
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.RouteSource
import app.vela.core.model.StepKind
import app.vela.core.model.StepName
import app.vela.core.nav.NavEngine
import app.vela.core.nav.NavEvent
import app.vela.core.nav.NavState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

/**
 * Google's keep at a freeway split that the built route has no step for goes in at Google's point
 * (GoogleKeepFill). A freeway north through the Davis fixture: 1.6 km, then a split where the line
 * bears 3 degrees left for 1.6 km more. Four lanes before it: the left two go on, the right two
 * leave as ramps, so the open router and the match see the road go straight on and say nothing.
 */
class GoogleKeepFillTest {
    private val lat0 = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat0))
    private fun pt(e: Double, n: Double) = LatLng(lat0 + n / 111_320.0, lng0 + e / mPerDegLng)

    private val splitM = 1600.0
    private val bear = Math.toRadians(-3.0)
    /** The point [m] meters along the line. */
    private fun at(m: Double) = if (m <= splitM) pt(0.0, m) else pt(Math.sin(bear) * (m - splitM), splitM + Math.cos(bear) * (m - splitM))
    private val line = (0..320).map { at(it * 10.0) }
    private val total = HybridRoute.lengthOf(line)

    // OSRM's lanes at the split, valid where they go straight on: the third lane goes both ways.
    private val splitLanes = listOf(
        Lane(listOf("straight"), true), Lane(listOf("straight"), true),
        Lane(listOf("straight", "slight right"), true), Lane(listOf("slight right"), false),
    )
    private val ramps = PassLanes(at(splitM + 20.0), splitLanes)

    // Google: "Keep left to continue on I-80 E", whose words name no road the parser reads.
    private val keepLeft = StepName(at(splitM), null, left = true, kind = StepKind.KEEP)
    private fun google(vararg names: StepName, exits: List<ExitSign> = emptyList()) = Route(
        polyline = line, legs = emptyList(), distanceMeters = total, durationSeconds = total / 30.0, durationInTrafficSeconds = null,
        stepNames = names.toList(), exitSigns = exits, source = RouteSource.GOOGLE_NAMED,
    )

    private fun hybrid(vararg ms: Maneuver, passes: List<PassLanes> = listOf(ramps)) = Route(
        polyline = line, legs = listOf(RouteLeg(total, total / 30.0, null, ms.toList())), distanceMeters = total,
        durationSeconds = total / 30.0, durationInTrafficSeconds = null, source = RouteSource.GOOGLE_HYBRID, passLanes = passes,
    )
    private fun depart(len: Double, renames: List<RoadRename> = emptyList()) =
        Maneuver(ManeuverType.DEPART, "Head out on I 80", at(0.0), len, len / 30.0, road = "I 80", ref = "I 80", renames = renames, instructionNoRoad = "Start your route")
    private val arrive = Maneuver(ManeuverType.ARRIVE, "Arrive at your destination", at(total), 0.0, 0.0)
    private val plain get() = hybrid(depart(total), arrive)

    @Before fun english() { NavStringsRegistry.setLocale(Locale.US) }
    @After fun noOverride() { TuneOverride.reader = null }

    private fun starts(r: Route): List<Double> = r.maneuvers.runningFold(0.0) { a, m -> a + m.distanceMeters }.dropLast(1)
    private fun mask(ls: List<Lane>) = ls.joinToString("") { if (it.valid) "X" else "." }

    @Test fun aSplitTheOpenDataSeesAsStraightOnGetsGooglesKeepWithItsLanes() {
        val r = GoogleKeepFill.fill(plain, google(keepLeft))
        assertEquals(1, r.added)
        val ms = r.route.maneuvers
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.KEEP_LEFT, ManeuverType.ARRIVE), ms.map { it.type })
        val keep = ms[1]
        // At Google's point, the steps still tiling the line.
        assertEquals(splitM, starts(r.route)[1], 2.0)
        assertEquals(total, ms.sumOf { it.distanceMeters }, 0.01)
        assertEquals(plain.durationSeconds, ms.sumOf { it.durationSeconds }, 0.01)
        // The road goes on: said as every keep onto the road the car is on is said.
        assertEquals("Keep left to stay on I 80", keep.instruction)
        assertEquals("Keep left", keep.instructionNoRoad)
        assertEquals("I 80", keep.road)
        // The open router's lanes at the junction, lit where they go the route's way.
        assertEquals("XXX.", mask(keep.lanes))
        // Nothing of Google's is left without a step.
        var a = 0.0
        val steps = ms.map { m -> HybridRoute.StepAt(a, m.type).also { a += m.distanceMeters } }
        assertTrue(HybridRoute.googleStepsWithout(steps, line, emptyList(), listOf(keepLeft)).isEmpty())
    }

    @Test fun theDriveSaysAFarAndANearLineWithNoLanePhrase() {
        val r = GoogleKeepFill.fill(plain, google(keepLeft)).route
        var st = NavState()
        val said = ArrayList<Pair<Double, String>>()
        var m = 0.0
        while (m < total - 100.0) {
            val p = at(m)
            val (s, ev) = NavEngine.update(r, st, p, speedMps = 30.0, bearingDeg = 0.0, cornerQuiet = true)
            st = s
            ev.filterIsInstance<NavEvent.Speak>().forEach { if ("keep left" in it.text.lowercase()) said += (splitM - m) to it.text }
            m += 30.0
        }
        assertEquals("$said", 2, said.size)
        assertTrue("$said", said[0].second.startsWith("In "))
        assertTrue("$said", said[1].second.startsWith("Keep left"))
        assertTrue("$said", said.none { "lane" in it.second.lowercase() })
        // Both before the split, none at it.
        assertTrue("$said", said.all { it.first > 30.0 })
    }

    @Test fun aNewNameJustPastTheGoreIsTheRoadTheKeepEnters() {
        // The map calls the left branch US 50 from 60 m past Google's point.
        val r = GoogleKeepFill.fill(hybrid(depart(total, listOf(RoadRename(splitM + 60.0, "US 50", "US 50"))), arrive), google(keepLeft)).route
        val ms = r.maneuvers
        assertEquals("Keep left onto US 50", ms[1].instruction)
        assertEquals("US 50", ms[1].road)
        // The step before ends on the road it was on, and the rename is the keep's own road now.
        assertTrue(ms[0].renames.isEmpty())
        assertTrue(ms[1].renames.isEmpty())
        // A rename well past it stays a rename, on the keep's leg.
        val far = GoogleKeepFill.fill(hybrid(depart(total, listOf(RoadRename(splitM + 900.0, "US 50", "US 50"))), arrive), google(keepLeft)).route.maneuvers
        assertEquals("Keep left to stay on I 80", far[1].instruction)
        assertEquals(900.0, far[1].renames.single().atMeters, 3.0)
    }

    @Test fun googlesRoadNamesTheKeepWhereTheRouteHasNone() {
        val bare = hybrid(depart(total).copy(road = null, ref = null, instruction = "Start your route"), arrive)
        val ms = GoogleKeepFill.fill(bare, google(keepLeft.copy(road = "US-50 E"))).route.maneuvers
        assertEquals("Keep left onto US-50 E", ms[1].instruction)
        // And with neither, a bare keep.
        assertEquals("Keep left", GoogleKeepFill.fill(bare, google(keepLeft)).route.maneuvers[1].instruction)
    }

    @Test fun aStraightOnStepPastTheGoreMovesToItAndBecomesTheKeep() {
        // The open router's "continue" where the map's split is, 100 m past Google's point, with
        // the lanes there.
        val cont = Maneuver(ManeuverType.CONTINUE, "Continue onto I 80", at(splitM + 100.0), total - splitM - 100.0, 50.0, road = "I 80", ref = "I 80", lanes = splitLanes)
        val r = GoogleKeepFill.fill(hybrid(depart(splitM + 100.0), cont, arrive, passes = emptyList()), google(keepLeft))
        assertEquals(1, r.added)
        val ms = r.route.maneuvers
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.KEEP_LEFT, ManeuverType.ARRIVE), ms.map { it.type })
        assertEquals(splitM, ms[0].distanceMeters, 2.0)
        assertEquals(total, ms.sumOf { it.distanceMeters }, 0.01)
        assertEquals("XXX.", mask(ms[1].lanes))
    }

    @Test fun lanesLitOnTheOtherSideOrTooFarAwayAreNotTheKeeps() {
        fun lanesWith(j: PassLanes) = GoogleKeepFill.fill(hybrid(depart(total), arrive, passes = listOf(j)), google(keepLeft)).route.maneuvers[1].lanes
        assertTrue(lanesWith(ramps.copy(lanes = listOf(Lane(listOf("straight"), false), Lane(listOf("slight right"), true)))).isEmpty())
        assertTrue(lanesWith(ramps.copy(lanes = listOf(Lane(listOf("left"), false), Lane(listOf("straight"), true), Lane(listOf("right"), false)))).isEmpty())
        assertTrue(lanesWith(ramps.copy(at = at(splitM + 600.0))).isEmpty())
        // Off the line: a junction on a road the route is not on.
        assertTrue(lanesWith(ramps.copy(at = pt(60.0, splitM + 20.0))).isEmpty())
        // The nearest of two junctions on the line.
        val earlier = PassLanes(at(splitM - 150.0), listOf(Lane(listOf("straight"), true), Lane(listOf("right"), false)))
        val r = GoogleKeepFill.fill(hybrid(depart(total), arrive, passes = listOf(earlier, ramps)), google(keepLeft)).route
        assertEquals("XXX.", mask(r.maneuvers[1].lanes))
    }

    @Test fun theOpenRoutersPassedJunctionsGiveTheirSplitLanes() {
        fun ix(e: Double, lanes: String) = """{"location":[${at(e).lng},${at(e).lat}],"bearings":[0,180],"entry":[true,false],"in":1,"out":0$lanes}"""
        val split = ""","lanes":[{"indications":["straight"],"valid":true},{"indications":["straight"],"valid":true},""" +
            """{"indications":["straight","slight right"],"valid":true},{"indications":["slight right"],"valid":false}]"""
        val all = ""","lanes":[{"indications":["straight"],"valid":true},{"indications":["straight"],"valid":true}]"""
        val step = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"maneuver":{"type":"depart"},"distance":3000.0,"duration":100.0,"intersections":[${ix(0.0, split)},${ix(splitM, split)},${ix(2000.0, all)},${ix(2500.0, "")}]}""",
        ) as kotlinx.serialization.json.JsonObject
        // Not the step's own junction (its lanes are the step's), not one where every lane goes on,
        // not one with none.
        val got = app.vela.core.data.RouteGeometry.passLanesOf(step)
        assertEquals(1, got.size)
        assertEquals(at(splitM).lat, got[0].at.lat, 1e-6)
        assertEquals("XXX.", mask(got[0].lanes))
        assertEquals(listOf("straight", "slight right"), got[0].lanes[2].indications)
    }

    @Test fun aKeepThatAlreadyHasAStepIsNotDoubled() {
        // The route's own keep left 100 m past Google's point is that keep.
        val own = Maneuver(ManeuverType.KEEP_LEFT, "Keep left onto I 80", at(splitM + 100.0), total - splitM - 100.0, 50.0, road = "I 80")
        val route = hybrid(depart(splitM + 100.0), own, arrive)
        val r = GoogleKeepFill.fill(route, google(keepLeft))
        assertEquals(0, r.added)
        assertSame(route, r.route)
        // Filling twice puts in one keep.
        val once = GoogleKeepFill.fill(plain, google(keepLeft)).route
        assertSame(once, GoogleKeepFill.fill(once, google(keepLeft)).route)
    }

    @Test fun withTheSwitchOffTheRouteIsUnchanged() {
        TuneOverride.reader = { key -> if (key == "googleKeepFill") 0.0 else null }
        val route = plain
        val r = GoogleKeepFill.fill(route, google(keepLeft))
        assertSame(route, r.route)
        assertEquals(0, r.added)
    }

    @Test fun exitsTurnsAndKeepsThatStayOnTheRoadAreLeftAlone() {
        val route = plain
        // Google's exit at the split with no step for it: still for the stretches to say.
        val exit = ExitSign(at(splitM), "4", "Covell Blvd", left = false)
        assertSame(route, GoogleKeepFill.fill(route, google(exits = listOf(exit))).route)
        // A keep that stays on the road, and a plain step with a side.
        assertSame(route, GoogleKeepFill.fill(route, google(keepLeft.copy(stays = true))).route)
        assertSame(route, GoogleKeepFill.fill(route, google(keepLeft.copy(kind = null))).route)
        // A slight turn off onto another road counts as a keep.
        assertEquals(ManeuverType.KEEP_RIGHT, GoogleKeepFill.fill(route, google(keepLeft.copy(left = false, kind = StepKind.SLIGHT))).route.maneuvers[1].type)
    }

    @Test fun nothingGoesInBesideAnotherStepOrAtTheTripsEnds() {
        // A ramp the other way 20 m past Google's point: one junction, and the two disagree.
        val ramp = Maneuver(ManeuverType.RAMP_RIGHT, "Take the exit", at(splitM + 20.0), total - splitM - 20.0, 50.0)
        val beside = hybrid(depart(splitM + 20.0), ramp, arrive)
        assertSame(beside, GoogleKeepFill.fill(beside, google(keepLeft)).route)
        // The trip's own first 50 m.
        val route = plain
        assertSame(route, GoogleKeepFill.fill(route, google(keepLeft.copy(at = at(30.0)))).route)
        assertFalse(GoogleKeepFill.fill(route, google(keepLeft)).route === route)
    }

    /** An on-ramp inside a stretch: its step has no road, and the freeway after it is the open
     *  route's. Google's bare keep on that freeway 1.1 km on. */
    private fun onRamp(): Route {
        val stretch = HybridRoute.Stretch(0.0, 500.0)
        val named = listOf(
            Maneuver(ManeuverType.DEPART, "Head north", at(0.0), 100.0, 5.0),
            Maneuver(ManeuverType.RAMP_RIGHT, "Take the ramp on the right toward I 80 East", at(100.0), 400.0, 20.0),
            Maneuver(ManeuverType.ARRIVE, "Arrive", at(500.0), 0.0, 0.0),
        )
        val open = Route(
            line, listOf(RouteLeg(total, total / 30.0, null, listOf(
                Maneuver(ManeuverType.DEPART, "Head north", at(0.0), 100.0, 5.0),
                Maneuver(ManeuverType.RAMP_RIGHT, "Take the ramp on the right toward I 80 East", at(100.0), total - 100.0, 90.0, road = "I 80", ref = "I 80"),
                arrive,
            ))), total, total / 30.0, null, source = RouteSource.OSRM, passLanes = listOf(ramps),
        )
        val bare = keepLeft.copy(left = false, kind = StepKind.SLIGHT)
        val g = google(bare)
        return GoogleKeepFill.fill(HybridRoute.stitch(g, open, listOf(stretch to named))!!, g).route
    }

    @Test fun aKeepPastAnOnRampSaysTheFreewayTheCarIsOn() {
        val ms = onRamp().maneuvers
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.RAMP_RIGHT, ManeuverType.KEEP_RIGHT, ManeuverType.ARRIVE), ms.map { it.type })
        assertEquals("I 80", ms[1].roadAt(450.0).second)
        assertEquals("on the ramp itself the car is on no road yet", null, ms[1].roadAt(300.0).second)
        assertEquals("Keep right to stay on I 80", ms[2].instruction)
        assertEquals("Keep right", ms[2].instructionNoRoad)
        TuneOverride.reader = { key -> if (key == "seamRoad") 0.0 else null }
        assertEquals("Keep right", onRamp().maneuvers[2].instruction)
    }
}
