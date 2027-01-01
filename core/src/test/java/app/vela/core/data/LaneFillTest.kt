package app.vela.core.data

import app.vela.core.model.Lane
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.distanceTo
import app.vela.core.nav.NavSession
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The lanes of steps the open router was never asked about ([LaneFill]). A made-up route from a
 * Davis fixture point: north 1000 m, left 600 m, right 800 m.
 */
class LaneFillTest {
    private val lat0 = 38.5449
    private val lng0 = -121.7405
    private val mPerLng = 111_320.0 * Math.cos(Math.toRadians(lat0))
    private fun at(x: Double, y: Double) = LatLng(lat0 + y / 111_320.0, lng0 + x / mPerLng)

    private val left = at(0.0, 1000.0)
    private val right = at(-600.0, 1000.0)
    private val line = listOf(at(0.0, 0.0), at(0.0, 500.0), left, at(-300.0, 1000.0), right, at(-600.0, 1800.0))

    private fun route(vararg known: Boolean, lanesShort: Boolean = false): Route {
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head north", line.first(), 1000.0, 60.0),
            Maneuver(ManeuverType.RAMP_LEFT, "Take the ramp on the left", left, 600.0, 40.0, lanesKnown = known.getOrElse(0) { false }),
            Maneuver(ManeuverType.TURN_RIGHT, "Turn right", right, 800.0, 50.0, lanesKnown = known.getOrElse(1) { false }),
            Maneuver(ManeuverType.ARRIVE, "Arrive", line.last(), 0.0, 0.0),
        )
        return Route(line, listOf(RouteLeg(2400.0, 150.0, null, ms)), 2400.0, 150.0, null, lanesShort = lanesShort)
    }

    private fun lanesJson(spec: String) = spec.split('|').joinToString(",", "[", "]") { l ->
        """{"valid":${l.endsWith("*")},"indications":[${l.removeSuffix("*").split('+').joinToString(",") { "\"$it\"" }}]}"""
    }

    /** One leg between a pair of points: a depart, the step at [p], an arrive. */
    private fun leg(p: LatLng, type: String, mod: String, lanes: String?, meters: Double = 240.0) = """
        {"distance":$meters,"steps":[
          {"maneuver":{"type":"depart","modifier":"left","location":[${p.lng},${p.lat}]},"intersections":[{"location":[${p.lng},${p.lat}]}]},
          {"maneuver":{"type":"$type","modifier":"$mod","location":[${p.lng},${p.lat}],"bearing_before":0,"bearing_after":270},
           "intersections":[{"location":[${p.lng},${p.lat}]${if (lanes == null) "" else ",\"lanes\":" + lanesJson(lanes)}}]},
          {"maneuver":{"type":"arrive","location":[${p.lng},${p.lat}]},"intersections":[{"location":[${p.lng},${p.lat}]}]}]}"""

    private val between = """{"distance":360,"steps":[]}"""
    private fun reply(legs: List<String>, snaps: List<Double>) =
        """{"routes":[{"legs":[${legs.joinToString(",")}]}],"waypoints":[${snaps.joinToString(",") { "{\"distance\":$it}" }}]}"""

    private fun read(legs: List<String>, snaps: List<Double> = listOf(1.0, 1.0, 1.0, 1.0)) =
        LaneFill.read(Json.parseToJsonElement(reply(legs, snaps)).jsonObject, LaneFill.asks(route()))

    private fun text(ls: List<Lane>?) = ls?.joinToString("|") { it.indications.joinToString("+") + if (it.valid) "*" else "" }

    @Test fun `each step is asked about with a point before it and one after it`() {
        val asks = LaneFill.asks(route())
        assertEquals(listOf(1, 2), asks.map { it.step })
        assertEquals(120.0, asks[0].a.distanceTo(left), 2.0)
        assertEquals(120.0, asks[0].b.distanceTo(left), 2.0)
        assertEquals(0.0, asks[0].aDeg!!, 1.0)
        assertEquals(270.0, asks[0].bDeg!!, 1.0)
        assertEquals(240.0, asks[0].lengthM, 2.0)
        assertTrue(LaneFill.url(asks).contains("&bearings="))
    }

    @Test fun `a step the open router was asked about is left alone, and so is an offline route`() {
        assertEquals(listOf(2), LaneFill.asks(route(true, false)).map { it.step })
        assertTrue(LaneFill.asks(route(true, true)).isEmpty())
        assertTrue(LaneFill.asks(route().copy(offline = true)).isEmpty())
    }

    @Test fun `the lanes at the same junction to the same side are the step's`() {
        val got = read(listOf(leg(left, "on ramp", "left", "left*|left*|none|none"), between, leg(right, "turn", "right", null)))
        assertEquals("left*|left*|none|none", text(got[1]))
        assertEquals("", text(got[2])) // answered: none there
    }

    @Test fun `another side, another place, another way round or a far point answers nothing`() {
        fun first(l: String, snaps: List<Double> = listOf(1.0, 1.0, 1.0, 1.0)) = read(listOf(l, between, leg(right, "turn", "right", null)), snaps)[1]
        assertNull(first(leg(left, "turn", "right", "left|right*")))
        assertNull(first(leg(at(0.0, 950.0), "on ramp", "left", "left*|none")))
        assertNull(first(leg(left, "on ramp", "left", "left*|none", meters = 5300.0)))
        assertNull(first(leg(left, "on ramp", "left", "left*|none"), listOf(1.0, 40.0, 1.0, 1.0)))
    }

    @Test fun `the lanes go on the route, which is short of them no longer once all are answered`() {
        val base = route(lanesShort = true)
        val lanes = listOf(Lane(listOf("left"), true), Lane(listOf("none"), false))
        val some = LaneFill.put(base, LaneFill.Found(2, mapOf(1 to lanes)))
        assertEquals(lanes, some.maneuvers[1].lanes)
        assertTrue(some.lanesShort)
        val all = LaneFill.put(base, LaneFill.Found(2, mapOf(1 to lanes, 2 to emptyList())))
        assertFalse(all.lanesShort)
        assertTrue(all.maneuvers[2].lanesKnown)
        assertSame(base.polyline, all.polyline)
        assertSame(base, LaneFill.put(base, LaneFill.Found(2, emptyMap())))
        // A traffic copy made meanwhile takes them too.
        val traffic = base.copy(durationInTrafficSeconds = 200.0)
        val carried = NavSession.withLightsOf(traffic, base, all)!!
        assertEquals(lanes, carried.maneuvers[1].lanes)
        assertFalse(carried.lanesShort)
    }

    @Test fun `a refused request is asked again in halves`() {
        val asked = ArrayList<Int>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val pairs = chain.request().url.pathSegments.last().split(';').size / 2
            asked += pairs
            val ok = pairs == 1
            val body = if (!ok) """{"code":"NoSegment"}""" else if (asked.size == 2) reply(listOf(leg(left, "on ramp", "left", "left*|none")), listOf(1.0, 1.0)) else reply(emptyList(), emptyList())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(if (ok) 200 else 400).message("x")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val found = LaneFill.find(http, route())!!
        assertEquals(listOf(2, 1, 1), asked)
        assertEquals(setOf(1), found.lanes.keys)
        assertEquals("lanes: asked about 2 step(s), 1 answered, 1 with lanes", found.toString())
    }
}
