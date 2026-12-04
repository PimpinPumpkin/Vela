package app.vela.core

import app.vela.core.data.RouteGeometry
import app.vela.core.data.google.PolylineCodec
import app.vela.core.model.LatLng
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The end of a ramp onto the freeway it leads to is a merge, as Google says it, where the open
 * router calls it a slight turn. Sacramento fixture: the exit from I 80 toward I 5 South, whose
 * connector joins I 5 from the left.
 */
class RampJoinMergeTest {
    private val lat = 38.5816
    private val lng = -121.4944
    private fun north(m: Double) = LatLng(lat + m / 111_320.0, lng)

    private fun step(type: String, mod: String, at: LatLng, dist: Double, ref: String?, dest: String? = null, motorway: Boolean = false) =
        """{"maneuver":{"type":"$type","modifier":"$mod","location":[${at.lng},${at.lat}]},"name":"",""" +
            (ref?.let { """"ref":"$it",""" } ?: "") + (dest?.let { """"destinations":"$it",""" } ?: "") +
            """"mode":"driving","distance":$dist,"duration":60.0,"intersections":[${if (motorway) """{"classes":["motorway"]}""" else "{}"}]}"""

    private fun route(joinMod: String, sign: String?, motorway: Boolean = false): Route {
        val poly = (0..3).map { north(it * 800.0) }
        val json = """{"distance":2400.0,"duration":180.0,"geometry":"${PolylineCodec.encode(poly, 6)}","legs":[{"steps":[
            ${step("depart", "left", poly[0], 800.0, "I 80")},
            ${step("off ramp", "slight right", poly[1], 800.0, null, sign)},
            ${step("turn", joinMod, poly[2], 800.0, "I 5", motorway = motorway)},
            ${step("arrive", "right", poly[3], 0.0, null)}]}]}"""
        return RouteGeometry.parseOsrmRoute(Json.parseToJsonElement(json).jsonObject)!!
    }

    @Test fun `a slight turn off a ramp onto the signed freeway is a merge, said with the exit`() {
        assertEquals("merge", RouteGeometry.joinReclass("turn", "slight left", "off ramp", "I 5 South: Sacramento", "I 5", false))
        // The exit already said where it goes, so the merge folds into it (foldSameRoadMerges), as
        // Google's "Take the exit to merge onto I-5 S" is one line: no "Turn slight left" at the join.
        val ms = route("slight left", "I 5 South: Sacramento").maneuvers
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.RAMP_RIGHT, ManeuverType.ARRIVE), ms.map { it.type })
        assertEquals(1600.0, ms[1].distanceMeters, 0.5)
    }

    @Test fun `a numbered motorway joined straight on is a merge without a sign`() {
        assertEquals(ManeuverType.MERGE, route("straight", null, motorway = true).maneuvers[2].type)
    }

    @Test fun `a real turn off a ramp, or another number on the sign, stays a turn`() {
        assertEquals(ManeuverType.TURN_LEFT, route("left", "I 5 South").maneuvers[2].type)
        assertEquals(ManeuverType.SLIGHT_LEFT, route("slight left", "I 580 West").maneuvers[2].type)
        assertEquals("turn", RouteGeometry.joinReclass("turn", "slight left", "turn", "I 5 South", "I 5", true))
    }
}
