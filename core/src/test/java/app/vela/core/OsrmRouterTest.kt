package app.vela.core

import app.vela.core.data.RouteGeometry
import app.vela.core.data.TrafficControl
import app.vela.core.model.LatLng
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The open router (OSRM) is now the PRIMARY turn-by-turn source — Google's keyless endpoint returns
 * abbreviated steps for longer routes, OSRM gives them all with street names. These cover the bits
 * with logic: mapping OSRM's `maneuver.type`+`modifier` to Vela's [ManeuverType] (arrow + haptic),
 * and synthesizing the human instruction (OSRM ships none).
 */
class OsrmRouterTest {
    @Test fun typesMapToVela() {
        assertEquals(ManeuverType.DEPART, RouteGeometry.osrmType("depart", "left"))
        assertEquals(ManeuverType.ARRIVE, RouteGeometry.osrmType("arrive", null))
        assertEquals(ManeuverType.TURN_RIGHT, RouteGeometry.osrmType("turn", "right"))
        assertEquals(ManeuverType.SLIGHT_LEFT, RouteGeometry.osrmType("turn", "slight left"))
        // Same-physical-road straight-ons (name change or not) are CONTINUE — voice-silent in
        // NavEngine ("it keeps saying continue on the road I'm already on"). Pins for the whole
        // safety boundary of that silence:
        assertEquals(ManeuverType.CONTINUE, RouteGeometry.osrmType("new name", "straight"))
        assertEquals(ManeuverType.CONTINUE, RouteGeometry.osrmType("continue", "straight"))
        assertEquals(ManeuverType.CONTINUE, RouteGeometry.osrmType("continue", null))
        assertEquals(ManeuverType.TURN_LEFT, RouteGeometry.osrmType("continue", "left"))     // 90° bend keeping the name — SPOKEN
        // A "new name" step is a plain rename — OSRM stamps a few-degree slight bearing artifact on a
        // straight rename node (Olive Dr → Richards Blvd), so slight left/right on a NEW NAME is still
        // CONTINUE (silent). "continue"+slight stays a real bend (spoken) — the branch is split on purpose.
        assertEquals(ManeuverType.CONTINUE, RouteGeometry.osrmType("new name", "slight right"))
        assertEquals(ManeuverType.CONTINUE, RouteGeometry.osrmType("new name", "slight left"))
        assertEquals(ManeuverType.CONTINUE, RouteGeometry.osrmType("new name", null))
        assertEquals(ManeuverType.STRAIGHT, RouteGeometry.osrmType("turn", "straight"))      // junction where straight is a CHOICE — SPOKEN
        assertEquals(ManeuverType.FORK_RIGHT, RouteGeometry.osrmType("fork", "straight"))    // a fork is never silenced
        assertEquals(ManeuverType.ROUNDABOUT, RouteGeometry.osrmType("roundabout", "right"))
        assertEquals(ManeuverType.EXIT_ROUNDABOUT, RouteGeometry.osrmType("exit roundabout", "straight")) // OSRM's exit step carries the exit number
        assertEquals(ManeuverType.RAMP_RIGHT, RouteGeometry.osrmType("on ramp", "slight right"))
        assertEquals(ManeuverType.MERGE, RouteGeometry.osrmType("merge", "left"))
        assertEquals(ManeuverType.UTURN, RouteGeometry.osrmType("turn", "uturn"))
    }

    @Test fun signlessStraightRampIsARename() {
        // A dual carriageway continuing straight through a name change is often tagged *_link in
        // OSM, so OSRM calls it "on ramp" - with no sign destinations and a straight modifier.
        // That reclassifies to the rename path (silent CONTINUE), never "Take the ramp".
        assertEquals("new name", RouteGeometry.rampReclass("on ramp", "straight", null))
        assertEquals("new name", RouteGeometry.rampReclass("on ramp", null, null))
        assertEquals("new name", RouteGeometry.rampReclass("ramp", "straight", null))
        // A REAL entrance keeps the ramp: it has a sign, or you must steer onto it.
        assertEquals("on ramp", RouteGeometry.rampReclass("on ramp", "straight", "I 80 East: Sacramento"))
        assertEquals("on ramp", RouteGeometry.rampReclass("on ramp", "slight right", null))
        assertEquals("on ramp", RouteGeometry.rampReclass("on ramp", "right", null))
        assertEquals("off ramp", RouteGeometry.rampReclass("off ramp", "straight", null)) // exits untouched
    }

    @Test fun phrasesReadNaturally() {
        assertEquals("Turn right onto the local street", RouteGeometry.osrmPhrase("turn", "right", "the local street", null, null, null))
        assertEquals("Continue onto Olive Dr", RouteGeometry.osrmPhrase("new name", "straight", "Olive Dr", null, null, null))
        assertEquals("Arrive at your destination", RouteGeometry.osrmPhrase("arrive", null, null, null, null, null))
        assertEquals("At the roundabout, take the 2nd exit onto Main St", RouteGeometry.osrmPhrase("roundabout", null, "Main St", null, null, 2))
        assertEquals("At the roundabout, go straight through onto Main St, the 2nd exit", RouteGeometry.osrmPhrase("roundabout", "straight", "Main St", null, null, 2))
        assertEquals("At the roundabout, take the 3rd exit", RouteGeometry.osrmPhrase("roundabout", "left", null, null, null, 3))
        assertEquals("At the roundabout, take the 11th exit", RouteGeometry.osrmPhrase("roundabout", "left", null, null, null, 11))
        assertEquals("Head out on Elm St", RouteGeometry.osrmPhrase("depart", "left", "Elm St", null, null, null))
    }

