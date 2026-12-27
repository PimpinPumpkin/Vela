package app.vela.core.data.footprint

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The whole city path on real data: the OSM boundary of Helsinki as Nominatim returned it (156 vertices, 713 km2 with
 *  the sea part) and the 20 z11 basemap tiles the app reads for it. The outline must come out as land only. */
class HelsinkiRealTilesTest {
    private fun res(p: String): ByteArray? = HelsinkiRealTilesTest::class.java.classLoader!!.getResourceAsStream(p)?.readBytes()

    @Test fun helsinkiFromRealTilesIsLandOnly() {
        val root = Json.parseToJsonElement(res("footprint/helsinki_admin_osm.json")!!.toString(Charsets.UTF_8)).jsonObject
        val parts = root["polys"]!!.jsonArray.map { pl ->
            val rings = pl.jsonArray.map { r -> r.jsonArray.map { LatLng(it.jsonArray[1].jsonPrimitive.double, it.jsonArray[0].jsonPrimitive.double) } }
            RemoteArea(rings[0], rings.drop(1), "Helsinki", "city boundary administrative")
        }
        val plan = LandClip.plan(parts)!!
        println("helsinki real: plan z${plan.z} tiles=${plan.tiles.size}")
        val r = PlaceFootprint(FootprintSources(
            tile = { z, x, y -> res("footprint/helsinki_z11/hel_${z}_${x}_$y.pbf").also { if (it == null) println("missing tile $z/$x/$y") } },
            nominatim = { _, _ -> null }, overpass = { _, _ -> null },
            nominatimArea = { _, _, _ -> parts }, overpassArea = { _, _, _ -> null },
        ))
        val out = runBlocking { r.resolve("k", "Helsinki", null, "locality", LatLng(60.1699, 24.9384)) }
        println("helsinki real: ${out.reason}")
        assertNotNull(out.reason, out.footprint)
        assertTrue("land only, not the 713 km2 boundary: ${out.reason}", out.footprint!!.m2 < 400e6)
    }

    private fun areas(): List<RemoteArea> {
        val root = Json.parseToJsonElement(res("footprint/helsinki_admin_osm.json")!!.toString(Charsets.UTF_8)).jsonObject
        return root["polys"]!!.jsonArray.map { pl ->
            val rings = pl.jsonArray.map { r -> r.jsonArray.map { LatLng(it.jsonArray[1].jsonPrimitive.double, it.jsonArray[0].jsonPrimitive.double) } }
            RemoteArea(rings[0], rings.drop(1), "Helsinki", "city boundary administrative")
        }
    }

    private fun resolve(tile: (Int, Int, Int) -> ByteArray?): FootprintOutcome {
        val parts = areas()
        val r = PlaceFootprint(FootprintSources(
            tile = { z, x, y -> tile(z, x, y) }, nominatim = { _, _ -> null }, overpass = { _, _ -> null },
            nominatimArea = { _, _, _ -> parts }, overpassArea = { _, _, _ -> null },
        ))
        return runBlocking { r.resolve("k", "Helsinki", null, "locality", LatLng(60.1699, 24.9384)) }
    }

    /** A 200 reply that is not a tile (an error page) used to read as "no sea" and left the boundary uncut over the water. */
    @Test fun aReplyThatIsNotATileIsNeverReadAsNoSea() {
        val out = resolve { z, x, y -> if (x == 1165 && y == 595) "<html>busy</html>".toByteArray() else res("footprint/helsinki_z11/hel_${z}_${x}_$y.pbf") }
        assertTrue("no outline, not the uncut boundary: ${out.reason}", out.footprint == null)
    }

    @Test fun aBadReplyIsAskedForAgain() {
        // Tiles are fetched in parallel: a plain HashSet lost inserts and made this test flaky.
        val seen = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val out = resolve { z, x, y ->
            val k = "$z/$x/$y"
            if (seen.add(k) && x == 1165) "<html>busy</html>".toByteArray() else res("footprint/helsinki_z11/hel_${z}_${x}_$y.pbf")
        }
        assertNotNull(out.reason, out.footprint)
        assertTrue(out.reason, out.footprint!!.m2 < 400e6)
    }
}
