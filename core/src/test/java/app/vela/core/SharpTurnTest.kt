package app.vela.core

import app.vela.core.data.RouteGeometry
import app.vela.core.data.google.PolylineCodec
import app.vela.core.model.LatLng
import app.vela.core.model.ManeuverType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * OSRM calls a turn sharp from 120 degrees; Vela says "sharp" from 135, as Google does. San
 * Francisco fixture: the turn onto Summit Street that OSRM words "turn sharp right" at 121
 * degrees and Google "Turn right onto Summit St".
 */
class SharpTurnTest {
    private val at = LatLng(37.7280, -122.4440)

    private fun turn(mod: String, before: Int, after: Int, type: String = "turn"): app.vela.core.model.Maneuver {
        val poly = listOf(at, LatLng(at.lat + 0.004, at.lng), LatLng(at.lat + 0.004, at.lng + 0.004))
        fun step(t: String, m: String, p: LatLng, b0: Int, b1: Int, name: String, dist: Double) =
            """{"maneuver":{"type":"$t","modifier":"$m","bearing_before":$b0,"bearing_after":$b1,"location":[${p.lng},${p.lat}]},""" +
                """"name":"$name","mode":"driving","distance":$dist,"duration":40.0,"intersections":[{}]}"""
        val json = """{"distance":800.0,"duration":80.0,"geometry":"${PolylineCodec.encode(poly, 6)}","legs":[{"steps":[
            ${step("depart", "right", poly[0], 0, 0, "Monterey Boulevard", 400.0)},
            ${step(type, mod, poly[1], before, after, "Summit Street", 400.0)},
            ${step("arrive", "right", poly[2], 90, 0, "Summit Street", 0.0)}]}]}"""
        return RouteGeometry.parseOsrmRoute(Json.parseToJsonElement(json).jsonObject)!!.maneuvers[1]
    }

    @Test fun `a sharp turn under 135 degrees is a plain turn`() {
        val m = turn("sharp right", 270, 31)
        assertEquals(ManeuverType.TURN_RIGHT, m.type)
        assertEquals("Turn right onto Summit Street", m.instruction)
        assertEquals(ManeuverType.TURN_LEFT, turn("sharp left", 90, 330).type)
    }

    @Test fun `a turn of 135 degrees or more stays sharp`() {
        assertEquals(ManeuverType.SHARP_RIGHT, turn("sharp right", 270, 45).type)
        assertEquals(ManeuverType.SHARP_LEFT, turn("sharp left", 0, 200).type)
    }

    @Test fun `roundabouts, arrivals and a step with no bearings keep their words`() {
        assertEquals("sharp right", RouteGeometry.sharpMod("arrive", "sharp right", 270.0, 30.0))
        assertEquals("sharp right", RouteGeometry.sharpMod("turn", "sharp right", null, 30.0))
        assertEquals("sharp left", RouteGeometry.sharpMod("exit roundabout", "sharp left", 0.0, 250.0))
    }
}
