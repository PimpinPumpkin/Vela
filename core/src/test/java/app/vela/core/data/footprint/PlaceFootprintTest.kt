package app.vela.core.data.footprint

import app.vela.core.data.footprint.TileFixtures.building
import app.vela.core.data.footprint.TileFixtures.rect
import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.abs

/**
 * The place highlight: which kinds get one, which polygon is picked, how the pieces cut at a tile edge
 * are stitched, the area and street fallbacks. Real tiles are trimmed z14 OpenFreeMap tiles of Sacramento
 * (a stadium, a government building inside a park, a named park at a tile edge, a suburb) and Davis (a named
 * park cut by a tile edge, a street that crosses it); the rest are built in [TileFixtures].
 */
class PlaceFootprintTest {
    private val golden = LatLng(38.5802, -121.4997)
    private val capitol = LatLng(38.5767, -121.4934)
    private val oldSacPark = LatLng(38.578865207773646, -121.5076227541597)
    private val davisPark = LatLng(38.53723130507643, -121.74806946273303)
    private val davisStreet = LatLng(38.546269064337295, -121.74780607223511)

    private fun ll(tx: Int, ty: Int, px: Int, py: Int) = PlaceFootprint.toLatLng(Pt(tx * 4096.0 + px, ty * 4096.0 + py))

    private class Fx(val tiles: Map<Pair<Int, Int>, ByteArray>, var nominatim: List<RemoteArea>? = null, var overpass: List<RemoteArea>? = null) {
        val calls = ArrayList<Pair<Int, Int>>()
        var nomCalls = 0
        var opCalls = 0
        val sources = FootprintSources(
            tile = { _, x, y -> calls += x to y; tiles[x to y] },
            nominatim = { _, _ -> nomCalls++; nominatim },
            overpass = { _, _ -> opCalls++; overpass },
        )
    }

    // The neighbors the areas run into are loaded and hold nothing (an outline waits for a tile that is not).
    private fun sac() = Fx(mapOf((2662 to 6286) to TileFixtures.res("sac_14_2662_6286.pbf"),
        (2661 to 6286) to ByteArray(0), (2663 to 6286) to ByteArray(0), (2662 to 6285) to ByteArray(0), (2661 to 6285) to ByteArray(0)))
    private fun davis() = Fx(mapOf(
        (2650 to 6288) to TileFixtures.res("davis_14_2650_6288.pbf"),
        (2651 to 6288) to TileFixtures.res("davis_14_2651_6288.pbf"),
        (2650 to 6289) to ByteArray(0),
    ))

    private fun resolve(fx: Fx, name: String, category: String?, at: LatLng, key: String = "k"): FootprintOutcome =
        runBlocking { PlaceFootprint(fx.sources).resolve(key, name, category, at) }

    private fun near(expected: Double, actual: Double, pct: Double) =
        assertEquals(expected, actual, expected * pct / 100.0)

    // ---- the allow / deny table -----------------------------------------------------------------

    @Test fun categoriesMapToTheMeasuredKinds() {
        for (c in listOf("City government office", "Government office", "City hall", "Town hall", "Hospital", "Medical center", "Arena", "Stadium", "Library", "Public library",
            "Museum", "Art museum", "School", "High school", "Primary school", "Church", "Cathedral", "Place of worship",
            "Police station", "Police", "Restaurant", "Fast food restaurant", "Fast Food", "Cafe", "Coffee shop",
            "Supermarket", "Department store", "Convenience store", "Medical clinic", "Garden center"))
            assertEquals(c, HighlightKind.BUILDING, FootprintRules.kindOf(c))
        for (c in listOf("Park", "National park", "Dog park", "Botanical garden", "Nature reserve", "Neighborhood", "Neighborhood", "District"))
            assertEquals(c, HighlightKind.AREA_DASHED, FootprintRules.kindOf(c))
        for (c in listOf("Street", "Road", "Avenue"))
            assertEquals(c, HighlightKind.STREET, FootprintRules.kindOf(c))
    }

    @Test fun deniedAndBlankCategoriesGetNothing() {
        val none = listOf(
            "University", "Community college", "Airport", "Reservoir", "Parking lot", "Parking garage",
            "Amusement park", "School district", "Train station", "Bus stop", "ATM", "Shopping mall", "Hotel", "3-star hotel", "", "   ",
        )
        for (c in none) assertEquals(c, HighlightKind.NONE, FootprintRules.kindOf(c))
        assertEquals(HighlightKind.NONE, FootprintRules.kindOf(null))
    }

