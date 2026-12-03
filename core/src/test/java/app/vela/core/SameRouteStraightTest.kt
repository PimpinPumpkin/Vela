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
 * A junction where the route number goes straight on under a new name is a silent rename, as
 * Google's "Stay on CA-1 N" has no step there. San Francisco fixture: CA 1 from 19th Avenue
 * through the park, where the open router says "turn straight" onto Park Presidio Bypass Drive.
 */
class SameRouteStraightTest {
    private val lat = 37.7700
    private val lng = -122.4770
    private fun north(m: Double) = LatLng(lat + m / 111_320.0, lng)

    private fun step(type: String, mod: String, at: LatLng, dist: Double, name: String, ref: String?, mode: String = "driving") =
        """{"maneuver":{"type":"$type","modifier":"$mod","location":[${at.lng},${at.lat}]},"name":"$name",""" +
            (ref?.let { """"ref":"$it",""" } ?: "") + """"mode":"$mode","distance":$dist,"duration":60.0,"intersections":[{}]}"""

    private fun route(straightRef: String?, mode: String = "driving"): Route {
        val poly = (0..3).map { north(it * 800.0) }
        val json = """{"distance":2400.0,"duration":180.0,"geometry":"${PolylineCodec.encode(poly, 6)}","legs":[{"steps":[
            ${step("depart", "left", poly[0], 800.0, "19th Avenue", "CA 1")},
            ${step("turn", "straight", poly[1], 800.0, "Park Presidio Bypass Drive", straightRef, mode)},
            ${step("turn", "right", poly[2], 800.0, "California Street", null)},
            ${step("arrive", "right", poly[3], 0.0, "California Street", null)}]}]}"""
        return RouteGeometry.parseOsrmRoute(Json.parseToJsonElement(json).jsonObject)!!
    }

    @Test fun `straight on with the same route number is a silent rename`() {
        val ms = route("CA 1").maneuvers
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.TURN_RIGHT, ManeuverType.ARRIVE), ms.map { it.type })
        assertEquals(1600.0, ms[0].distanceMeters, 0.5)
        // The pill still follows the new name.
        assertEquals("Park Presidio Bypass Drive" to "CA 1", ms[0].roadAt(1000.0))
    }

    @Test fun `one shared number in a list of refs is enough`() {
        assertEquals("new name", RouteGeometry.sameRouteReclass("turn", "straight", "US 101;CA 1", "CA-1"))
    }

    @Test fun `straight on onto another number or no number stays a step`() {
        assertEquals(ManeuverType.STRAIGHT, route("CA 35").maneuvers[1].type)
        assertEquals(ManeuverType.STRAIGHT, route(null).maneuvers[1].type)
        assertEquals("turn", RouteGeometry.sameRouteReclass("turn", "slight left", "CA 1", "CA 1"))
    }

    @Test fun `a ferry that carries the route number is still said`() {
        val ms = route("CA 1", mode = "ferry").maneuvers
        assertEquals(ManeuverType.STRAIGHT to "Take the ferry", ms[1].type to ms[1].instruction)
    }
}
