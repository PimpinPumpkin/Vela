package app.vela.core.data.footprint

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The city and country outline lookup replayed on real Nominatim replies (recorded with the app's own request
 * shape: the name search, and for a city the reverse lookup at the place point). Mumbai and Cape Town return only a place node
 * from the name search; their outline comes from the reverse polygon. A tile source with empty bodies means "no sea cut", so
 * the areas are the raw boundary areas. [sweepTable] prints the table when the full recording is present (folder
 * footprint/outline/index.json lists every place); with only the eight fixtures it skips the missing rows.
 */
class OutlineSourceReplayTest {
    private fun res(p: String): String? =
        OutlineSourceReplayTest::class.java.classLoader!!.getResourceAsStream("footprint/outline/$p")?.readBytes()?.toString(Charsets.UTF_8)

    private class Run(val out: FootprintOutcome, val searchCalls: Int, val reverseCalls: Int, val overpassCalls: Int, val km2: Long)

    private fun run(slug: String, name: String, category: String, at: LatLng): Run? {
        val search = res("$slug.search.json") ?: return null
        val reverse = res("$slug.reverse.json")
        var s = 0; var r = 0; var o = 0
        val resolver = PlaceFootprint(FootprintSources(
            tile = { _, _, _ -> ByteArray(0) }, nominatim = { _, _ -> null }, overpass = { _, _ -> null },
            nominatimArea = { _, _, _ -> s++; FootprintRemote.parseNominatimAreas(search) },
            overpassArea = { _, _, _ -> o++; null },
            nominatimReverse = { _, _ -> r++; reverse?.let { FootprintRemote.parseNominatimReverse(it) } },
        ))
        resolver.failedCutSeaShare = 2.0 // no real tiles here: the failed-cut rule would reject every coastal boundary
        val out = runBlocking { resolver.resolve("k:$slug", name, category, at) }
        return Run(out, s, r, o, ((out.footprint?.m2 ?: 0.0) / 1e6).toLong())
    }

    @Test fun mumbaiTakesTheReverseDistrictAfterOneSearch() {
        val x = run("mumbai", "Mumbai", "locality", LatLng(19.076, 72.8777))!!
        assertNotNull(x.out.reason, x.out.footprint)
        assertEquals(1, x.searchCalls); assertEquals(1, x.reverseCalls); assertEquals(0, x.overpassCalls)
        assertTrue("km2=${x.km2}", x.km2 in 300..520)
    }

    @Test fun capeTownTakesTheMunicipality() {
        val x = run("cape_town", "Cape Town", "locality", LatLng(-33.9249, 18.4241))!!
        assertNotNull(x.out.reason, x.out.footprint)
        assertEquals(1, x.reverseCalls); assertEquals(0, x.overpassCalls)
        assertTrue("km2=${x.km2}", x.km2 in 1500..3500)
    }

    /** Port Moresby has no outline: the reverse polygon is the National Capital District,
     *  whose name does not carry the place's, so nothing is drawn. */
    @Test fun portMoresbyDistrictWithAnotherNameIsNotDrawn() {
        val x = run("port_moresby", "Port Moresby", "locality", LatLng(-9.4438, 147.1803))!!
        assertNull(x.out.reason, x.out.footprint)
        assertEquals(1, x.reverseCalls)
    }

    /** The name search holds the place node and the same-named province only: no city polygon, and the reverse lookup lands in a
     *  district (Fatih), so the province is the last resort. */
    @Test fun istanbulFallsBackToItsSameNameProvince() {
        val x = run("istanbul", "Istanbul", "locality", LatLng(41.0082, 28.9784))!!
        assertNotNull(x.out.reason, x.out.footprint)
        assertEquals(1, x.searchCalls); assertEquals(1, x.reverseCalls); assertEquals(0, x.overpassCalls)
    }

    @Test fun jubaFallsBackToItsSameNameCounty() {
        val x = run("juba", "Juba", "locality", LatLng(4.8594, 31.5713))!!
        assertNotNull(x.out.reason, x.out.footprint)
        assertEquals(1, x.reverseCalls)
    }

    @Test fun aCountyAroundACityIsNotItsOutlineWhenTheNameDiffers() {
        // Lagos: the search holds "Lagos State" and Laos; the reverse polygon is a district (Shomolu): nothing is drawn.
        val x = run("lagos", "Lagos", "locality", LatLng(6.5244, 3.3792))!!
        assertNull(x.out.reason, x.out.footprint)
    }

    @Test fun iraqIsDrawnFromTheCountryRelation() {
        val x = run("iraq", "Iraq", "Country", LatLng(33.22, 43.68))!!
        assertNotNull(x.out.reason, x.out.footprint)
        assertEquals(0, x.reverseCalls)
        assertTrue("km2=${x.km2}", x.km2 in 380_000..460_000)
    }

    @Test fun aSearchThatFindsThePolygonNeverAsksTheReverse() {
        val x = run("nairobi", "Nairobi", "locality", LatLng(-1.2921, 36.8219))!!
        assertNotNull(x.out.reason, x.out.footprint)
        assertEquals(0, x.reverseCalls)
    }

    @Test fun reverseReplyIsOneObjectAndAnErrorIsNothing() {
        assertNull(FootprintRemote.parseNominatimReverse("{\"error\":\"Unable to geocode\"}"))
        val ok = FootprintRemote.parseNominatimReverse(
            "{\"osm_type\":\"relation\",\"osm_id\":1,\"name\":\"Testville\",\"addresstype\":\"county\",\"category\":\"boundary\",\"type\":\"administrative\"," +
                "\"geojson\":{\"type\":\"Polygon\",\"coordinates\":[[[0,0],[0,1],[1,1],[1,0],[0,0]]]}}")!!
        assertEquals(1, ok.size); assertEquals("Testville", ok[0].name)
    }

    @Test fun sweepTable() {
        val idx = res("index.json") ?: return
        val root = Json.parseToJsonElement(idx).jsonObject
        val sink = StringBuilder()
        FootprintRemote.log = { sink.append(it).append(" / ") }
        println("SWEEP place | kind | found | km2 | source | search | reverse | overpass | req-ms | reason")
        for ((slug, v) in root) {
            val o = v.jsonObject
            val kind = o["kind"]!!.jsonPrimitive.content
            val hint = o["hint"]!!.jsonPrimitive.content
            val cat = if (hint == "COUNTRY") "Country" else if (hint == "REGION") "Region" else "locality"
            val name = o["name"]!!.jsonPrimitive.content
            val x = run(slug, name, cat, LatLng(o["lat"]!!.jsonPrimitive.double, o["lng"]!!.jsonPrimitive.double)) ?: continue
            val ms = (o["search_ms"]?.jsonPrimitive?.content?.toLong() ?: 0L) + (if (x.reverseCalls > 0) o["reverse_ms"]?.jsonPrimitive?.content?.toLong() ?: 0L else 0L)
            println("SWEEP $name | $kind | ${if (x.out.footprint != null) "yes" else "no"} | ${x.km2} | ${x.out.footprint?.source ?: "-"} | ${x.searchCalls} | ${x.reverseCalls} | ${x.overpassCalls} | $ms | ${x.out.reason}")
            if (x.out.footprint == null) println("SWEEPLOG $name: $sink")
            sink.setLength(0)
        }
    }
}