    @Test fun aWholeWordIsRequiredSoParkingIsNotAPark() {
        assertEquals(HighlightKind.NONE, FootprintRules.kindOf("Parking"))
        assertEquals(HighlightKind.BUILDING, FootprintRules.kindOf("Sports arena"))
    }

    @Test fun namesMatchWholeWordsOnly() {
        assertTrue(PlaceFootprint.nameMatches("Shields Grove Arboretum", "shields grove arboretum"))
        assertTrue(PlaceFootprint.nameMatches("Old Sacramento State Historic Park", "Old Sacramento"))
        assertFalse(PlaceFootprint.nameMatches("15 Avenue", "5 Avenue"))
        val want = PlaceFootprint.normStreet("17 Ave SW")
        assertTrue(PlaceFootprint.streetMatches("17th Avenue SW", want))
        assertFalse(PlaceFootprint.streetMatches("17 Avenue SE", want))
    }

    // ---- buildings --------------------------------------------------------------------------------

    @Test fun anArenaFillsItsBuildingFromTheOneTile() {
        val fx = sac()
        val out = resolve(fx, "Golden 1 Center", "Arena", golden)
        val fp = out.footprint
        assertNotNull(out.reason, fp)
        assertEquals(HighlightKind.BUILDING, fp!!.kind)
        near(20599.0, fp.m2, 2.0)
        assertEquals(1, fp.fills.size)
        assertEquals(listOf(2662 to 6286), fx.calls)
        // The wall is one closed line: nothing lay on a tile seam.
        assertEquals(1, fp.lines.size)
        assertEquals(fp.lines[0].first(), fp.lines[0].last())
        assertTrue(out.reason, out.reason.startsWith("ok:tile-building"))
    }

    @Test fun aGovernmentBuildingInsideAParkTakesTheBuildingNotThePark() {
        val out = resolve(sac(), "State Capitol", "Government office", capitol)
        near(3964.0, out.footprint!!.m2, 2.0)
        assertEquals(1, out.footprint!!.fills.size)
    }

    @Test fun aParkingLotGetsNothingAndNoTileIsFetched() {
        val fx = sac()
        val out = resolve(fx, "Downtown Garage", "Parking garage", golden)
        assertNull(out.footprint)
        assertTrue(out.reason, out.reason.startsWith("none:kind"))
        assertTrue(fx.calls.isEmpty())
        assertEquals(HighlightKind.NONE, out.kind)
    }

    @Test fun anOutlineMarkedHide3dBeatsTheTowerPartInsideIt() {
        val tile = TileFixtures.encode(
            building(mapOf("hide_3d" to true, "render_height" to 10), rect(1000, 1000, 1400, 1300)),
            building(mapOf("render_height" to 41), rect(1100, 1100, 1160, 1160)),
        )
        val pin = ll(2651, 6288, 1130, 1130)
        val out = resolve(Fx(mapOf((2651 to 6288) to tile)), "City Hall", "City hall", pin)
        val mpu = PlaceFootprint.metersPerUnit(pin.lat)
        near(400.0 * 300.0 * mpu * mpu, out.footprint!!.m2, 1.0)
    }

    @Test fun theHide3dFlagWinsEvenOverALargerPart() {
        val tile = TileFixtures.encode(
            building(mapOf("render_height" to 10), rect(1000, 1000, 1400, 1300)),
            building(mapOf("hide_3d" to true), rect(1100, 1100, 1160, 1160)),
        )
        val pin = ll(2651, 6288, 1130, 1130)
        val out = resolve(Fx(mapOf((2651 to 6288) to tile)), "City Hall", "City hall", pin)
        val mpu = PlaceFootprint.metersPerUnit(pin.lat)
        near(60.0 * 60.0 * mpu * mpu, out.footprint!!.m2, 1.0)
    }

    @Test fun withoutTheFlagTheLargestContainingPartWins() {
        val tile = TileFixtures.encode(
            building(emptyMap(), rect(1100, 1100, 1160, 1160)),
            building(emptyMap(), rect(1000, 1000, 1400, 1300)),
        )
        val pin = ll(2651, 6288, 1130, 1130)
        val out = resolve(Fx(mapOf((2651 to 6288) to tile)), "Hospital", "Hospital", pin)
        val mpu = PlaceFootprint.metersPerUnit(pin.lat)
        near(120000.0 * mpu * mpu, out.footprint!!.m2, 1.0)
    }

