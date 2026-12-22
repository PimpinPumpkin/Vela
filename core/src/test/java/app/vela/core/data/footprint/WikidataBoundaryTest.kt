package app.vela.core.data.footprint

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The second outline source (Wikidata item, Who's On First polygon) and the country fixes of a check over the whole world. */
class WikidataBoundaryTest {
    private val at = LatLng(10.0, 20.0)

    // A name search that finds only the place node: a Point, so no polygon.
    private val nodeOnly = """[{"place_id":1,"osm_type":"node","osm_id":5,"lat":"10.0","lon":"20.0","category":"place","type":"city",
        "addresstype":"city","name":"Testville","extratags":{"wikidata":"Q123"},"namedetails":{"name":"Testville"},
        "geojson":{"type":"Point","coordinates":[20.0,10.0]}}]"""
    private val claim = """{"claims":{"P6766":[{"mainsnak":{"snaktype":"value","datavalue":{"value":"101794111","type":"string"}}}]}}"""
    private fun wof(side: Double) = """{"type":"Feature","properties":{"wof:name":"Testville"},"geometry":{"type":"Polygon","coordinates":
        [[[${20 - side},${10 - side}],[${20 + side},${10 - side}],[${20 + side},${10 + side}],[${20 - side},${10 + side}],[${20 - side},${10 - side}]]]}}"""

    @Test fun theNodeCarriesTheWikidataIdAndNothingElseDoes() {
        assertEquals("Q123", WikidataBoundary.nodeWikidata(nodeOnly, "Testville", at))
        assertNull(WikidataBoundary.nodeWikidata(nodeOnly, "Elsewhere", at))
        assertNull(WikidataBoundary.nodeWikidata(nodeOnly, "Testville", LatLng(40.0, 20.0)))
    }

    @Test fun theWhosOnFirstIdAndPolygonAreRead() {
        assertEquals("101794111", WikidataBoundary.wofId(claim))
        assertNull(WikidataBoundary.wofId("""{"claims":{}}"""))
        assertEquals("https://data.whosonfirst.org/101/794/111/101794111.geojson", WikidataBoundary.wofUrl("101794111"))
        val parts = WikidataBoundary.parseWof(wof(0.05), "Testville", "101794111")!!
        assertEquals("wof:101794111", parts[0].featureId)
        assertNull(WikidataBoundary.parseWof("""{"geometry":{"type":"Point","coordinates":[20.0,10.0]}}""", "Testville", "1"))
    }

    private fun resolve(side: Double): FootprintOutcome {
        var wd = 0
        val resolver = PlaceFootprint(FootprintSources(
            tile = { _, _, _ -> ByteArray(0) }, nominatim = { _, _ -> null }, overpass = { _, _ -> null },
            nominatimArea = { _, _, _ -> FootprintRemote.parseNominatimAreas(nodeOnly) },
            overpassArea = { _, _, _ -> null },
            wikidataCity = { n, nr -> wd++; WikidataBoundary.nodeWikidata(nodeOnly, n, nr)?.let { q -> WikidataBoundary.areas(q, n, { claim }, { wof(side) }) } },
        ))
        resolver.failedCutSeaShare = 2.0
        return runBlocking { resolver.resolve("t:$side", "Testville", "locality", at) }
    }

    @Test fun aCityWithOnlyANodeIsDrawnFromTheLinkedRecord() {
        val out = resolve(0.05)
        assertNotNull(out.reason, out.footprint)
        assertTrue(out.reason, out.footprint!!.m2 / 1e6 in 50.0..200.0)
    }

    @Test fun aLinkedRecordOfTheWrongSizeIsRefused() {
        assertNull(resolve(0.001).footprint) // a block
        assertNull(resolve(3.0).footprint)   // a province
    }

    private fun ring(s: Double, w: Double, n: Double, e: Double) = listOf(LatLng(s, w), LatLng(s, e), LatLng(n, e), LatLng(n, w), LatLng(s, w))
    private fun flat(r: List<LatLng>) = r.joinToString(",") { "${it.lat},${it.lng}" }
    private fun lands(): List<LandOutlines.Land> = LandOutlines.parse("""{"land":{
        "NO":{"n":["Norway"],"r":[[[${flat(ring(77.0, 12.0, 79.0, 24.0))}]],[[${flat(ring(60.0, 5.0, 65.0, 10.0))}]]]},
        "EH":{"n":["Western Sahara"],"r":[[[${flat(ring(22.0, -10.0, 24.0, -9.0))}]]]}}}""")

    @Test fun svalbardTakesTheNorwayRecordPartsThatTouchItsBox() {
        val osm = listOf(RemoteArea(ring(75.0, 8.0, 81.0, 30.0)))
        val out = LandOutlines.prefer(osm, "Svalbard", listOf("Svalbard"), lands())
        assertEquals(1, out.size)
        assertTrue(out[0].outer.all { it.lat > 70.0 })
    }

    @Test fun westernSaharaKeepsItsBoundaryBecauseTheLandRecordIsPartial() {
        val osm = listOf(RemoteArea(ring(20.0, -17.0, 28.0, -8.0)))
        assertSame(osm, LandOutlines.prefer(osm, "Western Sahara", listOf("Western Sahara"), lands()))
    }

    @Test fun aBracketedPartOfTheSourceNameIsNotPartOfTheName() {
        val pf = PlaceFootprint(FootprintSources.live)
        val square = RemoteArea(ring(-13.0, 96.0, -12.0, 97.5), name = "Cocos (Keeling) Islands", typeText = "territory boundary administrative", featureId = "r:1")
        val pick = pf.territoryParts(listOf(square), "Cocos Islands", LatLng(-12.15, 96.82), 1.0)
        assertNotNull(pick)
    }
}
