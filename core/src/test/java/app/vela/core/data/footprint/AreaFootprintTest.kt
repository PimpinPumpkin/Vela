package app.vela.core.data.footprint

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

/**
 * Selecting a country, a state/province/region or a city: a dotted boundary from one bounded
 * web request, checked against the place (name and admin type) before it is drawn, every polygon
 * part kept, vertices capped by family. Boundary vertices below are real Nominatim replies
 * (Delaware, trimmed to 26 points; the full state reply was 6,471 bytes /
 * 83 vertices at polygon_threshold 0.001, Portugal 31,044 bytes / 1271 at 0.002).
 */
class AreaFootprintTest {

    private val dover = LatLng(39.1582, -75.5244) // inside Delaware

    private class AreaFx(
        var nominatimArea: List<RemoteArea>? = null,
        var overpassArea: List<RemoteArea>? = null,
    ) {
        var nomCalls = 0
        var opCalls = 0
        var tileCalls = 0
        val resolver = PlaceFootprint(
            FootprintSources(
                // An empty ocean-free tile: a state on a coast now reads the water tiles (land only); z14 tiles stay untouched.
                tile = { z, _, _ -> if (z == 14) tileCalls++; ByteArray(0) },
                nominatim = { _, _ -> null },
                overpass = { _, _ -> null },
                nominatimArea = { _, _, _ -> nomCalls++; nominatimArea },
                overpassArea = { _, _, _ -> opCalls++; overpassArea },
            ),
        )

        fun resolve(name: String, category: String?, at: LatLng): FootprintOutcome =
            runBlocking { resolver.resolve("k:$name", name, category, at) }
    }

    private fun square(at: LatLng, d: Double, name: String?, type: String?) = RemoteArea(
        listOf(
            LatLng(at.lat - d, at.lng - d), LatLng(at.lat - d, at.lng + d),
            LatLng(at.lat + d, at.lng + d), LatLng(at.lat + d, at.lng - d),
            LatLng(at.lat - d, at.lng - d),
        ),
        name = name, typeText = type,
    )

    // ---- the kind table -----------------------------------------------------------------------

    @Test fun adminCategoriesAreDashedAreasWithTheirFamily() {
        assertEquals(HighlightKind.AREA_DASHED, FootprintRules.kindOf("Country"))
        assertEquals(AreaHint.COUNTRY, FootprintRules.hintOf("Country"))
        assertEquals(AreaHint.REGION, FootprintRules.hintOf("State"))
        assertEquals(AreaHint.REGION, FootprintRules.hintOf("Province"))
        assertEquals(AreaHint.REGION, FootprintRules.hintOf("administrative_area_level_1"))
        assertEquals(AreaHint.CITY, FootprintRules.hintOf("City"))
        assertEquals(AreaHint.CITY, FootprintRules.hintOf("locality"))
        assertEquals(AreaHint.CITY, FootprintRules.hintOf("Town"))
        assertTrue(FootprintRules.isAdminArea("Country"))
        assertTrue(FootprintRules.isAdminArea("locality"))
    }

    @Test fun adminWordsNeverBeatBuildingsParksOrTheDenyRow() {
        assertEquals(HighlightKind.BUILDING, FootprintRules.kindOf("City hall"))
        assertEquals(HighlightKind.BUILDING, FootprintRules.kindOf("Town hall"))
        assertEquals(AreaHint.PARK, FootprintRules.hintOf("State park"))
        assertEquals(AreaHint.NEIGHBORHOOD, FootprintRules.hintOf("District"))
        assertEquals(HighlightKind.NONE, FootprintRules.kindOf("School district"))
    }

    @Test fun aBusinessAnAddressOrADroppedPinNeverMatches() {
        for (c in listOf("Restaurant", "Cafe", "Coffee shop", "Gas station", "Hotel", "Train station", "Street", "Road"))
            assertFalse(c, FootprintRules.isAdminArea(c))
        assertFalse(FootprintRules.isAdminArea(null))
        assertFalse(FootprintRules.isAdminArea(""))
        assertEquals(HighlightKind.NONE, FootprintRules.kindOf(null))
        // A park or a neighborhood is an area, but not an administrative selection.
        assertFalse(FootprintRules.isAdminArea("Park"))
        assertFalse(FootprintRules.isAdminArea("Neighborhood"))
    }

    // ---- verification against the place ---------------------------------------------------------

