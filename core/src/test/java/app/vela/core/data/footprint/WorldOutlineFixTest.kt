package app.vela.core.data.footprint

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fixes found by the world check (every country, capital and large city replayed on recorded Nominatim replies),
 * each replayed on a recorded reply set (fixtures `world_<slug>.search.json` / `.reverse.json`, recorded with the app's own request
 * shapes). No tile source: areas are boundary areas before any sea cut.
 */
class WorldOutlineFixTest {
    private val pf = PlaceFootprint(FootprintSources.live)

    private fun res(p: String): String? =
        WorldOutlineFixTest::class.java.classLoader!!.getResourceAsStream("footprint/outline/$p")?.readBytes()?.toString(Charsets.UTF_8)

    private fun run(slug: String, name: String, category: String, at: LatLng): FootprintOutcome {
        val search = res("world_$slug.search.json")!!
        val reverse = res("world_$slug.reverse.json")
        val resolver = PlaceFootprint(FootprintSources(
            tile = { _, _, _ -> ByteArray(0) }, nominatim = { _, _ -> null }, overpass = { _, _ -> null },
            nominatimArea = { _, _, _ -> FootprintRemote.parseNominatimAreas(search) },
            overpassArea = { _, _, _ -> null },
            nominatimReverse = { _, _ -> reverse?.let { FootprintRemote.parseNominatimReverse(it) } },
        ))
        resolver.failedCutSeaShare = 2.0
        return runBlocking { resolver.resolve("w:$slug", name, category, at) }
    }

    /** OSM files these as a state or territory (admin level 3 or 4); the country search found them and the strict pick refused them. */
    @Test fun territoriesTypedAsStatesAreDrawnAsCountries() {
        for ((slug, name, at) in listOf(
            Triple("guam", "Guam", LatLng(13.47567, 144.74886)),
            Triple("puerto_rico", "Puerto Rico", LatLng(18.46633, -66.10572)),
            Triple("macau", "Macau", LatLng(22.20056, 113.54611)),
            Triple("reunion", "Réunion", LatLng(-20.88231, 55.4504)),
        )) {
            val out = run(slug, name, "Country", at)
            assertNotNull("$name: ${out.reason}", out.footprint)
        }
    }

    @Test fun aRealCountryStillBeatsASameNamedState() {
        val out = run("georgia", "Georgia", "Country", LatLng(41.69143, 44.83412))
        assertNotNull(out.reason, out.footprint)
        // the country (about 70,000 km2), not the US state
        val km2 = out.footprint!!.m2 / 1e6
        assertTrue("km2=$km2", km2 in 40_000.0..120_000.0)
    }

    /** The reverse polygon at Shanghai's point is the Huangpu district, whose only link to the name is an old name (Shanghai County):
     *  it is no longer taken (it was 20 km2); the same-name municipality from the search reply is drawn instead (before the sea cut). */
    @Test fun anOldNameDoesNotMakeADistrictTheCity() {
        val out = run("shanghai", "Shanghai", "locality", LatLng(31.22222, 121.45806))
        assertNotNull(out.reason, out.footprint)
        assertTrue(out.reason, out.footprint!!.m2 / 1e6 > 1_000.0)
    }

    /** "Kano Municipal" is one local government area of Kano: a name that only holds the city's name plus a district word. */
    @Test fun aDistrictThatOnlyContainsTheCityNameIsNotTheCity() {
        val out = run("kano", "Kano", "locality", LatLng(12.00012, 8.51672))
        assertNull(out.reason, out.footprint)
    }

    @Test fun closeNameDropsOnlyGenericAdministrativeWords() {
        assertTrue(pf.closeName("City of Cape Town", "Cape Town"))
        assertTrue(pf.closeName("Mumbai Suburban District", "Mumbai"))
        assertTrue(pf.closeName("Juba", "Juba"))
        assertTrue(pf.closeName("Regional Unit of Central Athens", "Athens"))
        assertTrue(pf.closeName("Saint John", "Saint John's"))
        assertTrue(pf.closeName("Santo Domingo", "Santo Domingo de los Colorados"))
        assertFalse(pf.closeName("Saint Pierre and Miquelon", "Miquelon"))
        assertFalse(pf.closeName("Lagos Island", "Lagos"))
        assertFalse(pf.closeName("Ibadan North East", "Ibadan"))
        assertFalse(pf.closeName("Khulna Sadar", "Khulna"))
        assertFalse(pf.closeName("Anything", ""))
    }

    @Test fun territoryPartsNeedTheExactNameAndABoundary() {
        val sq = listOf(LatLng(0.0, 0.0), LatLng(0.0, 1.0), LatLng(1.0, 1.0), LatLng(1.0, 0.0), LatLng(0.0, 0.0))
        val at = LatLng(0.5, 0.5)
        val mpu = PlaceFootprint.metersPerUnit(0.5)
        val state = RemoteArea(sq, name = "Guam", typeText = "state boundary administrative", featureId = "r1")
        val island = RemoteArea(sq, name = "Guam", typeText = "island place island", featureId = "n2")
        val other = RemoteArea(sq, name = "Guam Bay", typeText = "state boundary administrative", featureId = "r3")
        val r = pf.territoryParts(listOf(island, other, state), "Guam", at, mpu)
        assertNotNull(r)
        assertEquals(1, r!!.size)
        assertEquals("r1", r[0].featureId)
        assertNull(pf.territoryParts(listOf(island, other), "Guam", at, mpu))
    }
}