    @Test fun aPolygonOverTheAreaCapIsRefused() {
        val tile = TileFixtures.encode(building(emptyMap(), rect(500, 500, 2000, 2000)))
        val out = resolve(Fx(mapOf((2651 to 6288) to tile)), "Hospital", "Hospital", ll(2651, 6288, 1200, 1200))
        assertNull(out.footprint)
        assertTrue(out.reason, out.reason.startsWith("none:too-large"))
    }

    @Test fun aPinInsideAHoleIsNotInTheBuilding() {
        val tile = TileFixtures.encode(building(emptyMap(), rect(1000, 1000, 1800, 1800), rect(1200, 1200, 1600, 1600, hole = true)))
        val fx = Fx(mapOf((2651 to 6288) to tile))
        assertNull(resolve(fx, "Courtyard", "Hospital", ll(2651, 6288, 1400, 1400)).footprint)
        assertNotNull(resolve(fx, "Wing", "Hospital", ll(2651, 6288, 1100, 1400), key = "wing").footprint)
    }

    @Test fun aPinJustOffTheWallTakesTheNearestBuildingButNotAFarOne() {
        val tile = TileFixtures.encode(building(emptyMap(), rect(1000, 1000, 1100, 1100)))
        val fx = Fx(mapOf((2651 to 6288) to tile))
        assertNotNull(resolve(fx, "Annex", "Hospital", ll(2651, 6288, 1120, 1050), key = "a").footprint)
        val far = resolve(fx, "Annex", "Hospital", ll(2651, 6288, 1200, 1050), key = "b")
        assertNull(far.footprint)
        assertTrue(far.reason, far.reason.startsWith("none:no-building"))
    }

    @Test fun aBuildingCutAtATileEdgeIsStitchedWithoutASeamStroke() {
        val a = TileFixtures.encode(
            building(emptyMap(), rect(3800, 1000, 4160, 1400)),
            building(emptyMap(), rect(100, 100, 200, 200)),
        )
        val b = TileFixtures.encode(
            building(emptyMap(), rect(-64, 1000, 300, 1400)),
            building(emptyMap(), rect(2000, 100, 2100, 200)),
        )
        val fx = Fx(mapOf((2651 to 6288) to a, (2652 to 6288) to b))
        val pin = ll(2651, 6288, 3900, 1200)
        val out = resolve(fx, "Arena", "Arena", pin)
        val fp = out.footprint!!
        val mpu = PlaceFootprint.metersPerUnit(pin.lat)
        assertEquals(2, fp.fills.size)
        near(596.0 * 400.0 * mpu * mpu, fp.m2, 0.5)
        // Each piece is outlined on its three real walls; the shared side of the tile square is left out.
        assertEquals(2, fp.lines.size)
        assertTrue(fp.lines.all { it.size == 4 })
        assertEquals(listOf(2651 to 6288, 2652 to 6288), fx.calls)
        assertTrue(out.reason, out.reason.contains("2 pieces"))
    }

    @Test fun aBuildingFarFromTheEdgeFetchesNoNeighbor() {
        val tile = TileFixtures.encode(building(emptyMap(), rect(1000, 1000, 1100, 1100)))
        val fx = Fx(mapOf((2651 to 6288) to tile))
        resolve(fx, "Hospital", "Hospital", ll(2651, 6288, 1050, 1050))
        assertEquals(1, fx.calls.size)
    }

