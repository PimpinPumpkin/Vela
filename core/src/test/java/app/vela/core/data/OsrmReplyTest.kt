package app.vela.core.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The open router's reply read from the stream gives the route the plain parse gives. */
class OsrmReplyTest {
    /** A reply in the router's own shape: [steps] steps east from Davis, each past [passed] junctions,
     *  with lanes, road classes and a step line. */
    private fun reply(steps: Int, passed: Int, stepLine: Int = 40): String {
        val line = (0..steps * passed).map { app.vela.core.model.LatLng(38.55 + (it % 7) * 1e-5, -121.75 + it * 2e-4) }
        val drawn = Json.encodeToString(kotlinx.serialization.json.JsonPrimitive.serializer(), kotlinx.serialization.json.JsonPrimitive(app.vela.core.data.google.PolylineCodec.encode(line, 6)))
        fun ix(k: Int) = """{"out":1,"in":0,"entry":[false,true,true],"bearings":[${(k * 37) % 360},${(k * 37 + 90) % 360},270],"location":[${line[k].lng},${line[k].lat}],""" +
            """"classes":["motorway"],"lanes":[{"valid":${k % 2 == 0},"indications":["left"]},{"valid":true,"indications":["straight","right"]}]}"""
        fun step(i: Int, last: Boolean): String {
            val from = minOf(i * passed, line.size - 1)
            val type = if (i == 0) "depart" else if (last) "arrive" else "turn"
            return """{"geometry":"${"x".repeat(stepLine)}","maneuver":{"bearing_after":${(i * 40) % 360},"bearing_before":${(i * 40 + 20) % 360},"location":[${line[from].lng},${line[from].lat}],""" +
                """"modifier":"${if (i % 2 == 0) "left" else "right"}","type":"$type"},"mode":"driving","driving_side":"right","name":"Road \"${i % 9}\" \u00e9","ref":"CA ${i % 5}",""" +
                """"weight":12.5,"duration":${if (last) 0 else 60},"distance":${if (last) 0 else 900.5},"intersections":[${(0 until if (last) 1 else passed).joinToString(",") { ix(minOf(from + it, line.size - 1)) }}]}"""
        }
        return """{"code":"Ok","routes":[{"geometry":$drawn,"legs":[{"steps":[${(0..steps).joinToString(",") { step(it, it == steps) }}],"annotation":{"speed":[1,2,[3,"]"]]},""" +
            """"summary":"","weight":1,"duration":${steps * 60},"distance":${steps * 900.5}}],"weight_name":"routability","duration":${steps * 60}.0,"distance":${steps * 900.5}}],""" +
            """"waypoints":[{"distance":3.5,"name":"a","location":[1.0,2.0]},{"distance":120.0,"name":"b","location":[3.0,4.0]}]}"""
    }

    private fun first(root: JsonObject) = root["routes"]!!.jsonArray[0].jsonObject

    @Test fun `the same route as the plain parse`() {
        val text = reply(steps = 12, passed = 5)
        val plain = RouteGeometry.parseOsrmRoute(first(Json.parseToJsonElement(text).jsonObject))
        val read = RouteGeometry.parseOsrmRoute(first(OsrmReply.parse(text)))
        assertNotNull(plain)
        assertTrue(plain!!.maneuvers.size > 5 && plain.maneuvers.any { it.lanes.isNotEmpty() })
        assertEquals(plain.copy(made = ""), read!!.copy(made = ""))
    }

    @Test fun `only what nobody reads is left out`() {
        val text = reply(3, 2)
        val plain = Json.parseToJsonElement(text).jsonObject
        val read = OsrmReply.parse(text)
        assertEquals(plain["waypoints"], read["waypoints"])
        assertEquals(first(plain)["geometry"], first(read)["geometry"])
        val a = first(plain)["legs"]!!.jsonArray[0].jsonObject
        val b = first(read)["legs"]!!.jsonArray[0].jsonObject
        assertFalse("annotation" in b)
        a["steps"]!!.jsonArray.zip(b["steps"]!!.jsonArray).forEach { (x, y) -> assertEquals(x.jsonObject - "geometry", y.jsonObject.toMap()) }
    }

    @Test fun `a value that comes again is one object`() {
        val r = OsrmReply.parse("""{"a":[270,270,true,true,"motorway","motorway"]}""")["a"]!!.jsonArray
        assertSame(r[0], r[1]); assertSame(r[2], r[3]); assertSame(r[4], r[5])
    }

    @Test fun `escapes and numbers read as the plain parse reads them`() {
        val text = """ {"x" : "a\\b\"c\u00e9\n" , "n":[1.5,-3,1e3,null,false], "e":{}, "l":[] } """
        assertEquals(Json.parseToJsonElement(text).jsonObject["x"], OsrmReply.parse(text)["x"])
        assertEquals(Json.parseToJsonElement(text).jsonObject.keys, OsrmReply.parse(text).keys)
    }

    @Test fun `what is not a reply is a failed attempt`() {
        for (bad in listOf("", "[1]", "{\"a\":", "{\"a\":\"b", "<html>")) assertTrue(bad, runCatching { OsrmReply.parse(bad) }.exceptionOrNull() is IllegalArgumentException)
    }

    /** What each way holds for a reply the size of a ride across a continent; printed for SPEC 3.4. */
    @Test fun `it holds a fraction of the memory`() {
        val text = reply(steps = 900, passed = 30, stepLine = 300)
        fun held(make: () -> Any): Long {
            fun used(): Long { repeat(4) { System.gc(); Thread.sleep(40) }; return Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() } }
            val before = used()
            val kept = make()
            return (used() - before).also { check(kept.hashCode() != 1) }
        }
        val plain = held { Json.parseToJsonElement(String(text.toCharArray())) }
        val read = held { OsrmReply.parse(text) }
        println("OsrmReply: ${text.length} characters, plain ${plain / 1_000_000} MB, read ${read / 1_000_000} MB")
        assertTrue("plain $plain, read $read", read < plain * 0.6)
    }
}