    @Test fun typeTextMustFitTheFamily() {
        val r = AreaFx().resolver
        assertTrue(r.areaTypeOk(AreaHint.COUNTRY, "country"))
        assertTrue(r.areaTypeOk(AreaHint.REGION, "state"))
        assertTrue(r.areaTypeOk(AreaHint.REGION, "county"))
        assertTrue(r.areaTypeOk(AreaHint.CITY, "city"))
        assertTrue(r.areaTypeOk(AreaHint.CITY, "locality"))
        assertFalse(r.areaTypeOk(AreaHint.COUNTRY, "state"))
        // Hong Kong is typed "country" and "region" (admin level 3) by OSM.
        assertTrue(r.areaTypeOk(AreaHint.COUNTRY, "region boundary administrative"))
        assertFalse(r.areaTypeOk(AreaHint.REGION, "city"))
        assertFalse(r.areaTypeOk(AreaHint.CITY, "country"))
        assertFalse(r.areaTypeOk(AreaHint.CITY, "park"))
        // A generic administrative label fits any family; no label at all is the name/pin check's job.
        assertTrue(r.areaTypeOk(AreaHint.COUNTRY, "boundary administrative"))
        assertTrue(r.areaTypeOk(AreaHint.CITY, null))
    }

    @Test fun aStateReplyDrawsAndNeverTouchesTiles() {
        val fx = AreaFx()
        fx.nominatimArea = FootprintRemote.parseNominatimAreas(DELAWARE_REPLY)
        val out = fx.resolve("Delaware", "State", dover)
        val fp = out.footprint
        assertNotNull(out.reason, fp)
        assertEquals(HighlightKind.AREA_DASHED, fp!!.kind)
        assertEquals("nominatim-area", fp.source)
        assertTrue(out.reason, out.reason.startsWith("ok:nominatim-area"))
        assertEquals(1, fp.lines.size)
        assertEquals(fp.lines[0].first(), fp.lines[0].last()) // closed ring
        assertEquals(0, fx.tileCalls)
        assertEquals(1, fx.nomCalls)
        assertEquals(0, fx.opCalls)
    }

    @Test fun theVertexCapsArePinned() {
        val r = AreaFx().resolver
        assertEquals(4000, PlaceFootprint.AREA_COUNTRY_MAX_VERTICES)
        assertEquals(4000, r.vertexCapFor(AreaHint.COUNTRY))
        assertEquals(3000, r.vertexCapFor(AreaHint.REGION))
        assertEquals(2000, r.vertexCapFor(AreaHint.CITY))
    }

    @Test fun aCountryOutlineNeverUploadsMoreThanTheCap() {
        // A dense synthetic country: 12,000 points around a center, all kept by the source.
        val center = LatLng(39.0, -98.0)
        val ring = (0 until 12_000).map { i ->
            val a = i * 2.0 * Math.PI / 12_000
            LatLng(center.lat + 8.0 * sin(a), center.lng + 11.0 * cos(a))
        } + listOf(LatLng(center.lat, center.lng + 11.0))
        val fx = AreaFx()
        fx.nominatimArea = listOf(RemoteArea(ring, name = "Testland", typeText = "country"))
        val out = fx.resolve("Testland", "Country", center)
        val fp = out.footprint
        assertNotNull(out.reason, fp)
        val total = fp!!.lines.sumOf { it.size }
        assertTrue("vertices $total", total <= PlaceFootprint.AREA_COUNTRY_MAX_VERTICES + fp.lines.size)
        assertTrue("outline kept its size", fp.lines.flatten().maxOf { it.lat } > center.lat + 5.0)
    }

    @Test fun simplificationDropsCollinearPointsAndKeepsTheCorners() {
        val r = AreaFx().resolver
        val ring = listOf(
            LatLng(38.0, -121.0), LatLng(38.0, -120.5), LatLng(38.0, -120.0),
            LatLng(39.0, -120.0), LatLng(39.0, -121.0),
        )
        val out = r.simplifyRing(ring, 1.0)
        assertEquals(4, out.size)
        assertEquals(ring.minOf { it.lat }, out.minOf { it.lat }, 1e-9)
        assertEquals(ring.maxOf { it.lng }, out.maxOf { it.lng }, 1e-9)
    }

    @Test fun everyPolygonPartIsKeptIslandsToo() {
        val fx = AreaFx()
        val mainland = square(dover, 0.05, "Delaware", "state")
        val island = square(LatLng(38.45, -75.05), 0.01, "Delaware", "state")
        fx.nominatimArea = listOf(mainland, island)
        val out = fx.resolve("Delaware", "State", dover)
        assertNotNull(out.reason, out.footprint)
        assertEquals(2, out.footprint!!.lines.size)
    }

