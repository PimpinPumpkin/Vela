package app.vela.core.nav

import app.vela.core.config.TuneOverride
import app.vela.core.data.RouteGeometry
import app.vela.core.data.google.PolylineCodec
import app.vela.core.data.naming.RoadNameTiles
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A ref whose number has five or more digits is a road's ID, no signed route ([isRouteId]). */
class RouteIdTest {
    @After fun noOverride() {
        TuneOverride.reader = null
    }

    private val lat = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat))
    private fun east(m: Double) = LatLng(lat, lng0 + m / mPerDegLng)

    @Test fun `five or more digits is an ID, four and a letter is a route`() {
        assertTrue(isRouteId("CO10000"))
        assertTrue(isRouteId("KS 20000"))
        assertTrue(isRouteId("XY-123456"))
        assertFalse(isRouteId("I 80"))
        assertFalse(isRouteId("US 31W"))
        assertFalse(isRouteId("CA 1150"))
        assertFalse(isRouteId("CR E6"))
        assertFalse(isRouteId(null))
        assertEquals(ShieldType.GENERIC, parseRouteRef("CO10000").type)
        assertEquals(ShieldType.STATE, parseRouteRef("CA 113").type)
        assertEquals("CA 113", signedRefList("CO10000;CA 113"))
        assertEquals("US 50;I 80 Business", signedRefList("US 50;I 80 Business"))
        assertNull(signedRefList("CO10000"))
    }

    @Test fun `the dial turns the rule off`() {
        TuneOverride.reader = { if (it == "routeIdDigits") 0.0 else null }
        assertFalse(isRouteId("CO10000"))
        assertEquals(ShieldType.STATE, parseRouteRef("CO10000").type)
        TuneOverride.reader = { if (it == "routeIdDigits") 6.0 else null }
        assertFalse(isRouteId("CO10000"))
        assertTrue(isRouteId("CO100000"))
    }

    @Test fun `the turn card shows no shield for an ID`() {
        assertNull(TurnCard.currentShield("CO10000", rerouting = false, signs = emptyList()))
        assertEquals("CA 113", TurnCard.currentShield("CA 113", rerouting = false, signs = emptyList()))
        assertTrue(TurnCard.roadSigns("Turn right onto County Road 5", "CO10000").isEmpty())
        assertTrue(TurnCard.roadSigns("Turn right onto NY 10000").isEmpty())
        assertEquals(listOf("CA 113"), TurnCard.roadSigns("Turn right onto CA 113").map { it.label })
    }

    @Test fun `the road pill and the turn text never name an ID`() {
        assertEquals("County Road 5", roadLabel("County Road 5", "CO10000"))
        assertNull(roadLabel(null, "CO10000"))
        assertNull(roadLabel("CO10000", "CO10000"))
        assertNull(instructionRoad(null, "CO10000"))
        assertEquals("CA 113", instructionRoad(null, "CA 113"))
    }

    @Test fun `the car card falls back to no number for an ID`() {
        val m = Maneuver(ManeuverType.TURN_RIGHT, "Turn right", east(0.0), 500.0, 40.0, road = null, ref = "CO10000")
        assertTrue(TurnCard.carCueTexts(m, "").texts.none { "10000" in it })
    }

    @Test fun `an ID's stretch gets no shields along the line`() {
        val steps = listOf(
            Maneuver(ManeuverType.DEPART, "", east(0.0), 500.0, 30.0),
            Maneuver(ManeuverType.TURN_LEFT, "", east(500.0), 8_000.0, 500.0, ref = "KS 20000"),
            Maneuver(ManeuverType.ARRIVE, "", east(8_500.0), 0.0, 0.0),
        )
        val poly = (0..85).map { east(it * 100.0) }
        val r = Route(poly, listOf(RouteLeg(8_500.0, 530.0, null, steps)), 8_500.0, 530.0, null)
        assertTrue(RouteShields.points(r).isEmpty())
    }

    @Test fun `the open router's and the tiles' IDs are dropped where they come in`() {
        assertNull(RoadNameTiles.tileRef("12345", "us-state", "US:CA"))
        assertEquals("CA 99", RoadNameTiles.tileRef("99", "us-state", "US:CA"))
        val poly = (0..10).map { east(it * 100.0) }
        fun step(type: String, mod: String?, p: LatLng, dist: Double, name: String, ref: String?) =
            """{"maneuver":{"type":"$type",${mod?.let { "\"modifier\":\"$it\"," } ?: ""}"location":[${p.lng},${p.lat}]},"name":"$name",""" +
                """${ref?.let { "\"ref\":\"$it\"," } ?: ""}"distance":$dist,"duration":${dist / 10},"intersections":[]}"""
        val steps = listOf(
            step("depart", null, poly[0], 500.0, "Covell Boulevard", null),
            step("turn", "right", poly[5], 500.0, "", "CO10000"),
            step("arrive", null, poly[10], 0.0, "", "CO10000"),
        )
        val ms = RouteGeometry.parseOsrmRoute(
            Json.parseToJsonElement(
                """{"distance":1000,"duration":100,"geometry":"${PolylineCodec.encode(poly, 6).replace("\\", "\\\\")}","legs":[{"steps":[${steps.joinToString(",")}]}]}""",
            ).jsonObject,
        )!!.maneuvers
        assertEquals(ManeuverType.TURN_RIGHT, ms[1].type)
        assertNull(ms[1].ref)
        assertNull(ms[1].road)
        assertFalse(ms[1].instruction.contains("10000"))
    }
}
