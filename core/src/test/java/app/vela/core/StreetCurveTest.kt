package app.vela.core

import app.vela.core.data.RouteGeometry
import app.vela.core.data.google.PolylineCodec
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * OSRM counts "West Covell Boulevard" and "East Covell Boulevard" as one name, and where the
 * street bends at a junction it does not call obvious it says "continue slight left". With no
 * other way on ahead that bend is the street's curve, and Google's directions have no step
 * there. Each test below pins one of the checks that keep the step said (RouteGeometry.curveSaid).
 * Davis fixture, made-up geometry.
 */
class StreetCurveTest {
    private val lat0 = 38.5449
    private val lng0 = -121.7405
    private val mPerLng = 111_320.0 * Math.cos(Math.toRadians(lat0))
    /** A point [e] meters east and [n] meters north of the origin. */
    private fun at(e: Double, n: Double) = LatLng(lat0 + n / 111_320.0, lng0 + e / mPerLng)

    /** South 400 m, then a bend of [turnDeg] at the origin (negative is left), then on 400 m. */
    private fun bend(turnDeg: Double): List<LatLng> {
        val pts = ArrayList<LatLng>()
        for (i in 0..40) pts += at(0.0, 400.0 - i * 10.0)
        val h = Math.toRadians(180.0 + turnDeg)
        for (i in 1..40) pts += at(Math.sin(h) * i * 10.0, Math.cos(h) * i * 10.0)
        return pts
    }

    /** OSRM's junction record: the road arrived on points north (0), the route leaves at [out], and
     *  each of [others] is a bearing with whether the car may enter it. */
    private fun junction(out: Double, others: List<Pair<Double, Boolean>> = emptyList(), lanes: String? = null): String {
        val bearings = listOf(0.0, out) + others.map { it.first }
        val entry = listOf(false, true) + others.map { it.second }
        return """{"bearings":[${bearings.joinToString(",") { it.toInt().toString() }}],"entry":[${entry.joinToString(",")}],"in":0,"out":1""" +
            (lanes?.let { ""","lanes":$it""" } ?: "") + "}"
    }

    private fun step(type: String, mod: String?, p: LatLng, dist: Double, name: String, ix: String = "{}", ref: String? = null) =
        """{"maneuver":{"type":"$type",${mod?.let { "\"modifier\":\"$it\"," } ?: ""}"location":[${p.lng},${p.lat}]},"name":"$name",""" +
            (ref?.let { """"ref":"$it",""" } ?: "") + """"distance":$dist,"duration":${dist / 10},"intersections":[$ix]}"""

    /** A depart on [before], the step at the bend onto [after], and the arrival. */
    private fun drive(
        turnDeg: Double, mod: String, before: String, after: String, ix: String,
        type: String = "continue", beforeRef: String? = null, afterRef: String? = null,
    ): List<Maneuver> {
        val poly = bend(turnDeg)
        val json = """{"distance":800.0,"duration":80.0,"geometry":"${PolylineCodec.encode(poly, 6).replace("\\", "\\\\")}","legs":[{"steps":[
            ${step("depart", null, poly.first(), 400.0, before, ref = beforeRef)},
            ${step(type, mod, poly[40], 400.0, after, ix, afterRef)},
            ${step("arrive", null, poly.last(), 0.0, after)}]}]}"""
        return RouteGeometry.parseOsrmRoute(Json.parseToJsonElement(json).jsonObject)!!.maneuvers
    }

    private val west = "West Covell Boulevard"
    private val east = "East Covell Boulevard"
    /** A side street leaving 90 degrees right of straight on (west, coming south). */
    private val sideStreet = listOf(270.0 to true)