    // Highways identify by ref, not name — the ref must reach the text (so it reads right AND the banner
    // can pull a shield out of it). Regression for the "take the exit / no street / no shield" field bug.
    @Test fun highwayRefsAndExits() {
        // ref carried in as `road` (parseOsrmRoute does name ?: ref) → named continue + a shield-able "I 80"
        assertEquals("Continue onto I 80", RouteGeometry.osrmPhrase("new name", "straight", "I 80", null, null, null))
        assertEquals("Merge toward I 90 E", RouteGeometry.osrmPhrase("merge", "slight right", "I 90 E", "I 90 E", null, null))
        // off ramp: exit number + sign destination (both carry through to the banner as tab + shield)
        assertEquals("Take exit 15 toward I-80 E: Sacramento", RouteGeometry.osrmPhrase("off ramp", "right", null, "I-80 E: Sacramento", "15", null))
        assertEquals("Take the exit toward Reno", RouteGeometry.osrmPhrase("off ramp", "right", null, "Reno", null, null))
        assertEquals("Take the exit", RouteGeometry.osrmPhrase("off ramp", "right", null, null, null, null))
    }

    // Traffic-aware routing (option 3): only re-route through Google's path when it genuinely diverges.
    private fun route(poly: List<LatLng>) = Route(poly, emptyList(), 0.0, 0.0, null)

    @Test fun divergenceDetectsRerouting() {
        val north = (0..10).map { LatLng(38.55 + it * 0.002, -121.74) }      // straight north
        val nearNorth = (0..10).map { LatLng(38.55 + it * 0.002, -121.739) } // ~87 m east, parallel
        val eastSwing = (0..10).map { LatLng(38.55, -121.74 + it * 0.006) }  // peels off east instead
        assertFalse("parallel ~75m route is NOT a reroute", RouteGeometry.divergent(route(north), route(nearNorth)))
        assertTrue("a route that peels far off IS a reroute", RouteGeometry.divergent(route(north), route(eastSwing)))
    }

    @Test fun sampleViasSpacedAlongTheLine() {
        val poly = (0..40).map { LatLng(38.55 + it * 0.001, -121.74) }
        val vias = RouteGeometry.sampleVias(poly)
        assertEquals(12, vias.size) // dense enough to follow a diverged path, sparse enough to keep turns
        // interior only (never the origin/destination endpoints) and strictly in order along the route
        assertTrue("first via is past the origin", vias.first().lat > poly.first().lat)
        assertTrue("last via is before the destination", vias.last().lat < poly.last().lat)
        assertTrue("vias run monotonically along the route", (1 until vias.size).all { vias[it].lat > vias[it - 1].lat })
    }

    @Test fun sampleViasDegradesOnTinyPolylines() {
        assertTrue(RouteGeometry.sampleVias((0..1).map { LatLng(38.5 + it, -121.7) }).isEmpty())
        // a 3-point line has exactly one interior point → one via, no crash
        assertEquals(1, RouteGeometry.sampleVias((0..2).map { LatLng(38.5 + it * 0.01, -121.7) }).size)
    }

    private fun man(t: ManeuverType, dist: Double) =
        app.vela.core.model.Maneuver(t, "x", LatLng(0.0, 0.0), dist, 0.0)

    // ~150 m eastbound line; DEPART at the start, TURN_LEFT at the end (so a signal on the approach counts).
    private fun straightRoute(): Route {
        val poly = (0..4).map { LatLng(38.5, -121.7 + it * 0.0005) }
        val mans = listOf(
            app.vela.core.model.Maneuver(ManeuverType.DEPART, "Head east", poly[0], 150.0, 0.0),
            app.vela.core.model.Maneuver(ManeuverType.TURN_LEFT, "Turn left onto Main Street", poly[4], 0.0, 0.0),
        )
        return Route(poly, listOf(RouteLeg(150.0, 0.0, null, mans)), 150.0, 0.0, null)
    }

    @Test fun lightGuidanceMarksOneSignalBeforeATurn() {
        val onApproach = LatLng(38.5, -121.7 + 0.001) // sits on the driven line, before the turn
        val out = RouteGeometry.enrichWithLights(straightRoute(), listOf(onApproach))
        val turn = out.legs[0].maneuvers.last()
        assertEquals("the words on the card are untouched", "Turn left onto Main Street", turn.instruction)
        assertEquals(1, turn.lightsBeforeM.size)
        assertTrue("about 87 m before the turn: ${turn.lightsBeforeM}", turn.lightsBeforeM.single() in 75.0..100.0)
    }

    @Test fun lightGuidanceLeavesTheRouteAloneWhenNothingIsOnTheApproach() {
        val route = straightRoute()
        // No signals, or a signal about 1 km off the route: the very same route comes back, which
        // is how the caller knows there is nothing to hand the session.
        assertTrue(RouteGeometry.enrichWithLights(route, emptyList()) === route)
        assertTrue(RouteGeometry.enrichWithLights(route, listOf(LatLng(38.51, -121.7))) === route)
    }

    @Test fun lightAtTheTurnVertexIsTheTurnsOwnNotOneToPass() {
        // A signal at the turn intersection is the one you turn AT, not one to "pass" first (the
        // approach walk starts at poly[toIdx], the turn vertex): it marks the turn instead.
        val route = straightRoute()
        val atTurn = LatLng(38.5, -121.7 + 0.002) // poly[4], the TURN_LEFT vertex
        val turn = RouteGeometry.enrichWithLights(route, listOf(atTurn)).legs[0].maneuvers.last()
        assertTrue(turn.lightsBeforeM.isEmpty())
        assertTrue(turn.lightAtTurn)
        val stopLine = LatLng(38.5, -121.7 + 0.0018) // about 17 m before the junction, on the line
        val t2 = RouteGeometry.enrichWithLights(route, listOf(stopLine)).legs[0].maneuvers.last()
        assertTrue("a light at the stop line is the turn's own", t2.lightAtTurn && t2.lightsBeforeM.isEmpty())
    }

