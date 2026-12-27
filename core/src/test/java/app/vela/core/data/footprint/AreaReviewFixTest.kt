package app.vela.core.data.footprint

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import okhttp3.ResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * One test per REVIEW-A1-1 finding (fixes in PlaceFootprint.kt / FootprintRemote).
 * Fixtures use real places only for Portugal/Delaware/Davis; the rest is synthetic.
 */
class AreaReviewFixTest {

    private val dover = LatLng(39.1582, -75.5244) // inside Delaware
    private val davis = LatLng(38.5449, -121.7405)

    private fun square(at: LatLng, d: Double, name: String?, type: String?, fid: String? = null, aliases: List<String> = emptyList()) =
        RemoteArea(
            listOf(
                LatLng(at.lat - d, at.lng - d), LatLng(at.lat - d, at.lng + d),
                LatLng(at.lat + d, at.lng + d), LatLng(at.lat + d, at.lng - d),
                LatLng(at.lat - d, at.lng - d),
            ),
            name = name, typeText = type, featureId = fid, aliases = aliases,
        )

    private fun resolver(nom: List<RemoteArea>? = null, op: List<RemoteArea>? = null): PlaceFootprint {
        val n = nom
        val o = op
        return PlaceFootprint(
            FootprintSources(
                tile = { _, _, _ -> ByteArray(0) }, // a coastal state reads empty water tiles (no sea to cut)
                nominatim = { _, _ -> null },
                overpass = { _, _ -> null },
                nominatimArea = { _, _, _ -> n },
                overpassArea = { _, _, _ -> o },
            ),
        )
    }

    // 1. Same-named features stay separate; the largest holder wins -------------------------------

    @Test fun sameNamedCitiesDoNotMergeIntoOneOutline() {
        val r = resolver()
        // Two Parises on different continents, each its own feature: the pin sits in the French one.
        val parisFr = square(LatLng(48.85, 2.35), 0.05, "Paris", "city", fid = "nominatim:1")
        val parisTx = square(LatLng(33.66, -95.55), 0.05, "Paris", "city", fid = "nominatim:2")
        val got = r.pickAdminParts(listOf(parisFr, parisTx), AreaHint.CITY, "Paris", LatLng(48.85, 2.35), 1.0)
        assertNotNull(got)
        assertEquals(1, got!!.size)
        assertEquals("nominatim:1", got[0].featureId)
    }

    @Test fun sameNamedCountyNeverBeatsItsState() {
        val r = resolver()
        // Same pin inside both: the state (larger) wins, not the county.
        val county = square(dover, 0.02, "Hawaii", "county", fid = "rel:1")
        val state = square(dover, 0.5, "Hawaii", "state", fid = "rel:2")
        val got = r.pickAdminParts(listOf(county, state), AreaHint.REGION, "Hawaii", dover, 1.0)
        assertNotNull(got)
        assertEquals(1, got!!.size)
        assertEquals("rel:2", got[0].featureId)
    }

    // 2. Strict admin type check -----------------------------------------------------------------

    @Test fun overpassAdminLevelDecidesTheFamily() {
        val r = resolver()
        assertFalse(r.areaTypeOk(AreaHint.COUNTRY, "administrative admin 8 boundary"))
        assertTrue(r.areaTypeOk(AreaHint.CITY, "administrative admin 8 boundary"))
        assertTrue(r.areaTypeOk(AreaHint.COUNTRY, "administrative admin 2 boundary"))
        assertFalse(r.areaTypeOk(AreaHint.REGION, "administrative admin 2 boundary"))
        assertFalse(r.areaTypeOk(AreaHint.COUNTRY, "suburb boundary administrative"))
        assertFalse(r.areaTypeOk(AreaHint.CITY, "city_district boundary administrative"))
    }

    @Test fun blankNameOrTypeDrawsNothing() {
        val r = resolver()
        assertNull(r.pickAdminParts(listOf(square(dover, 0.05, null, "state")), AreaHint.REGION, "Delaware", dover, 1.0))
        assertNull(r.pickAdminParts(listOf(square(dover, 0.05, "Delaware", null)), AreaHint.REGION, "Delaware", dover, 1.0))
        assertNull(r.pickAdminParts(listOf(square(dover, 0.05, "Delaware", "   ")), AreaHint.REGION, "Delaware", dover, 1.0))
    }

    // 3. Local-language names --------------------------------------------------------------------

    @Test fun exonymMatchesThroughNameVariants() {
        val r = resolver()
        // Nominatim returns the local name with namedetails carrying the English one.
        val parts = FootprintRemote.parseNominatimAreas(GERMANY_REPLY)
        assertNotNull(parts)
        val got = r.pickAdminParts(parts!!, AreaHint.COUNTRY, "Germany", LatLng(51.16, 10.45), 111_320.0 * 0.5)
        assertNotNull("Germany should match Deutschland via namedetails", got)
    }

    @Test fun overpassAreaQueryAsksForEnglishNameToo() {
        val q = FootprintRemote.overpassAreaQuery("Germany", LatLng(51.16, 10.45), AreaHint.COUNTRY)
        assertTrue(q, q.contains("[\"name\"=\"Germany\"]"))
        assertTrue(q, q.contains("[\"name:en\"=\"Germany\"]"))
    }

    // 4. Bounded reads ---------------------------------------------------------------------------

