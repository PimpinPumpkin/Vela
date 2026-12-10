package app.vela.core

import app.vela.core.data.RouteGeometry
import app.vela.core.data.google.PolylineCodec
import app.vela.core.data.naming.StopLegs
import app.vela.core.model.LatLng
import app.vela.core.model.ManeuverType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A router's route through a stop comes in legs, and the arrival and departure at the stop are
 * dropped ([RouteGeometry.foldVia]). A stop at a corner has the next leg depart on the road round
 * the corner, and that road has to survive the fold.
 */
class ViaFoldTest {
    private val lat0 = 38.5449
    private val lng0 = -121.7405
    private val mPerLng = 111_320.0 * Math.cos(Math.toRadians(lat0))
    private fun at(e: Double, n: Double) = LatLng(lat0 + n / 111_320.0, lng0 + e / mPerLng)

    private fun step(type: String, mod: String?, p: LatLng, dist: Double, name: String) =
        """{"maneuver":{"type":"$type",${mod?.let { "\"modifier\":\"$it\"," } ?: ""}"location":[${p.lng},${p.lat}]},"name":"$name","distance":$dist,"duration":${dist / 10},"intersections":[]}"""

    /** West 300 m along Oak Street to a stop at its corner with Elm Street, then north up Elm 500 m. */
    private fun route() = run {
        val poly = (0..30).map { at(300.0 - it * 10.0, 0.0) } + (1..50).map { at(0.0, it * 10.0) }
        val legs = listOf(
            listOf(step("depart", null, poly.first(), 300.0, "Oak Street"), step("arrive", null, poly[30], 0.0, "Oak Street")),
            listOf(step("depart", null, poly[30], 500.0, "Elm Street"), step("arrive", null, poly.last(), 0.0, "Elm Street")),
        )
        val json = """{"distance":800,"duration":80,"geometry":"${PolylineCodec.encode(poly, 6).replace("\\", "\\\\")}","legs":[${legs.joinToString(",") { """{"steps":[${it.joinToString(",")}]}""" }}]}"""
        RouteGeometry.parseOsrmRoute(Json.parseToJsonElement(json).jsonObject)!! to poly
    }

    @Test fun `a departure at a stop on another road is a name change at the stop`() {
        val (r, _) = route()
        val ms = r.maneuvers
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.ARRIVE), ms.map { it.type })
        assertEquals(800.0, ms[0].distanceMeters, 0.01)
        assertEquals("Oak Street", ms[0].roadAt(100.0).first)
        assertEquals("Elm Street", ms[0].roadAt(400.0).first)
    }

    @Test fun `the leg after the stop departs on the road round the corner`() {
        val (r, poly) = route()
        val pin = at(2.0, -3.0)
        val legs = StopLegs.openLegs(r, StopLegs.cuts(poly.let { r.polyline }, listOf(pin))!!)!!
        assertEquals("Elm Street", legs[1].maneuvers.first().road)
        assertTrue(legs[1].maneuvers.first().instruction.contains("Elm Street"))
    }
}