    @Test fun aSignalThatGuardsALevelCrossingIsNotALightToPass() {
        // East 314 m to a left turn at a light (its stop line 15 m before the junction). A junction
        // with a light 200 m before the turn, and a railway crossing 70 m before it with its own
        // road signal at the stop line, 10 m before the tracks.
        fun at(m: Double) = LatLng(38.5, -121.7 + m / 87_150.0)
        val poly = (0..18).map { LatLng(38.5, -121.7 + it * 0.0002) }
        val turnM = 0.0036 * 87_150.0
        val route = Route(
            poly,
            listOf(RouteLeg(turnM, 0.0, null, listOf(
                app.vela.core.model.Maneuver(ManeuverType.DEPART, "Head east", poly[0], turnM, 0.0),
                app.vela.core.model.Maneuver(ManeuverType.TURN_LEFT, "Turn left onto Main Street", poly[18], 0.0, 0.0),
            ))),
            turnM, 0.0, null,
        )
        val signals = listOf(at(turnM - 200.0), at(turnM - 80.0), at(turnM - 15.0))
        val crossing = at(turnM - 70.0)
        fun turn(crossings: List<LatLng>) = RouteGeometry.enrichWithLights(route, signals, emptyList(), crossings).legs[0].maneuvers.last()
        // Counted, the crossing's signal made "Go past this light, then at the next one".
        assertEquals(2, turn(emptyList()).lightsBeforeM.size)
        val t = turn(listOf(crossing))
        assertEquals("only the junction 200 m out is a light to pass: ${t.lightsBeforeM}", 1, t.lightsBeforeM.size)
        assertEquals(200.0, t.lightsBeforeM.single(), 15.0)
        assertTrue(t.lightAtTurn)
        // A crossing 50 m from every signal leaves them all.
        assertEquals(2, turn(listOf(at(turnM - 130.0))).lightsBeforeM.size)
        // A crossing beside the turn's own junction does not take its light.
        assertTrue(turn(listOf(at(turnM - 25.0))).lightAtTurn)
        // One off the driven line (a track beside a parallel street) guards nothing on it.
        assertEquals(2, turn(listOf(LatLng(38.5008, -121.7 + (turnM - 75.0) / 87_150.0))).lightsBeforeM.size)
        // A signal mapped as the crossing's own is a crossing.
        assertEquals(TrafficControl.Kind.RAIL_CROSSING, app.vela.core.data.OverpassTrafficSignals.kindOf(mapOf("highway" to "traffic_signals", "traffic_signals" to "level_crossing")))
        assertEquals(TrafficControl.Kind.SIGNAL, app.vela.core.data.OverpassTrafficSignals.kindOf(mapOf("highway" to "traffic_signals")))
    }

    @Test fun aTurnAtALightSaysAtTheLightNearTheTurnWhateverComesFirst() {
        val near = app.vela.core.nav.NavEngine.CueLine.NEAR
        val far = app.vela.core.nav.NavEngine.CueLine.FAR
        val turn = app.vela.core.model.Maneuver(ManeuverType.TURN_LEFT, "Turn left onto Main Street", LatLng(0.0, 0.0), 0.0, 0.0,
            lightsBeforeM = listOf(150.0), lightAtTurn = true)
        val lead = { dtn: Double, line: app.vela.core.nav.NavEngine.CueLine -> app.vela.core.nav.NavEngine.lightLead(turn, dtn, turn.instruction, line) }
        assertEquals("At the light, turn left onto Main Street", lead(300.0, near))
        assertEquals("At the light, turn left onto Main Street", lead(120.0, near))
        // Far out, the one light before it is gone past first, as Google says it.
        assertEquals("Go past this light. Then, at the next one, turn left onto Main Street", lead(400.0, far))
        assertEquals("At the light, turn left onto Main Street", lead(30.0, app.vela.core.nav.NavEngine.CueLine.NOW))
        assertEquals("At the light, turn left onto Main Street", lead(200.0, app.vela.core.nav.NavEngine.CueLine.THEN))
    }

    /** A road OpenStreetMap numbers twice and names not at all is said by its first number, the
     *  one on its shield. Sacramento fixture: US 50 and I 80 Business share the freeway. */
    @Test fun anUnnamedRoadWithTwoNumbersIsSaidByTheFirst() {
        val poly = (0..40).map { cornerPt(it * 10.0, 0.0) }
        fun step(type: String, mod: String?, at: LatLng, dist: Double, name: String, ref: String? = null) =
            """{"maneuver":{"type":"$type",${mod?.let { "\"modifier\":\"$it\"," } ?: ""}"location":[${at.lng},${at.lat}]},"name":"$name",""" +
                (ref?.let { """"ref":"$it",""" } ?: "") + """"distance":$dist,"duration":${dist / 10},"intersections":[{}]}"""
        val json = """{"distance":400.0,"duration":40.0,"geometry":"${app.vela.core.data.google.PolylineCodec.encode(poly, 6).replace("\\", "\\\\")}","legs":[{"steps":[
            ${step("depart", null, poly[0], 200.0, "Capitol Mall")},
            ${step("merge", "slight right", poly[20], 200.0, "", "US 50;I 80 Business")},
            ${step("arrive", null, poly.last(), 0.0, "")}]}]}"""
        val ms = RouteGeometry.parseOsrmRoute(kotlinx.serialization.json.Json.parseToJsonElement(json).jsonObject)!!.maneuvers
        val merge = ms.single { it.type == ManeuverType.MERGE }
        assertEquals("Merge onto US 50", merge.instruction)
        assertEquals("US 50", merge.ref)
    }

