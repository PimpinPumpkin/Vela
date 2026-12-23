package app.vela.ui.map

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** SPEC 6.3, Names: the sizes and zoom steps of the place names and the expressions built from them. */
class MapTypographyTest {
    @Test fun citySizesFollowTheMeasuredTable() {
        val a = JSONArray(MapTypography.citySizeJson())
        assertEquals("interpolate", a.getString(0))
        assertEquals(4.0, a.getDouble(3), 0.0)
        // zoom 10: rank 1 to 3, 4, 5, 6 and over
        val z10 = a.getJSONArray(8)
        assertEquals(10.0, a.getDouble(7), 0.0)
        assertEquals("step", z10.getString(0))
        assertEquals(26.0, z10.getDouble(2), 0.0)
        assertEquals(4, z10.getInt(3)); assertEquals(15.7, z10.getDouble(4), 0.0)
        assertEquals(5, z10.getInt(5)); assertEquals(15.5, z10.getDouble(6), 0.0)
        assertEquals(6, z10.getInt(7)); assertEquals(12.0, z10.getDouble(8), 0.0)
    }

    @Test fun townsAreSmallWideAndLargeUpClose() {
        assertEquals(12f, MapTypography.citySizeAt(7f, 3), 0f)
        val t = JSONArray(MapTypography.townSizeJson())
        assertEquals(listOf(10.0, 12.0, 11.0, 14.0, 12.0, 13.7, 14.0, 16.0), (3 until t.length()).map { t.getDouble(it) })
        val ink = JSONArray(LabelPolicy.placeInkJson("label_town", dark = true))
        assertEquals("#DDE0E3", ink.getJSONArray(2).getString(1))
        assertEquals("#F0F2F5", ink.getJSONArray(4).getString(1))
        val city = JSONArray(LabelPolicy.placeInkJson("label_city", dark = false)).getJSONArray(2)
        assertEquals(MapTypography.SMALL_FROM_RANK, city.getInt(3))
        assertEquals("[\"literal\",[0.581,0.067]]", JSONArray(MapTypography.townRingOffsetJson(listOf(0f, 0f))).getJSONArray(2).toString())
    }

    @Test fun neighborhoodNamesAreFullBeforeTheirTilesStart() = assertTrue(app.vela.offline.HoodTiles.FADE_FULL < 13f)

    @Test fun smallCitiesAreRegularUntilTheyFillTheScreen() {
        val f = JSONArray(MapTypography.cityFontJson())
        val far = f.getJSONArray(2)
        assertEquals(LabelPolicy.FONT_MEDIUM, far.getJSONArray(2).getJSONArray(1).getString(0))
        assertEquals(6, far.getInt(3))
        assertEquals(LabelPolicy.FONT_REGULAR, far.getJSONArray(4).getJSONArray(1).getString(0))
        assertEquals(11, f.getInt(3))
        assertEquals(LabelPolicy.FONT_MEDIUM, f.getJSONArray(4).getJSONArray(1).getString(0))
        assertEquals(8.9, JSONArray(MapTypography.neighborhoodSizeJson()).getDouble(4), 0.001)
    }

    @Test fun everyCityMayDrawFromTileZoom6() {
        // A camera at zoom 4 or 7 can still show the tiles of the zoom below.
        assertEquals(4, MapTypography.maxRank(MapTypography.CITY_MAX_RANK, 3))
        assertEquals(5, MapTypography.maxRank(MapTypography.CITY_MAX_RANK, 5))
        assertEquals(99, MapTypography.maxRank(MapTypography.CITY_MAX_RANK, 6))
    }

    @Test fun placeNamesGoOverThePlacesAndUnderTheSearchResults() {
        fun lift(vararg ids: String) = MapLayerOrder.placeNames(MapLayerOrder.ListStack(ids.map { MapLayerOrder.info(it, symbol = true) }))
        val names = listOf("label_town", "label_city")
        assertNull(lift("road_minor", "vela-places-0", "label_town", "label_city", "vela-markers", "vela-me"))
        val under = lift("road_minor", "label_city", "label_town", "vela-places-0", "vela-markers", "vela-me")!!
        assertEquals(names, under.ids)
        assertEquals(MapLayerOrder.Slot.Below("vela-markers"), under.slot)
        assertNotNull(lift("road_minor", "vela-markers", "vela-me", "label_town", "label_city")) // over the pins
        assertEquals(MapLayerOrder.Slot.Top, lift("label_town", "label_city", "vela-places-0")!!.slot) // no results layer yet
        assertNull(lift("road_minor", "vela-places-0"))
    }

    @Test fun capitalsAreLargestAtCityZoom() {
        val a = JSONArray(MapTypography.capitalSizeJson())
        assertEquals(listOf(14.5, 18.0, 27.0, 26.0), (0 until 4).map { a.getDouble(4 + it * 2) })
    }

    @Test fun everySizeClearsTheLabelFloor() {
        MapTypography.CITY_SP.forEach { (_, s) -> s.forEach { assertTrue(it >= LabelPolicy.MIN_TEXT_SP) } }
        MapTypography.CAPITAL_SP.forEach { assertTrue(it.second >= LabelPolicy.MIN_TEXT_SP) }
        MapTypography.REGION_SP.forEach { assertTrue(it.second >= LabelPolicy.MIN_TEXT_SP) }
        assertTrue(MapTypography.NEIGHBORHOOD_SP >= LabelPolicy.MIN_TEXT_SP)
    }