    private fun assertQuiet(ms: List<Maneuver>, renamedTo: String) {
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.ARRIVE), ms.map { it.type })
        assertEquals(800.0, ms[0].distanceMeters, 0.01)
        // The road pill still follows the new name.
        assertEquals(renamedTo, ms[0].renames.single().road)
        assertEquals(renamedTo, ms[0].roadAt(600.0).first)
    }

    private fun assertSaid(ms: List<Maneuver>, type: ManeuverType, instruction: String) {
        assertEquals(listOf(ManeuverType.DEPART, type, ManeuverType.ARRIVE), ms.map { it.type })
        assertEquals(instruction, ms[1].instruction)
    }

    @Test fun `a street that only changes its compass word round a gentle bend says nothing`() {
        assertQuiet(drive(-34.0, "slight left", west, east, junction(146.0, sideStreet)), east)
        assertQuiet(drive(30.0, "slight right", west, east, junction(210.0, listOf(90.0 to true))), east)
        // A bend with no other road at the junction at all.
        assertQuiet(drive(-34.0, "slight left", west, east, junction(146.0)), east)
    }

    @Test fun `a compass word at the end or abbreviated is the same street`() {
        assertQuiet(drive(-34.0, "slight left", "Covell Boulevard West", "Covell Boulevard East", junction(146.0, sideStreet)), "Covell Boulevard East")
        assertQuiet(drive(-34.0, "slight left", "W Covell Blvd", "E. Covell Blvd", junction(146.0, sideStreet)), "E. Covell Blvd")
        assertEquals("covell blvd", RouteGeometry.streetCore("West Covell Boulevard"))
        assertEquals(RouteGeometry.streetCore("Covell Boulevard East"), RouteGeometry.streetCore("W Covell Blvd"))
    }

    @Test fun `a route number both carry is the same road`() {
        assertQuiet(drive(-34.0, "slight left", "Orchard Road", "Mill Street", junction(146.0, sideStreet), beforeRef = "CA 99", afterRef = "CA 99;CA 113"), "Mill Street")
        assertTrue(RouteGeometry.sameStreet(null, "CA-99", null, "CA 99"))
    }

    @Test fun `another street is said`() {
        assertSaid(drive(-34.0, "slight left", west, "Anderson Road", junction(146.0, sideStreet)), ManeuverType.SLIGHT_LEFT, "Bear slight left onto Anderson Road")
        assertFalse(RouteGeometry.sameStreet("Anderson Road", null, west, null))
    }

    @Test fun `a compass word that is the name is not dropped`() {
        assertSaid(drive(-34.0, "slight left", "North Street", "South Street", junction(146.0, sideStreet)), ManeuverType.SLIGHT_LEFT, "Bear slight left onto South Street")
    }

    @Test fun `a bend of 45 degrees or more is said`() {
        // No other road at the junction: only the bend keeps the step.
        assertSaid(drive(-50.0, "slight left", west, east, junction(130.0)), ManeuverType.SLIGHT_LEFT, "Bear slight left onto $east")
    }

    @Test fun `a road going on straight ahead keeps the step`() {
        assertSaid(drive(-34.0, "slight left", west, east, junction(146.0, listOf(180.0 to true))), ManeuverType.SLIGHT_LEFT, "Bear slight left onto $east")
        // 55 degrees right of straight on is still a way on; 70 is a turn.
        assertSaid(drive(-34.0, "slight left", west, east, junction(146.0, listOf(235.0 to true))), ManeuverType.SLIGHT_LEFT, "Bear slight left onto $east")
        assertQuiet(drive(-34.0, "slight left", west, east, junction(146.0, listOf(250.0 to true))), east)
        // A gentler bend still needs the other road 55 degrees off: 50 is a way on.
        assertSaid(drive(-22.0, "slight left", west, east, junction(158.0, listOf(230.0 to true))), ManeuverType.SLIGHT_LEFT, "Bear slight left onto $east")
    }

    @Test fun `a side road that is a plain turn the other way leaves the curve quiet`() {
        // The street curves 30 to 32 degrees left; the side road leaves 57 to 60 right. Neither
        // limit sits on such a junction (Google gives no step there).
        assertQuiet(drive(-30.0, "slight left", west, east, junction(150.0, listOf(240.0 to true))), east)
        assertQuiet(drive(-32.0, "slight left", west, east, junction(148.0, listOf(240.0 to true))), east)
        assertQuiet(drive(-30.0, "slight left", west, east, junction(150.0, listOf(237.0 to true))), east)
    }

    @Test fun `a fork whose other branch bends about as far is said`() {
        // The route 40 degrees left, the other branch 65 right: under twice the route's angle.
        assertSaid(drive(-40.0, "slight left", west, east, junction(140.0, listOf(245.0 to true))), ManeuverType.SLIGHT_LEFT, "Bear slight left onto $east")
        // 85 right is more than twice as far, and the bend is the street's curve.
        assertQuiet(drive(-40.0, "slight left", west, east, junction(140.0, listOf(265.0 to true))), east)
    }

    @Test fun `a road ahead the car may not enter is no way on`() {
        assertQuiet(drive(-34.0, "slight left", west, east, junction(146.0, listOf(180.0 to false))), east)
    }

    @Test fun `a junction with no bearings keeps the step`() {
        assertSaid(drive(-34.0, "slight left", west, east, "{}"), ManeuverType.SLIGHT_LEFT, "Bear slight left onto $east")
    }

    @Test fun `a lane that goes on straight keeps the step`() {
        val lanes = """[{"indications":["slight left"],"valid":true},{"indications":["straight"],"valid":false}]"""
        assertSaid(drive(-34.0, "slight left", west, east, junction(146.0, sideStreet, lanes)), ManeuverType.SLIGHT_LEFT, "Bear slight left onto $east")
    }

    @Test fun `a continue the router calls a left stays a turn`() {
        assertSaid(drive(-40.0, "left", west, east, junction(140.0, sideStreet)), ManeuverType.TURN_LEFT, "Bear left onto $east")
    }

    @Test fun `a corner that keeps the street's own name says to stay on it`() {
        // Google: "Turn left to stay on Covell Blvd". A slight one keeps its words.
        val covell = "Covell Boulevard"
        assertSaid(drive(-90.0, "left", covell, covell, junction(90.0, sideStreet)), ManeuverType.TURN_LEFT, "Turn left to stay on $covell")
        assertEquals("Turn left", drive(-90.0, "left", covell, covell, junction(90.0, sideStreet))[1].instructionNoRoad)
    }

    @Test fun `a turn stays a turn`() {
        assertSaid(drive(-34.0, "slight left", west, east, junction(146.0, sideStreet), type = "turn"), ManeuverType.SLIGHT_LEFT, "Turn slight left onto $east")
    }

    @Test fun `the first test that fails is the reason`() {
        assertNull(RouteGeometry.curveSaid(sameStreet = true, rivalAhead = false, bendDeg = -34.0, laneFork = false))
        assertEquals("another street", RouteGeometry.curveSaid(false, false, -34.0, false))
        assertEquals("bends 50 deg", RouteGeometry.curveSaid(true, false, -50.0, false))
        assertEquals("no bend read", RouteGeometry.curveSaid(true, false, null, false))
        assertEquals("no bearings", RouteGeometry.curveSaid(true, null, -34.0, false))
        assertEquals("another way on", RouteGeometry.curveSaid(true, true, -34.0, false))
        assertEquals("a lane goes on ahead", RouteGeometry.curveSaid(true, false, -34.0, true))
    }
}