    /** An Interstate OpenStreetMap names for a person is said by its number, as Google's steps
     *  say it. Davis fixture: the ramp onto I 80, named Dwight D. Eisenhower Highway. */
    @Test fun aMergeOntoANamedInterstateSaysItsNumber() {
        val poly = (0..40).map { cornerPt(it * 10.0, 0.0) }
        fun step(type: String, mod: String?, at: LatLng, dist: Double, name: String, ref: String? = null) =
            """{"maneuver":{"type":"$type",${mod?.let { "\"modifier\":\"$it\"," } ?: ""}"location":[${at.lng},${at.lat}]},"name":"$name",""" +
                (ref?.let { """"ref":"$it",""" } ?: "") + """"distance":$dist,"duration":${dist / 10},"intersections":[{}]}"""
        val json = """{"distance":400.0,"duration":40.0,"geometry":"${app.vela.core.data.google.PolylineCodec.encode(poly, 6).replace("\\", "\\\\")}","legs":[{"steps":[
            ${step("depart", null, poly[0], 200.0, "Richards Boulevard")},
            ${step("merge", "slight left", poly[20], 200.0, "Dwight D. Eisenhower Highway", "I 80")},
            ${step("arrive", null, poly.last(), 0.0, "")}]}]}"""
        val ms = RouteGeometry.parseOsrmRoute(kotlinx.serialization.json.Json.parseToJsonElement(json).jsonObject)!!.maneuvers
        val merge = ms.single { it.type == ManeuverType.MERGE }
        assertEquals("Merge onto I 80", merge.instruction)
        assertEquals("I 80", merge.road)
        assertEquals("I 80", merge.ref)
    }

    /** North 600 m, a U-turn, back south along the same road 400 m, then right: the light at 300 m
     *  north is on both passes, and the turn's own pass has it 100 m before the turn. */
    @Test fun anOutAndBackRouteKeepsItsLightOnTheWayBack() {
        val poly = (0..60).map { cornerPt(0.0, it * 10.0) } + (1..40).map { cornerPt(0.0, 600.0 - it * 10.0) } + (1..20).map { cornerPt(-it * 10.0, 200.0) }
        val mans = listOf(
            app.vela.core.model.Maneuver(ManeuverType.DEPART, "Head north", poly[0], 600.0, 0.0),
            app.vela.core.model.Maneuver(ManeuverType.UTURN, "Make a U-turn", poly[60], 400.0, 0.0),
            app.vela.core.model.Maneuver(ManeuverType.TURN_RIGHT, "Turn right onto Oak Street", poly[100], 200.0, 0.0),
            app.vela.core.model.Maneuver(ManeuverType.ARRIVE, "Arrive", poly.last(), 0.0, 0.0),
        )
        val route = Route(poly, listOf(RouteLeg(1200.0, 0.0, null, mans)), 1200.0, 0.0, null)
        val turn = RouteGeometry.enrichWithLights(route, listOf(cornerPt(0.0, 300.0))).legs[0].maneuvers[2]
        assertEquals(1, turn.lightsBeforeM.size)
        assertEquals(100.0, turn.lightsBeforeM.single(), 1.0)
    }

    /** East 300 m to a left turn, then north 200 m, a point every 10 m. */
    private fun cornerRoute(): Route {
        val lat = 38.5449
        val k = 111_320.0 * Math.cos(Math.toRadians(lat))
        fun pt(e: Double, n: Double) = LatLng(lat + n / 111_320.0, -121.7405 + e / k)
        val poly = (0..30).map { pt(it * 10.0, 0.0) } + (1..20).map { pt(300.0, it * 10.0) }
        val mans = listOf(
            app.vela.core.model.Maneuver(ManeuverType.DEPART, "Head east", poly[0], 300.0, 0.0),
            app.vela.core.model.Maneuver(ManeuverType.TURN_LEFT, "Turn left onto Main Street", poly[30], 200.0, 0.0),
            app.vela.core.model.Maneuver(ManeuverType.ARRIVE, "Arrive", poly.last(), 0.0, 0.0),
        )
        return Route(poly, listOf(RouteLeg(500.0, 0.0, null, mans)), 500.0, 0.0, null)
    }

    private fun cornerPt(e: Double, n: Double): LatLng {
        val lat = 38.5449
        return LatLng(lat + n / 111_320.0, -121.7405 + e / (111_320.0 * Math.cos(Math.toRadians(lat))))
    }

    private fun stop(e: Double, n: Double, road: Int?) = TrafficControl(cornerPt(e, n), TrafficControl.Kind.STOP, road)

    private fun turnWith(vararg stops: TrafficControl) = RouteGeometry.enrichWithLights(cornerRoute(), emptyList(), stops.toList()).legs[0].maneuvers[1]

    @Test fun aStopSignOnTheApproachMarksTheTurn() {
        val t = turnWith(stop(292.0, -3.0, 90))
        assertTrue(t.stopAtTurn)
        assertTrue(t.stopsBeforeM.isEmpty())
        assertTrue("an all-way stop on the junction's own node", turnWith(stop(300.0, 0.0, null)).stopAtTurn)
    }

    @Test fun theSignHoldingTheStreetTurnedOntoIsNotTheCars() {
        // On the street turned onto, a few meters up it, its road running north-south.
        assertTrue(!turnWith(stop(303.0, 4.0, 0)).stopAtTurn)
        assertTrue(!turnWith(stop(303.0, 9.0, 0)).stopAtTurn)
        // The junction's node holding the street the car turns onto (its most minor road).
        assertTrue(!turnWith(stop(300.0, 0.0, 0)).stopAtTurn)
    }

