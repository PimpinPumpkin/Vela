package app.vela.core

import app.vela.core.config.TuneOverride
import app.vela.core.data.RouteGeometry
import app.vela.core.data.google.PolylineCodec
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

/**
 * A turn the open router calls straight takes the side the line turns to. Streets of Davis,
 * California, laid out by angle: 300 m north, the corner, 300 m on.
 */
class StraightBendTest {
    private val start = LatLng(38.5450, -121.7450)
    private fun off(p: LatLng, deg: Double, m: Double): LatLng {
        val r = Math.toRadians(deg)
        return LatLng(p.lat + m * cos(r) / 111_320.0, p.lng + m * sin(r) / (111_320.0 * cos(Math.toRadians(p.lat))))
    }

    /** The step at the corner of a line that turns [bend] degrees there, where OSRM's own
     *  bearings turn [node]. */
    private fun at(bend: Double, node: Double = bend, type: String = "turn", ref: String? = null): Maneuver {
        val corner = off(start, 0.0, 300.0)
        val end = off(corner, bend, 300.0)
        fun step(t: String, mod: String, p: LatLng, m: Double, name: String, r: String?, before: Double, after: Double) =
            """{"maneuver":{"type":"$t","modifier":"$mod","bearing_before":$before,"bearing_after":${(after + 360) % 360},"location":[${p.lng},${p.lat}]},""" +
                """"name":"$name",${r?.let { """"ref":"$it",""" }.orEmpty()}"mode":"driving","distance":$m,"duration":30.0,"intersections":[{}]}"""
        val json = """{"distance":600.0,"duration":60.0,"geometry":"${PolylineCodec.encode(listOf(start, corner, end), 6)}","legs":[{"steps":[
            ${step("depart", "straight", start, 300.0, "F Street", ref, 0.0, 0.0)},
            ${step(type, "straight", corner, 300.0, "B Street", ref, 0.0, node)},
            ${step("arrive", "straight", end, 0.0, "B Street", ref, 0.0, 0.0)}]}]}"""
        val ms = RouteGeometry.parseOsrmRoute(Json.parseToJsonElement(json).jsonObject)!!.maneuvers
        return if (ms.size == 3) ms[1] else ms[0]
    }

    @After fun reset() { TuneOverride.reader = null }

    @Test fun `a bend of 39 degrees is a slight turn to its side`() {
        assertEquals(ManeuverType.SLIGHT_LEFT to "Turn slight left onto B Street", at(-39.0).let { it.type to it.instruction })
        assertEquals(ManeuverType.SLIGHT_RIGHT to "Turn slight right onto B Street", at(39.0).let { it.type to it.instruction })
        assertEquals(ManeuverType.SLIGHT_LEFT, at(-39.0, type = "end of road").type)
    }

    @Test fun `the line's bend is what counts, not the angle at the node`() {
        assertEquals(ManeuverType.TURN_RIGHT to "Turn right onto B Street", at(72.0, node = 22.0).let { it.type to it.instruction })
        assertEquals(ManeuverType.STRAIGHT, at(6.0, node = 21.0).type)
    }

    @Test fun `under 25 degrees it stays straight`() {
        assertEquals(ManeuverType.STRAIGHT to "Continue onto B Street", at(19.0).let { it.type to it.instruction })
        assertEquals(ManeuverType.SLIGHT_RIGHT, at(27.0).type)
    }

    @Test fun `it stays straight when the router's bearings turn the other way`() {
        assertEquals(ManeuverType.STRAIGHT, at(-28.0, node = 52.0).type)
    }

    /** Russell Boulevard into a slip lane 96 m long, then the street "straight" on. */
    @Test fun `a slip lane and the street it joins are still one turn`() {
        val a = off(start, 0.0, 300.0); val b = off(a, 55.0, 96.0); val end = off(b, 90.0, 300.0)
        fun step(t: String, mod: String, p: LatLng, m: Double, name: String, before: Double, after: Double) =
            """{"maneuver":{"type":"$t","modifier":"$mod","bearing_before":$before,"bearing_after":$after,"location":[${p.lng},${p.lat}]},""" +
                """"name":"$name","mode":"driving","distance":$m,"duration":30.0,"intersections":[{}]}"""
        val json = """{"distance":696.0,"duration":90.0,"geometry":"${PolylineCodec.encode(listOf(start, a, b, end), 6)}","legs":[{"steps":[
            ${step("depart", "straight", start, 300.0, "Russell Boulevard", 0.0, 0.0)},
            ${step("turn", "slight right", a, 96.0, "", 0.0, 55.0)},
            ${step("turn", "straight", b, 300.0, "B Street", 55.0, 90.0)},
            ${step("arrive", "straight", end, 0.0, "B Street", 90.0, 0.0)}]}]}"""
        val ms = RouteGeometry.parseOsrmRoute(Json.parseToJsonElement(json).jsonObject)!!.maneuvers
        assertEquals(listOf("Turn right onto B Street"), ms.drop(1).dropLast(1).map { it.instruction })
    }

    @Test fun `a route number that goes straight on is still a silent rename`() {
        assertEquals(ManeuverType.DEPART, at(30.0, ref = "CA 113").type)
    }

    @Test fun `the dials turn it off and move the angle`() {
        TuneOverride.reader = { if (it == "straightBend") 0.0 else null }
        assertEquals(ManeuverType.STRAIGHT, at(39.0).type)
        TuneOverride.reader = { if (it == "straightBendDeg") 45.0 else null }
        assertEquals(ManeuverType.STRAIGHT, at(39.0).type)
        assertEquals(ManeuverType.SLIGHT_RIGHT, at(50.0).type)
    }
}