    @Test fun earlyRegionsOnlyInLargeCountries() {
        // US and India (rank 1, 2), Mexico (4), Australia (3)
        assertTrue(MapTypography.earlyRegion(1, 39.0, -98.0))
        assertTrue(MapTypography.earlyRegion(2, 22.0, 79.0))
        assertTrue(MapTypography.earlyRegion(4, 21.8, -104.9))
        assertTrue(MapTypography.earlyRegion(3, -32.0, 147.0))
        assertTrue(MapTypography.earlyRegion(5, -27.5, -55.0)) // Misiones, Argentina
        // and none over France, Germany or Spain (rank 3)
        assertEquals(false, MapTypography.earlyRegion(3, 46.5, 2.5))
        assertEquals(false, MapTypography.earlyRegion(3, 51.0, 13.0))
        assertEquals(false, MapTypography.earlyRegion(3, 37.4, -4.6))
        assertEquals(false, MapTypography.earlyRegion(null, 46.5, 2.5))
        assertEquals(MapTypography.REGION_MIN_ZOOM, 5f, 0f) // label_state keeps the style's own 5 to 8
    }

    @Test fun suffixAndAbbreviationExpressionsAreWellFormed() {
        val base = "[\"coalesce\",[\"get\",\"name:en\"],[\"get\",\"name\"]]"
        val r = JSONArray(MapTypography.replaceFirstJson(base, MapTypography.NEIGHBORHOOD_SHORT))
        assertEquals("let", r.getString(0))
        val c = r.getJSONArray(3)
        assertEquals("case", c.getString(0))
        assertEquals(4, c.length()) // one test, one result, the fallback
        val l = JSONArray(MapTypography.withLocalLineJson(base))
        val sw = l.getJSONArray(3)
        assertEquals("format", sw.getJSONArray(2).getString(0))
        assertEquals("format", sw.getJSONArray(3).getString(0)) // both branches formatted
        assertEquals("\n", sw.getJSONArray(2).getString(3))
    }
    @Test fun cityRanksThinOutAtFarZoomsOnly() {
        assertEquals(4, MapTypography.maxRank(MapTypography.CITY_MAX_RANK, 4))
        assertEquals(2, MapTypography.maxRank(MapTypography.CITY_MAX_RANK, 2))
        assertEquals(99, MapTypography.maxRank(MapTypography.CITY_MAX_RANK, 7))
        assertEquals(99, MapTypography.maxRank(MapTypography.CITY_MAX_RANK, 12))
        // from tile zoom 5 a capital never gets a stricter cut than a city
        for (z in 5..14) assertTrue(MapTypography.maxRank(MapTypography.CAPITAL_MAX_RANK, z) >= MapTypography.maxRank(MapTypography.CITY_MAX_RANK, z))
        val f = JSONArray(MapTypography.cityFilterJson(false))
        assertEquals("step", f.getString(0))
        assertEquals("zoom", f.getJSONArray(1).getString(0)) // the only place a filter may read the zoom
        assertEquals("all", f.getJSONArray(2).getString(0))
        assertEquals(1 + 1 + MapTypography.CITY_MAX_RANK.size * 2 - 1, f.length())
        val cap = JSONArray(MapTypography.cityFilterJson(true))
        assertTrue(cap.getJSONArray(2).toString().contains("\"capital\"],2]"))
    }

    @Test fun ringOffsetsAndImagesAreWellFormed() {
        val city = JSONArray(MapTypography.ringOffsetJson(false, listOf(0f, -0.1f)))
        assertEquals("step", city.getString(0))
        assertEquals("step", city.getJSONArray(2).getString(0)) // rank step per zoom
        assertEquals(MapTypography.RING_MAX_ZOOM, city.getInt(city.length() - 2))
        val last = city.getJSONArray(city.length() - 1).getJSONArray(1)
        assertEquals(-0.1, last.getDouble(1), 1e-6) // the style's own offset returns with the ring gone
        val cap = JSONArray(MapTypography.ringOffsetJson(true, listOf(0f, -0.2f)))
        val x = cap.getJSONArray(2).getJSONArray(1).getDouble(0)
        assertTrue(x in 0.3..0.9) // ems at 14 sp: radius plus gap is about 7 dp
        assertEquals("[\"step\",[\"zoom\"],\"left\",9,\"bottom\"]", MapTypography.ringAnchorJson())
    }
    @Test fun countriesShareOneSizeCurve() {
        val a = JSONArray(MapTypography.countrySizeJson())
        assertEquals("interpolate", a.getString(0))
        assertEquals(listOf(12.0, 16.0, 22.0), (0 until 3).map { a.getDouble(4 + it * 2) })
        MapTypography.COUNTRY_SP.forEach { assertTrue(it.second >= LabelPolicy.MIN_TEXT_SP) }
    }

    @Test fun citySortKeyIsQuantizedAndPaddingStepsDown() {
        val k = JSONArray(MapTypography.citySortKeyJson())
        assertEquals("step", k.getString(0))
        assertEquals(4, (0 until k.length()).count { it >= 2 && k.get(it) is Int && it % 2 == 0 }) // four bands, never per feature
        val p = JSONArray(MapTypography.cityPaddingJson(8f))
        assertEquals(8, p.getInt(2)); assertEquals(7, p.getInt(3)); assertEquals(2, p.getInt(4))
    }

    @Test fun aCountryNameUnderItsCitiesIsSmall() {
        val a = JSONArray(MapTypography.countryLateSizeJson())
        assertEquals(MapTypography.COUNTRY_LATE_FROM_ZOOM.toDouble(), a.getDouble(3), 0.0)
        MapTypography.COUNTRY_LATE_SP.forEach { assertTrue(it.second >= LabelPolicy.MIN_TEXT_SP) }
        assertTrue(MapTypography.COUNTRY_LATE_SP.last().second < MapTypography.COUNTRY_SP.last().second)
    }
}