    @Test fun aSignWithNoKnownRoadOnTheCornersNodeMarksTheTurn() {
        // On the junction's own node (an all-way stop, or two equal streets).
        assertTrue(turnWith(stop(300.0, 0.0, null)).stopAtTurn)
        // The route's corner a couple of meters off that node: the sign lands just past the corner.
        assertTrue(turnWith(stop(300.1, 1.7, null)).stopAtTurn)
        assertTrue(turnWith(stop(300.0, 4.5, null)).stopAtTurn)
        // Farther up the street turned onto it is that street's.
        assertTrue(!turnWith(stop(300.0, 8.0, null)).stopAtTurn)
    }

    @Test fun aStopSignOnTheCornerMarksATurnPlacedBetweenTwoVertices() {
        // A line with no vertex on the corner: they are 5 m before it and 9 m past, and the
        // sign stands 2 m past the corner on the junction's node, 7 m past the nearest vertex.
        val poly = (0..29).map { cornerPt(it * 10.0, 0.0) } + cornerPt(295.0, 0.0) + (0..20).map { cornerPt(309.0 + it * 6.0, it * 8.0) }
        val mans = listOf(
            app.vela.core.model.Maneuver(ManeuverType.DEPART, "Head east", poly[0], 300.0, 0.0),
            app.vela.core.model.Maneuver(ManeuverType.TURN_LEFT, "Turn left onto Main Street", cornerPt(300.0, 0.0), 209.0, 0.0),
            app.vela.core.model.Maneuver(ManeuverType.ARRIVE, "Arrive", poly.last(), 0.0, 0.0),
        )
        val route = Route(poly, listOf(RouteLeg(509.0, 0.0, null, mans)), 509.0, 0.0, null)
        fun at(e: Double) = RouteGeometry.enrichWithLights(route, emptyList(), listOf(stop(e, 0.0, 90))).legs[0].maneuvers[1].stopAtTurn
        assertTrue(at(302.0))
        assertTrue(at(293.0))
        // Farther past the corner it is the next street's.
        assertTrue(!at(307.0))
    }

    @Test fun aTurnIntoAParkingLotAndTheTurnsAfterItTakeNoStopSign() {
        // Left at 300 m into a lot, then a right between the aisles 60 m on.
        val base = cornerRoute()
        val ms = base.legs[0].maneuvers
        val into = ms[1].copy(instruction = "Turn left into the parking lot", instructionNoRoad = "Turn left into the parking lot", distanceMeters = 60.0)
        val aisle = app.vela.core.model.Maneuver(ManeuverType.TURN_RIGHT, "Turn right", base.polyline[36], 140.0, 0.0)
        val r = base.copy(legs = listOf(base.legs[0].copy(maneuvers = listOf(ms[0], into, aisle, ms[2]))))
        // A sign on the approach right at the entrance, one on the lot's own aisle by it, and one at the aisle turn.
        val lit = RouteGeometry.enrichWithLights(r, emptyList(), listOf(stop(292.0, -3.0, 90), stop(302.0, 8.0, null), stop(300.0, 58.0, 0)))
        val (lot, turn) = lit.legs[0].maneuvers[1] to lit.legs[0].maneuvers[2]
        assertTrue("$lot", !lot.stopAtTurn && lot.stopsBeforeM.isEmpty())
        assertTrue("$turn", !turn.stopAtTurn && turn.stopsBeforeM.isEmpty())
        // The same corner as a plain turn onto a street keeps its sign.
        assertTrue(RouteGeometry.enrichWithLights(cornerRoute(), emptyList(), listOf(stop(292.0, -3.0, 90))).legs[0].maneuvers[1].stopAtTurn)
    }

    @Test fun stopSignsBeforeTheTurnAreCountedAndTheCrossStreetsAreNot() {
        // A four-way stop 150 m back: the car's sign and the one facing the other way, one junction.
        val t = turnWith(stop(142.0, -3.0, 90), stop(158.0, 3.0, 90))
        assertEquals(1, t.stopsBeforeM.size)
        assertTrue("${t.stopsBeforeM}", t.stopsBeforeM.single() in 140.0..160.0)
        assertTrue(!t.stopAtTurn)
        // A two-way stop that holds the cross street: its signs sit up the side street.
        assertTrue(turnWith(stop(150.0, 12.0, 0), stop(150.0, -12.0, 0)).stopsBeforeM.isEmpty())
        // A sign with no known road counts only on the line.
        assertTrue(turnWith(stop(150.0, 15.0, null)).stopsBeforeM.isEmpty())
    }

    @Test fun aCornersLightOrStopSignIsNotTheNextTurnsJustPastIt() {
        // Left at 300 m, then right into a lot 20 m up the new street.
        val base = cornerRoute()
        val ms = base.legs[0].maneuvers
        val lot = app.vela.core.model.Maneuver(ManeuverType.TURN_RIGHT, "Turn right into the parking lot", base.polyline[32], 180.0, 0.0)
        val r = base.copy(legs = listOf(base.legs[0].copy(maneuvers = listOf(ms[0], ms[1].copy(distanceMeters = 20.0), lot, ms[2]))))
        val stopAtCorner = stop(300.0, 0.0, null)
        val lit = RouteGeometry.enrichWithLights(r, listOf(cornerPt(300.0, 0.0)), listOf(stopAtCorner, stop(297.0, 12.0, 0)))
        val (corner, lotTurn) = lit.legs[0].maneuvers[1] to lit.legs[0].maneuvers[2]
        assertTrue(corner.lightAtTurn && corner.stopAtTurn)
        assertTrue("$lotTurn", !lotTurn.lightAtTurn && !lotTurn.stopAtTurn && lotTurn.stopsBeforeM.isEmpty() && lotTurn.lightsBeforeM.isEmpty())
    }