    @Test fun aSameNamedCountyNeverStandsInForItsState() {
        val fx = AreaFx()
        // Delaware County, Pennsylvania: beside Dover, not around it. The state holds the pin.
        val county = square(LatLng(39.92, -75.40), 0.05, "Delaware County", "county")
        val state = FootprintRemote.parseNominatimAreas(DELAWARE_REPLY)!!
        fx.nominatimArea = listOf(county) + state
        val out = fx.resolve("Delaware", "State", dover)
        assertNotNull(out.reason, out.footprint)
        assertEquals(1, out.footprint!!.lines.size) // only the state's ring, not the county's
        assertTrue(out.footprint!!.m2 > 1_000_000.0)
    }

    @Test fun aWrongFamilyOrWrongNameDrawsNothing() {
        val fx = AreaFx()
        fx.nominatimArea = listOf(square(dover, 0.05, "Delaware", "city")) // right name, wrong family
        val wrongType = fx.resolve("Delaware", "State", dover)
        assertNull(wrongType.footprint)
        assertEquals(1, fx.opCalls) // fell through to Overpass, which had nothing either
        val fx2 = AreaFx()
        fx2.nominatimArea = listOf(square(dover, 0.05, "Maryland", "state")) // right family, wrong name
        assertNull(fx2.resolve("Delaware", "State", dover).footprint)
    }

    @Test fun overpassIsTheFallbackAndIsAskedSecond() {
        val fx = AreaFx()
        fx.nominatimArea = listOf(square(LatLng(35.0, -75.5), 0.05, "Delaware", "state")) // far away
        fx.overpassArea = listOf(square(dover, 0.05, "Delaware", "state"))
        val out = fx.resolve("Delaware", "State", dover)
        assertNotNull(out.reason, out.footprint)
        assertEquals("overpass-area", out.footprint!!.source)
        assertEquals(1, fx.nomCalls)
        assertEquals(1, fx.opCalls)
    }

    @Test fun theAreaOverpassQueryAsksForNamedAdministrativeRelations() {
        val q = FootprintRemote.overpassAreaQuery("Delaware", dover, AreaHint.REGION)
        assertTrue(q, q.contains("[\"boundary\"=\"administrative\"]"))
        assertTrue(q, q.contains("[\"name\"=\"Delaware\"]"))
        assertTrue(q, q.contains("around:250000,"))
    }

    // ---- the web reply parser -------------------------------------------------------------------

    @Test fun nominatimAreasCarryNameAndType() {
        val parts = FootprintRemote.parseNominatimAreas(DELAWARE_REPLY)
        assertNotNull(parts)
        assertEquals(1, parts!!.size)
        assertEquals("Delaware", parts[0].name)
        assertTrue(parts[0].typeText!!.contains("state"))
        assertEquals(26, parts[0].outer.size)
        assertEquals(LatLng(39.6597918, -75.7890215), parts[0].outer[0])
        assertNull(FootprintRemote.parseNominatimAreas("[]"))
        assertNull(FootprintRemote.parseNominatimAreas("""[{"name":"X","geojson":{"type":"Point","coordinates":[1,2]}}]"""))
    }

    private companion object {
        // Real Nominatim reply for Delaware, ring trimmed to 26 of its 83 points
        // for the fixture; name, addresstype and category are the reply's own.
        const val DELAWARE_REPLY =
            """[{"name":"Delaware","addresstype":"state","type":"administrative","category":"boundary","display_name":"Delaware, United States","geojson":{"type":"Polygon","coordinates":[[[-75.7890215,39.6597918],[-75.6936638,38.4600811],[-75.4169184,38.4525414],[-74.9852049,38.4512836],[-74.9849355,38.4682123],[-74.9891563,38.5402444],[-74.9924924,38.5577217],[-74.995567,38.6121336],[-75.001186,38.6353274],[-75.0031262,38.671442],[-75.0163584,38.7510314],[-75.0173615,38.7738451],[-75.0211799,38.7875211],[-75.0166569,38.7911303],[-75.1684258,39.055551],[-75.2682769,39.1815572],[-75.3461575,39.2705462],[-75.5604145,39.4556394],[-75.563386,39.4830549],[-75.5589658,39.4957644],[-75.5279216,39.4980825],[-75.5272169,39.4997443],[-75.5301214,39.5046229],[-75.5300152,39.5104986],[-75.5271812,39.517011],[-75.7890215,39.6597918]]]}}]"""
    }
}