    @Test fun overCapReplyIsDropped() {
        val big = ByteArray(100)
        val body = object : ResponseBody() {
            override fun contentLength() = -1L // unknown: the streamed count is what drops it
            override fun contentType(): okhttp3.MediaType? = null
            override fun source(): okio.BufferedSource = Buffer().write(big)
        }
        assertNull(FootprintRemote.readBounded(body, 10L))
        val small = object : ResponseBody() {
            override fun contentLength() = 3L
            override fun contentType(): okhttp3.MediaType? = null
            override fun source(): okio.BufferedSource = Buffer().write(byteArrayOf(91, 93))
        }
        assertEquals("[]", FootprintRemote.readBounded(small, 10L))
    }

    // 5. Rings, caps, overflow --------------------------------------------------------------------

    @Test fun degenerateRingsAreDropped() {
        val r = resolver()
        // A speck that simplifies below 3 points leaves nothing to draw.
        val speck = RemoteArea(
            listOf(
                LatLng(38.5, -121.7), LatLng(38.5000001, -121.7), LatLng(38.5000001, -121.7000001),
                LatLng(38.5, -121.7000001), LatLng(38.50000005, -121.70000005),
            ),
            name = "Davis", typeText = "city", featureId = "n:1",
        )
        assertTrue(r.capAreaVertices(listOf(speck), 2).isEmpty())
    }

    @Test fun smallestIslandsDropFirstWhenOverCap() {
        val r = resolver()
        // Five 1-degree squares: far past the max simplify tolerance, so Douglas-Peucker keeps
        // every corner and the smallest-parts drop decides.
        val parts = (0 until 5).map { i ->
            square(LatLng(38.0 + i * 0.5, -121.0), 0.5, "Davis", "city", fid = "n:$i")
        }
        val capped = r.capAreaVertices(parts, 8)
        assertEquals(1, capped.size)
    }

    @Test fun strideMathDoesNotOverflow() {
        val r = resolver()
        // 60k-point zigzag (cap 40k): every point deviates far past the max simplify tolerance,
        // so the stride fallback runs with r.size * cap = 2.4e9, past Int.MAX_VALUE. Old Int math
        // collapsed it to 3 points; Long math keeps ~cap.
        val n = 60_000
        val ring = (0 until n).map { i ->
            val a = i * 2.0 * Math.PI / n
            val rad = if (i % 2 == 0) 8.0 else 8.5
            LatLng(39.0 + rad * Math.sin(a), -98.0 + rad * Math.cos(a))
        } + listOf(LatLng(39.0, -98.0 + 8.0))
        val capped = r.capAreaVertices(listOf(RemoteArea(ring, name = "Testland", typeText = "country", featureId = "n:1")), 40_000)
        assertEquals(1, capped.size)
        val closed = capped[0].outer.size + 1
        assertTrue("vertices $closed", closed <= 40_001)
        assertTrue("vertices $closed (Int overflow collapses to 4)", closed > 10_000)
    }

    // 6. Businesses never match -------------------------------------------------------------------

    @Test fun businessCategoriesNeverMatchAnAreaRule() {
        // The real fix: whole-word matches used to catch these; exact match does not.
        for (c in listOf("Town square", "Postal town", "Country club")) {
            assertFalse(c, FootprintRules.isAdminArea(c))
            assertEquals(c, AreaHint.NONE, FootprintRules.hintOf(c))
            assertFalse(c, FootprintRules.kindOf(c) == HighlightKind.AREA_DASHED)
        }
        // The review also named these two, but the building/government rows already win first
        // (first matching row), so they never reached an admin rule; still not admin areas.
        assertFalse(FootprintRules.isAdminArea("State police"))
        assertEquals(HighlightKind.BUILDING, FootprintRules.kindOf("State police"))
        assertFalse(FootprintRules.isAdminArea("County government office"))
        assertEquals(HighlightKind.BUILDING, FootprintRules.kindOf("County government office"))
        // Real admin labels still match.
        assertTrue(FootprintRules.isAdminArea("Town"))
        assertTrue(FootprintRules.isAdminArea("Country"))
        assertTrue(FootprintRules.isAdminArea("State"))
        assertTrue(FootprintRules.isAdminArea("County"))
        assertTrue(FootprintRules.isAdminArea(null, "administrative_area_level_1"))
        assertTrue(FootprintRules.isAdminArea(null, "locality"))
    }

    // End to end through resolve with a real Delaware reply ----------------------------------------

    @Test fun delawareStillDrawsAfterTheFixes() = runBlocking {
        val r = resolver(FootprintRemote.parseNominatimAreas(DELAWARE_REPLY))
        val out = r.resolve("k:Delaware", "Delaware", "State", dover)
        assertNotNull(out.reason, out.footprint)
        assertEquals(HighlightKind.AREA_DASHED, out.footprint!!.kind)
    }

    private companion object {
        // Synthetic Nominatim reply for Germany: local name with English namedetails.
        const val GERMANY_REPLY =
            """[{"place_id":123,"osm_type":"relation","osm_id":51477,"name":"Deutschland","addresstype":"country","category":"boundary","type":"administrative","display_name":"Deutschland","namedetails":{"name":"Deutschland","name:en":"Germany"},"extratags":{"name:en":"Germany"},"geojson":{"type":"Polygon","coordinates":[[[10.0,51.0],[11.0,51.0],[11.0,52.0],[10.0,52.0],[10.0,51.0]]]}}]"""
        const val DELAWARE_REPLY =
            """[{"place_id":1,"osm_type":"relation","osm_id":2,"name":"Delaware","addresstype":"state","type":"administrative","category":"boundary","display_name":"Delaware, United States","geojson":{"type":"Polygon","coordinates":[[[-75.7890215,39.6597918],[-75.6936638,38.4600811],[-75.4169184,38.4525414],[-74.9852049,38.4512836],[-75.7890215,39.6597918]]]}}]"""
    }
}