    @Test fun lightsAtOneJunctionClusterToASingleIntersection() {
        // OSM maps one traffic_signals node per approach/carriageway at a junction (~20 m apart); they must
        // count as ONE intersection, not "pass 2 lights" (audit 2026-07-06).
        val a = LatLng(38.5, -121.7 + 0.001)
        val b = LatLng(38.5, -121.7 + 0.00125) // ~22 m from a, same physical junction
        val turn = RouteGeometry.enrichWithLights(straightRoute(), listOf(a, b)).legs[0].maneuvers.last()
        assertEquals("clustered to one light", 1, turn.lightsBeforeM.size)
    }

    @Test fun theCueNamesOneLightStillAheadAndNeverCountsTwo() {
        val turn = app.vela.core.model.Maneuver(ManeuverType.TURN_LEFT, "Turn left onto Main Street", LatLng(0.0, 0.0), 0.0, 0.0, lightsBeforeM = listOf(300.0, 90.0))
        val lead = { dtn: Double -> app.vela.core.nav.NavEngine.lightLead(turn, dtn, turn.instruction) }
        assertEquals("two to go past: nothing about lights", "Turn left onto Main Street", lead(400.0))
        assertEquals("the first is behind the car", "Go past this light, then turn left onto Main Street", lead(250.0))
        assertEquals("15 m short of a light is at it, not before it", "Turn left onto Main Street", lead(105.0))
        assertEquals("both behind", "Turn left onto Main Street", lead(60.0))
        val busy = turn.copy(lightsBeforeM = listOf(350.0, 250.0, 150.0))
        assertEquals("Turn left onto Main Street", app.vela.core.nav.NavEngine.lightLead(busy, 400.0, busy.instruction))
        assertEquals("Turn left onto Main Street", app.vela.core.nav.NavEngine.lightLead(busy, 300.0, busy.instruction))
        assertEquals("Go past this light, then turn left onto Main Street", app.vela.core.nav.NavEngine.lightLead(busy, 200.0, busy.instruction))
        // One light, but 300 m before the turn: side streets in between, so it says nothing.
        val far = turn.copy(lightsBeforeM = listOf(300.0))
        assertEquals("Turn left onto Main Street", app.vela.core.nav.NavEngine.lightLead(far, 400.0, far.instruction))
        // Further out than lights are marked: nothing, whatever the marks say.
        val atTurn = turn.copy(lightsBeforeM = emptyList(), lightAtTurn = true)
        assertEquals("Turn left onto Main Street", app.vela.core.nav.NavEngine.lightLead(atTurn, 900.0, atTurn.instruction))
    }

    @Test fun sharpTurnsGetLightsAndRampsDoNot() {
        val r = straightRoute()
        val onApproach = LatLng(38.5, -121.7 + 0.001)
        fun withType(t: ManeuverType) = r.copy(legs = listOf(r.legs[0].copy(maneuvers = listOf(r.legs[0].maneuvers[0], r.legs[0].maneuvers[1].copy(type = t)))))
        assertEquals(1, RouteGeometry.enrichWithLights(withType(ManeuverType.SHARP_RIGHT), listOf(onApproach)).legs[0].maneuvers.last().lightsBeforeM.size)
        assertTrue(RouteGeometry.enrichWithLights(withType(ManeuverType.RAMP_RIGHT), listOf(onApproach)).legs[0].maneuvers.last().lightsBeforeM.isEmpty())
    }

    @Test fun pureRenameContinueIsFoldedIntoThePreviousStep() {
        // A "Olive Dr becomes Richards Blvd" rename (CONTINUE, no genuine fork) must NOT be its own
        // banner card — Google shows nothing there, just the next real turn (user 2026-07-06). It folds
        // into the preceding step, summing distance so the polyline still tiles.
        val out = RouteGeometry.foldRenames(listOf(
            man(ManeuverType.DEPART, 200.0),
            man(ManeuverType.CONTINUE, 500.0), // pure rename — folds away
            man(ManeuverType.TURN_LEFT, 80.0),
            man(ManeuverType.ARRIVE, 0.0),
        ))
        assertEquals(3, out.size) // CONTINUE gone
        assertEquals(ManeuverType.DEPART, out[0].type)
        assertEquals(700.0, out[0].distanceMeters, 1e-9) // 200 + 500 — still tiles to the turn
        assertEquals(ManeuverType.TURN_LEFT, out[1].type)
        assertEquals(ManeuverType.ARRIVE, out[2].type)
    }

    @Test fun exitRampKeepsItsForkAndFoldsTheMerge() {
        val out = RouteGeometry.consolidateExits(listOf(
            man(ManeuverType.RAMP_RIGHT, 120.0), // exit ramp, 120 m to the fork
            man(ManeuverType.FORK_RIGHT, 30.0),  // keep right, 30 m to the merge
            man(ManeuverType.MERGE, 200.0),      // merge, 200 m to the next turn
            man(ManeuverType.TURN_LEFT, 50.0),   // a genuine later turn
        ))
        assertEquals(listOf(ManeuverType.RAMP_RIGHT, ManeuverType.FORK_RIGHT, ManeuverType.TURN_LEFT), out.map { it.type })
        assertEquals(120.0, out[0].distanceMeters, 1e-9)
        assertEquals(230.0, out[1].distanceMeters, 1e-9) // 30+200, the merge folded into the fork
        // A merge right after the ramp still folds into the ramp.
        val merged = RouteGeometry.consolidateExits(listOf(
            man(ManeuverType.RAMP_RIGHT, 120.0), man(ManeuverType.MERGE, 200.0), man(ManeuverType.TURN_LEFT, 50.0),
        ))
        assertEquals(listOf(ManeuverType.RAMP_RIGHT, ManeuverType.TURN_LEFT), merged.map { it.type })
        assertEquals(320.0, merged[0].distanceMeters, 1e-9)
    }