    @Test fun aGzippedTileDecodesTheSame() {
        val raw = TileFixtures.encode(building(mapOf("hide_3d" to true), rect(1000, 1000, 1100, 1100), rect(1020, 1020, 1040, 1040, hole = true)))
        val zip = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(raw) } }.toByteArray()
        val polys = PlaceFootprint.decodePolygons(zip, 14, 2651, 6288)
        assertEquals(1, polys.size)
        assertEquals(1, polys[0].holes.size)
        assertTrue(polys[0].hide3d)
    }

    // ---- joined wings, venues -------------------------------------------------------------------

    private fun landuse(cls: String, x0: Int, y0: Int, x1: Int, y1: Int) =
        TileFixtures.Feat("landuse", mapOf("class" to cls), listOf(rect(x0, y0, x1, y1)))

    private fun wings(vararg rects: IntArray) =
        TileFixtures.encode(*rects.map { building(emptyMap(), rect(it[0], it[1], it[2], it[3])) }.toTypedArray())

    @Test fun aSchoolFillsEveryWingThatJoinsItAHospitalOnlyItsOwnBuilding() {
        val tile = wings(intArrayOf(1000, 1000, 1100, 1100), intArrayOf(1100, 1000, 1200, 1100), intArrayOf(1200, 1000, 1300, 1100), intArrayOf(2000, 2000, 2100, 2100))
        val pin = ll(2651, 6288, 1050, 1050)
        val out = resolve(Fx(mapOf((2651 to 6288) to tile)), "North High", "High school", pin)
        val mpu = PlaceFootprint.metersPerUnit(pin.lat)
        assertEquals(3, out.footprint!!.fills.size)
        near(30000.0 * mpu * mpu, out.footprint!!.m2, 1.0)
        // The same wings for an arena: one building only.
        assertEquals(1, resolve(Fx(mapOf((2651 to 6288) to tile)), "Arena", "Arena", pin, key = "arena").footprint!!.fills.size)
        // A hospital fills the building at the pin alone; a police station fills its wings too.
        assertEquals(1, resolve(Fx(mapOf((2651 to 6288) to tile)), "General Hospital", "Hospital", pin, key = "hosp").footprint!!.fills.size)
        assertEquals(3, resolve(Fx(mapOf((2651 to 6288) to tile)), "West High", "High school", pin, key = "hs").footprint!!.fills.size)
        assertEquals(3, resolve(Fx(mapOf((2651 to 6288) to tile)), "HQ", "Police station", pin, key = "pol").footprint!!.fills.size)
    }

    @Test fun mergedWingsStopAtTheAreaCap() {
        val tile = wings(intArrayOf(1000, 1000, 1900, 1900), intArrayOf(1900, 1000, 2800, 1900), intArrayOf(2800, 1000, 3700, 1900))
        val out = resolve(Fx(mapOf((2651 to 6288) to tile)), "Hill School", "School", ll(2651, 6288, 1500, 1500))
        assertEquals(2, out.footprint!!.fills.size)
        assertTrue(out.footprint!!.m2 <= PlaceFootprint.MAX_BUILDING_M2)
    }

    @Test fun aStandaloneRestaurantFillsItsBuilding() {
        val tile = wings(intArrayOf(1000, 1000, 1060, 1060))
        val out = resolve(Fx(mapOf((2651 to 6288) to tile)), "River Cafe", "Restaurant", ll(2651, 6288, 1030, 1030))
        assertNotNull(out.reason, out.footprint)
        assertEquals(1, out.footprint!!.fills.size)
    }

    @Test fun aRestaurantOrSupermarketInsideARetailPlazaStillFillsItsBuilding() {
        val small = building(emptyMap(), rect(1000, 1000, 1060, 1060))
        val retail = TileFixtures.encode(small, landuse("retail", 500, 500, 1500, 1500))
        val inRetail = resolve(Fx(mapOf((2651 to 6288) to retail)), "Grill", "Fast Food", ll(2651, 6288, 1030, 1030))
        assertNotNull(inRetail.reason, inRetail.footprint)
        val coop = resolve(Fx(mapOf((2651 to 6288) to retail)), "Co-op", "Supermarket", ll(2651, 6288, 1030, 1030), key = "coop")
        assertNotNull(coop.reason, coop.footprint)
    }

    @Test fun aTrainStationAndAHotelGetNothing() {
        val tile = wings(intArrayOf(1000, 1000, 1060, 1060))
        val fx = Fx(mapOf((2651 to 6288) to tile))
        assertNull(resolve(fx, "Grand Hotel", "Hotel", ll(2651, 6288, 1030, 1030)).footprint)
        assertEquals(HighlightKind.NONE, resolve(fx, "Central Station", "Train station", ll(2651, 6288, 1030, 1030), key = "st").kind)
    }

    // ---- areas: park, neighborhood, web fallbacks -------------------------------------------------

    @Test fun aNamedParkAtATileEdgeAsksTheNeighborsAndIsClippedToItsSquare() {
        val fx = sac()
        val out = resolve(fx, "Old Sacramento State Historic Park", "State park", oldSacPark)
        val fp = out.footprint
        assertNotNull(out.reason, fp)
        assertEquals(HighlightKind.AREA_DASHED, fp!!.kind)
        assertTrue(fp.fills.isEmpty())
        near(5721.0, fp.m2, 3.0)
        assertEquals(setOf(2662 to 6286, 2661 to 6286, 2662 to 6285, 2661 to 6285), fx.calls.toSet())
        assertTrue(out.reason, out.reason.startsWith("ok:tile-park"))
    }

    @Test fun aParkWithoutANamedPolygonFallsBackToTheLandcoverUnderThePin() {
        val fx = sac()
        val out = resolve(fx, "Capitol Park", "Park", capitol)
        assertTrue(out.reason, out.reason.startsWith("ok:tile-landcover"))
        near(156274.0, out.footprint!!.m2, 3.0)
        assertEquals(0, fx.nomCalls)
    }

    @Test fun aNeighborhoodFallsBackToTheSuburbPolygon() {
        val fx = sac()
        val out = resolve(fx, "Downtown", "Neighborhood", golden)
        assertTrue(out.reason, out.reason.startsWith("ok:tile-landuse"))
        near(1963535.0, out.footprint!!.m2, 3.0)
        assertTrue(fx.calls.size <= PlaceFootprint.MAX_AREA_TILES)
    }

    @Test fun aParkNeverFallsBackToTheSuburb() {
        // Pin inside the suburb but outside every park and landcover polygon: the tiles give nothing.
        val fx = sac()
        val out = resolve(fx, "Zzz Park", "Park", golden)
        assertNull(out.footprint)
        assertEquals(1, fx.nomCalls)
        assertEquals(1, fx.opCalls)
        assertTrue(out.reason, out.reason.startsWith("none:no-area"))
    }

    private fun square(at: LatLng, d: Double) = RemoteArea(listOf(
        LatLng(at.lat - d, at.lng - d), LatLng(at.lat - d, at.lng + d), LatLng(at.lat + d, at.lng + d),
        LatLng(at.lat + d, at.lng - d), LatLng(at.lat - d, at.lng - d),
    ))

    @Test fun nominatimAnswersBeforeOverpass() {
        val fx = sac()
        fx.nominatim = listOf(square(golden, 0.001))
        fx.overpass = listOf(square(golden, 0.002))
        val out = resolve(fx, "Zzz Park", "Park", golden)
        assertTrue(out.reason, out.reason.startsWith("ok:nominatim"))
        assertEquals(1, fx.nomCalls)
        assertEquals(0, fx.opCalls)
        assertTrue(out.footprint!!.m2 in 30_000.0..50_000.0)
        assertEquals(1, out.footprint!!.lines.size)
    }

    @Test fun overpassIsAskedOnlyWhenNominatimHasNothingNear() {
        val fx = sac()
        fx.nominatim = listOf(square(LatLng(golden.lat + 0.05, golden.lng), 0.001))   // a same-named place 5 km away
        fx.overpass = listOf(square(golden, 0.002))
        val out = resolve(fx, "Zzz Park", "Park", golden)
        assertTrue(out.reason, out.reason.startsWith("ok:overpass"))
        assertEquals(1, fx.nomCalls)
        assertEquals(1, fx.opCalls)
    }

    @Test fun aWebAreaAroundThePinBeatsOneBesideIt() {
        val fx = sac()
        fx.nominatim = listOf(square(LatLng(golden.lat + 0.001, golden.lng), 0.0003), square(golden, 0.001))
        val out = resolve(fx, "Zzz Park", "Park", golden)
        near(38_900.0, out.footprint!!.m2, 25.0)
    }

    @Test fun aNamedParkCutByATileEdgeIsStitchedFromBothTiles() {
        val fx = davis()
        val out = resolve(fx, "Shields Grove Arboretum", "Park", davisPark)
        val fp = out.footprint
        assertNotNull(out.reason, fp)
        near(144745.0, fp!!.m2, 3.0)
        assertEquals(2651 to 6288, fx.calls.first())
        assertTrue(fx.calls.contains(2650 to 6288))
        // No stroke runs along the shared tile edge (x multiple of 4096 in world units).
        for (line in fp.lines) for ((p, q) in line.zipWithNext()) {
            val a = PlaceFootprint.toWorld(p); val b = PlaceFootprint.toWorld(q)
            fun onGrid(v: Double) = (v % 4096.0).let { it < 1e-3 || 4096.0 - it < 1e-3 }
            val onEdge = abs(a.x - b.x) < 1e-3 && onGrid(a.x)
            val onEdgeY = abs(a.y - b.y) < 1e-3 && onGrid(a.y)
            assertFalse("stroke on a tile seam", onEdge || onEdgeY)
        }
    }

    // ---- streets ----------------------------------------------------------------------------------

    @Test fun aStreetIsFollowedAcrossTheTileEdge() {
        val fx = davis()
        val out = resolve(fx, "Russell Boulevard", "Street", davisStreet)
        val fp = out.footprint
        assertNotNull(out.reason, fp)
        assertEquals(HighlightKind.STREET, fp!!.kind)
        assertTrue(fp.fills.isEmpty())
        assertTrue(fp.lines.size >= 4)
        assertTrue("length " + fp.lengthM, fp.lengthM > 2000.0)
        assertTrue(fx.calls.contains(2650 to 6288))
        assertTrue(out.reason, out.reason.startsWith("ok:street"))
    }

    @Test fun aStreetThatIsNotOnTheTileIsReportedNotGuessed() {
        val out = resolve(davis(), "Nonexistent Way", "Street", davisStreet)
        assertNull(out.footprint)
        assertEquals("none:street-not-found", out.reason)
    }

    @Test fun theStreetTileCapStopsTheWalk() {
        // A tile source that answers every tile with the same street: the walk must stop at the cap.
        val tile = TileFixtures.res("davis_14_2651_6288.pbf")
        var n = 0
        val src = FootprintSources(tile = { _, _, _ -> n++; tile }, nominatim = { _, _ -> null }, overpass = { _, _ -> null })
        val out = runBlocking { PlaceFootprint(src).resolve("s", "Russell Boulevard", "Street", davisStreet) }
        assertTrue(out.reason, n <= PlaceFootprint.MAX_STREET_TILES)
        assertNotNull(out.footprint)
    }

    // ---- the cache --------------------------------------------------------------------------------

    @Test fun aSuccessIsServedFromTheCache() {
        val fx = sac()
        var now = 1_000L
        val fp = PlaceFootprint(fx.sources) { now }
        runBlocking {
            val first = fp.resolve("g", "Golden 1 Center", "Arena", golden)
            now += 60_000
            val second = fp.resolve("g", "Golden 1 Center", "Arena", golden)
            assertTrue(second.reason, second.reason.startsWith("cache:ok"))
            assertEquals(first.footprint, second.footprint)
        }
        assertEquals(1, fx.calls.size)
    }

    @Test fun aFailureIsRememberedForTenMinutes() {
        val fx = Fx(emptyMap())
        var now = 1_000L
        val fp = PlaceFootprint(fx.sources) { now }
        runBlocking {
            assertEquals("none:no-tile", fp.resolve("h", "Hospital", "Hospital", golden).reason)
            now += 60_000
            assertEquals("cache:none:no-tile", fp.resolve("h", "Hospital", "Hospital", golden).reason)
            assertEquals(1, fx.calls.size)
            now += 11 * 60_000
            assertEquals("none:no-tile", fp.resolve("h", "Hospital", "Hospital", golden).reason)
            assertEquals(2, fx.calls.size)
        }
    }

    @Test fun onlyTheEightNewestResultsAreKept() {
        val fx = sac()
        val fp = PlaceFootprint(fx.sources)
        runBlocking {
            for (i in 0..8) fp.resolve("k$i", "Golden 1 Center", "Arena", golden)
            assertEquals(9, fx.calls.size)
            fp.resolve("k8", "Golden 1 Center", "Arena", golden)
            assertEquals(9, fx.calls.size)
            fp.resolve("k0", "Golden 1 Center", "Arena", golden)
            assertEquals(10, fx.calls.size)
        }
    }

    // ---- geometry helpers -------------------------------------------------------------------------

    @Test fun clippingKeepsPointsOnTheSquareExactly() {
        val ring = listOf(Pt(-50.0, 10.0), Pt(50.0, 10.0), Pt(50.0, 90.0), Pt(-50.0, 90.0))
        val out = PlaceFootprint.clipRect(ring, 0.0, 0.0, 100.0, 100.0)
        assertTrue(out.all { it.x >= 0.0 && it.x <= 100.0 })
        assertEquals(4000.0, abs(PlaceFootprint.signedArea(out)), 1e-9)
        assertTrue(out.count { it.x == 0.0 } >= 2)
    }

    @Test fun strokeLinesSkipEverySeamEdge() {
        val ring = listOf(Pt(0.0, 10.0), Pt(60.0, 10.0), Pt(60.0, 40.0), Pt(0.0, 40.0))
        val lines = PlaceFootprint.strokeLines(ring, 0.0, 0.0, 100.0, 100.0)
        assertEquals(1, lines.size)
        assertEquals(4, lines[0].size)
        val free = listOf(Pt(10.0, 10.0), Pt(60.0, 10.0), Pt(60.0, 40.0), Pt(10.0, 40.0))
        val closed = PlaceFootprint.strokeLines(free, 0.0, 0.0, 100.0, 100.0)
        assertEquals(1, closed.size)
        assertEquals(5, closed[0].size)
    }

    @Test fun worldRoundTripKeepsTheLocation() {
        val p = PlaceFootprint.toLatLng(PlaceFootprint.toWorld(golden))
        assertEquals(golden.lat, p.lat, 1e-9)
        assertEquals(golden.lng, p.lng, 1e-9)
    }

    // ---- web replies ------------------------------------------------------------------------------

    @Test fun nominatimPolygonsAreRead() {
        val poly = """[{"place_id":1,"geojson":{"type":"Polygon","coordinates":[[[-121.75,38.53],[-121.74,38.53],[-121.74,38.54],[-121.75,38.54],[-121.75,38.53]]]}}]"""
        val a = FootprintRemote.parseNominatim(poly)!!
        assertEquals(1, a.size)
        assertEquals(5, a[0].outer.size)
        assertEquals(LatLng(38.53, -121.75), a[0].outer[0])
        val multi = """[{"geojson":{"type":"MultiPolygon","coordinates":[[[[0,0],[1,0],[1,1],[0,0]]],[[[2,2],[3,2],[3,3],[2,2]]]]}}]"""
        assertEquals(2, FootprintRemote.parseNominatim(multi)!!.size)
        assertNull(FootprintRemote.parseNominatim("""[{"geojson":{"type":"Point","coordinates":[1,2]}}]"""))
        assertNull(FootprintRemote.parseNominatim("[]"))
    }

    @Test fun overpassRelationsAreStitchedIntoRings() {
        val body = """{"elements":[
          {"type":"relation","members":[
            {"type":"way","role":"outer","geometry":[{"lat":38.0,"lon":-121.0},{"lat":38.0,"lon":-120.9},{"lat":38.1,"lon":-120.9}]},
            {"type":"way","role":"outer","geometry":[{"lat":38.0,"lon":-121.0},{"lat":38.1,"lon":-121.0},{"lat":38.1,"lon":-120.9}]}
          ]},
          {"type":"way","geometry":[{"lat":1.0,"lon":1.0},{"lat":1.0,"lon":2.0},{"lat":2.0,"lon":2.0},{"lat":1.0,"lon":1.0}]}
        ]}"""
        val areas = FootprintRemote.parseOverpass(body)!!
        assertEquals(2, areas.size)
        assertEquals(5, areas[0].outer.size)
        assertEquals(areas[0].outer.first(), areas[0].outer.last())
        assertTrue(FootprintRemote.stitch(listOf(listOf(LatLng(0.0, 0.0), LatLng(0.0, 1.0)))).isEmpty())
        // A closed way beside an open way that ends on its corner stays a ring of its own.
        val closedWay = listOf(LatLng(1.0, 1.0), LatLng(1.0, 2.0), LatLng(2.0, 2.0), LatLng(1.0, 1.0))
        val dangling = listOf(LatLng(0.0, 0.0), LatLng(1.0, 1.0))
        assertEquals(listOf(closedWay), FootprintRemote.stitch(listOf(dangling, closedWay)))
    }

    @Test fun theOverpassQueryEscapesTheName() {
        val q = FootprintRemote.overpassQuery("A \"B\"", golden)
        assertTrue(q, q.contains("\"name\"=\"A \\\"B\\\"\""))
        assertTrue(q.contains("[timeout:7]"))
        assertTrue(q.contains("is_in(38.5802,-121.4997)"))
    }
}