    /** A shared onramp's sign lists BOTH directions of the target highway; the fork after it is the
     *  branch actually taken. The ramp's line keeps only the taken direction (voice + shield chips
     *  both read the instruction), and the fork stays a step with its own lanes and road. */
    @Test fun foldedExitKeepsOnlyTheTakenDirection() {
        val lanes = listOf(app.vela.core.model.Lane(listOf("left"), true))
        val ramp = app.vela.core.model.Maneuver(
            ManeuverType.RAMP_RIGHT, "Take the ramp on the right toward CA-99 West, CA-99 East",
            LatLng(0.0, 0.0), 120.0, 0.0,
        )
        val fork = app.vela.core.model.Maneuver(
            ManeuverType.FORK_LEFT, "Keep left toward CA-99 West",
            LatLng(0.0, 0.0), 30.0, 0.0, ref = "CA 99", lanes = lanes,
        )
        val out = RouteGeometry.consolidateExits(listOf(ramp, fork, man(ManeuverType.ARRIVE, 0.0)))
        assertEquals(3, out.size)
        assertEquals("Take the ramp on the right toward CA-99 West", out[0].instruction)
        assertEquals(ManeuverType.FORK_LEFT, out[1].type)
        assertEquals(lanes, out[1].lanes)
        assertEquals("CA 99", out[1].ref)
    }

    @Test fun aBareExitTakesTheRoadItLeadsTo() {
        val bare = RouteGeometry.osrmPhrase("off ramp", "slight right", null, null, null, null)
        val ramp = app.vela.core.model.Maneuver(ManeuverType.RAMP_RIGHT, bare, LatLng(0.0, 0.0), 400.0, 0.0, instructionNoRoad = bare)
        val fork = app.vela.core.model.Maneuver(ManeuverType.FORK_LEFT, "Keep slight left toward CA 99", LatLng(0.0, 0.0), 2000.0, 0.0, road = "Golden State Highway", ref = "CA 99")
        val out = RouteGeometry.consolidateExits(listOf(ramp, fork, man(ManeuverType.ARRIVE, 0.0)))
        assertEquals("Take the ramp toward CA 99", out[0].instruction)
        assertEquals("Take the ramp toward CA 99", out[0].instructionNoRoad)
        // A signed exit keeps its own words.
        val signed = ramp.copy(instruction = "Take exit 12 toward Downtown", instructionNoRoad = null)
        assertEquals("Take exit 12 toward Downtown", RouteGeometry.consolidateExits(listOf(signed, fork, man(ManeuverType.ARRIVE, 0.0)))[0].instruction)
    }

    @Test fun aBareTurnJustPastARampStartIsAKeep() {
        val ramp = app.vela.core.model.Maneuver(ManeuverType.RAMP_RIGHT, "Take the ramp on the right toward CA 99 North", LatLng(0.0, 0.0), 80.0, 0.0, ref = "CA 99")
        val turn = man(ManeuverType.TURN_RIGHT, 2000.0)
        val out = RouteGeometry.consolidateExits(listOf(ramp, turn, man(ManeuverType.ARRIVE, 0.0)))
        assertEquals(ManeuverType.FORK_RIGHT, out[1].type)
        assertEquals("Keep right", out[1].instruction)
        // A named turn, or one past a long ramp, stays a turn.
        val named = turn.copy(road = "Oak Street")
        assertEquals(ManeuverType.TURN_RIGHT, RouteGeometry.consolidateExits(listOf(ramp, named, man(ManeuverType.ARRIVE, 0.0)))[1].type)
        val long = ramp.copy(distanceMeters = 600.0)
        assertEquals(ManeuverType.TURN_RIGHT, RouteGeometry.consolidateExits(listOf(long, turn, man(ManeuverType.ARRIVE, 0.0)))[1].type)
    }

    @Test fun disambiguateDestIsConservative() {
        // No branch / no direction in the branch / single-part ramp text → untouched.
        assertEquals("Take the ramp toward CA-99 West, CA-99 East",
            RouteGeometry.disambiguateDest("Take the ramp toward CA-99 West, CA-99 East", null))
        assertEquals("Take the ramp toward CA-99 West, CA-99 East",
            RouteGeometry.disambiguateDest("Take the ramp toward CA-99 West, CA-99 East", "Keep left"))
        assertEquals("Take the ramp toward Downtown",
            RouteGeometry.disambiguateDest("Take the ramp toward Downtown", "Keep left toward CA-99 West"))
        // The fork's own sign is the ramp's from here: a town listed beside both directions could
        // belong to either.
        assertEquals("Take the exit toward I-80 East",
            RouteGeometry.disambiguateDest("Take the exit toward I-80 E, I-80 W, Downtown", "Keep right toward I-80 East"))
    }

    /** Exit 4A's sign names both directions of I 5 and a town for each. The fork past it picks one:
     *  the exit keeps its number and says that direction with its own town. */
    @Test fun aTwoWayExitTakesTheForksDirectionAndTown() {
        val sign = "Take exit 4A toward I 5 North, I 5 South: Redding, Los Angeles"
        assertEquals("Take exit 4A toward I 5 South: Los Angeles",
            RouteGeometry.disambiguateDest(sign, "Keep left toward I 5 South: Los Angeles"))
        assertEquals("Take exit 4A toward I 5 North: Redding",
            RouteGeometry.disambiguateDest(sign, "Keep right toward I 5 North: Redding"))
        // A merge that names the direction but has no sign of its own: the towns cannot be told apart.
        assertEquals("Take exit 4A toward I 5 South", RouteGeometry.disambiguateDest(sign, "Merge onto I 5 South"))
        // A branch that names both, or neither, leaves the sign alone.
        assertEquals(sign, RouteGeometry.disambiguateDest(sign, "Keep left toward I 5 North, I 5 South"))
        assertEquals(sign, RouteGeometry.disambiguateDest(sign, "Keep left toward Redding"))
        // Through consolidateExits, the ramp and its nameless form both.
        val ramp = app.vela.core.model.Maneuver(ManeuverType.RAMP_RIGHT, sign, LatLng(0.0, 0.0), 120.0, 0.0, instructionNoRoad = sign)
        val fork = app.vela.core.model.Maneuver(ManeuverType.FORK_LEFT, "Keep left toward I 5 South: Los Angeles", LatLng(0.0, 0.0), 300.0, 0.0, ref = "I 5")
        val out = RouteGeometry.consolidateExits(listOf(ramp, fork, man(ManeuverType.ARRIVE, 0.0)))
        assertEquals("Take exit 4A toward I 5 South: Los Angeles", out[0].instruction)
        assertEquals("Take exit 4A toward I 5 South: Los Angeles", out[0].instructionNoRoad)
    }

    @Test fun isolatedRampAndFarForkAreNotFolded() {
        // ramp then a normal turn → untouched
        assertEquals(2, RouteGeometry.consolidateExits(listOf(
            man(ManeuverType.RAMP_RIGHT, 100.0), man(ManeuverType.TURN_LEFT, 50.0),
        )).size)
        // ramp then a fork 900 m later (> EXIT_COMPLEX_GAP_M) → a real separate decision, NOT folded
        assertEquals(3, RouteGeometry.consolidateExits(listOf(
            man(ManeuverType.RAMP_RIGHT, 900.0), man(ManeuverType.FORK_RIGHT, 40.0), man(ManeuverType.ARRIVE, 0.0),
        )).size)
        // a bare fork with no preceding ramp (a real highway split) → NOT folded
        assertEquals(2, RouteGeometry.consolidateExits(listOf(
            man(ManeuverType.FORK_LEFT, 100.0), man(ManeuverType.TURN_RIGHT, 50.0),
        )).size)
    }

    @Test fun `a uturn modifier on a continue or turn step reads as a U-turn`() {
        assertEquals("Make a U-turn onto West Covell Boulevard",
            app.vela.core.data.RouteGeometry.osrmPhrase("continue", "uturn", "West Covell Boulevard", null, null, null))
        assertEquals("Make a U-turn onto Main Street",
            app.vela.core.data.RouteGeometry.osrmPhrase("turn", "uturn", "Main Street", null, null, null))
        assertEquals("Bear left onto Main Street",
            app.vela.core.data.RouteGeometry.osrmPhrase("continue", "left", "Main Street", null, null, null))
    }

    @Test fun anExitSignedTwiceOnTheLaneAndTheRampIsOneExit() {
        fun ramp(text: String, d: Double, t: ManeuverType = ManeuverType.RAMP_RIGHT) =
            app.vela.core.model.Maneuver(t, text, LatLng(0.0, 0.0), d, d / 25.0)
        val sign = "Take exit 173 toward SR 613: Van Dorn Street, Franconia"
        val out = RouteGeometry.consolidateExits(listOf(
            man(ManeuverType.DEPART, 2000.0), ramp(sign, 419.0), ramp(sign, 383.0), man(ManeuverType.TURN_RIGHT, 100.0),
        ))
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.RAMP_RIGHT, ManeuverType.TURN_RIGHT), out.map { it.type })
        assertEquals("the first keeps its place and takes the second's length", 802.0, out[1].distanceMeters, 1e-9)
        assertEquals(802.0 / 25.0, out[1].durationSeconds, 1e-9)
        // Two exits that say different things, a far repeat and two bare ramps stay apart.
        assertEquals(2, RouteGeometry.foldRepeatedExits(listOf(ramp(sign, 300.0), ramp("Take exit 174 toward Eisenhower Avenue", 300.0))).size)
        assertEquals(2, RouteGeometry.foldRepeatedExits(listOf(ramp(sign, 1500.0), ramp(sign, 300.0))).size)
        assertEquals(2, RouteGeometry.foldRepeatedExits(listOf(ramp("Take the exit", 300.0), ramp("Take the exit", 300.0))).size)
        assertEquals(2, RouteGeometry.foldRepeatedExits(listOf(ramp(sign, 300.0), ramp(sign, 300.0, ManeuverType.RAMP_LEFT))).size)
    }

    /** The exit lane carries no road and the ramp past it carries the one it merges onto: the one
     *  exit left after the fold still leads there, for the road pill and "Continue on". */
    @Test fun aRepeatedExitKeepsTheRoadTheSecondRampLeadsTo() {
        val sign = "Take exit 71 toward CA 113 North: Woodland"
        val lane = app.vela.core.model.Maneuver(ManeuverType.RAMP_RIGHT, sign, LatLng(0.0, 0.0), 400.0, 16.0)
        val ramp = lane.copy(distanceMeters = 600.0, durationSeconds = 24.0, road = "CA 113", ref = "CA 113")
        val one = RouteGeometry.foldRepeatedExits(listOf(lane, ramp)).single()
        assertEquals("CA 113" to "CA 113", one.road to one.ref)
        assertEquals("CA 113" to "CA 113", one.roadAt(700.0))
        // A first ramp with a road of its own keeps it; the second's begins where the second did.
        val named = lane.copy(road = "Russell Boulevard")
        val two = RouteGeometry.foldRepeatedExits(listOf(named, ramp)).single()
        assertEquals("Russell Boulevard", two.roadAt(100.0).first)
        assertEquals("CA 113" to "CA 113", two.roadAt(700.0))
    }
}
