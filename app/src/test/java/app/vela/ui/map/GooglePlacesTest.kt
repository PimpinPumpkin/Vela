package app.vela.ui.map

import app.vela.core.data.transit.Transitous
import app.vela.core.gtiles.GNameKind
import app.vela.core.gtiles.GPlace
import app.vela.core.gtiles.GPlaces
import app.vela.core.gtiles.GTileKey
import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The places off Google's tiles: their pins, their rectangle and what gives way to what. */
class GooglePlacesTest {
    private fun g(title: String, id: String?, kind: GNameKind = GNameKind.PLACE, look: String = "food", lat: Double = 10.0, lng: Double = 20.0, lines: List<String> = listOf(title)) =
        GPlace(kind, look, title, lines, listOf("\u98df"), lat, lng, id, 12136)

    @Test fun `every look has a pin, a name ink and a known kind`() {
        for (l in GPlaces.allLooks) {
            assertTrue(l, PlacePins.has(l))
            assertTrue(l, PlacePins.ink(l, dark = true).matches(Regex("#[0-9A-F]{6}")))
            // A sign of the icon font, of the phone's own font, the plain disc, or a drawing.
            val sign = PlacePins.signOf(l)
            assertTrue("$l has a drawing", sign > 0xff || PoiGlyphs.has(sign))
        }
        for (l in GPlaces.stationLooks) assertTrue(l, StationBadges.has(l))
        assertEquals(listOf("vela-dot-food", "vela-dot-park", "vela-dot-zoo", "vela-dot-atm", "vela-dot-bank", "", "", ""),
            listOf("bakery", "hiking", "zoo", "atm", "cash", "airport", "temple", "doctor").map(PlacePins::tileDot))
        assertEquals(listOf("park", "civic", "food", "transit", "civic"), listOf("beach", "shinto", "cafe", "airport", "emergency").map(PlacePins::kindOf))
    }

    @Test fun `a place opens by its id and draws as Google breaks it`() {
        val p = GooglePlaces.placeOf(g("Example International Airport", "0x1:0x2", look = "airport", lines = listOf("Example", "International", "Airport")))
        assertEquals(listOf("gt:0x1:0x2", "0x1:0x2", null), listOf(p.id, p.featureId, p.placeType))
        assertEquals("Example\nInternational\nAirport", p.mapLabel!!.text)
        assertEquals(12.136, GooglePlaces.markerOf(p)!!.prominence, 1e-9)
        assertEquals("CITY", GooglePlaces.placeOf(g("Davis", "0x3:0x4", GNameKind.CITY, "")).mapLabel!!.kind)
        assertTrue(GooglePlaceLayers.isPin(p.mapLabel!!))
        assertFalse("a car park is a badge", GooglePlaceLayers.isPin(GooglePlaces.placeOf(g("Lot", "0x5:0x6", look = "parking")).mapLabel!!))
    }

    @Test fun `an icon without text gets its name, a dot is neither pin nor name`() {
        val g = GPlace(GNameKind.PLACE, "music", "Great American Music Hall", emptyList(), emptyList(), 10.0, 20.0, "0x1:0x2", 19157)
        val p = GooglePlaces.placeOf(g); val dot = GooglePlaces.placeOf(g, GooglePlaces.DOT)
        assertEquals("Great American\nMusic Hall", p.mapLabel!!.text)
        assertTrue(GooglePlaceLayers.isPin(p.mapLabel!!)); assertFalse(GooglePlaceLayers.isPin(dot.mapLabel!!))
        assertEquals("it opens like the pin", p.featureId, dot.featureId)
    }

    @Test fun `the covered part is the tiles' rectangle, and holds only their own zoom`() {
        val tiles = (4..6).flatMap { x -> (7..8).map { GTileKey(12, x, it) } }.toSet()
        val b = GoogleAreasPlan.boxOf(tiles)
        assertEquals(listOf(4 / 4096.0, 7 / 4096.0, 7 / 4096.0, 9 / 4096.0), listOf(b.x0, b.y0, b.x1, b.y1))
        val s = GooglePlaces.Shown(12, b, tiles, emptyList())
        val at = LatLng(Math.toDegrees(kotlin.math.atan(kotlin.math.sinh(Math.PI * (1 - 2 * 8 / 4096.0)))), 5.5 / 4096 * 360 - 180)
        assertTrue(s.holds(at, 11.4)); assertFalse("the next level", s.holds(at, 12.0)); assertFalse(s.holds(LatLng(at.lat, at.lng + 1), 11.4))
    }

    @Test fun `the place shown from further out is placed first, and goes up last`() {
        fun m(title: String, from: Float) = checkNotNull(GooglePlaces.markerOf(GooglePlaces.placeOf(GPlace(GNameKind.PLACE, "food", title, listOf(title), emptyList(), 10.0, 20.0, title, 9000, from = from))))
        val order = GooglePlaceLayers.uploadOrder(listOf(m("near", 16f), m("far", 12f), m("mid", 14f)))
        assertEquals(listOf(0, 2, 1), order.map { it.index })
        assertTrue(GooglePlaceLayers.pinBand(12f, 9.0) < GooglePlaceLayers.pinBand(16f, 9.0))
    }

    @Test fun `places are drawn in three steps, never against their rank`() {
        val ranks = listOf(23392, 19846, 18692, 14655, 13186, 12409, 12136, 10859, 7051, 6998, 6510, 6197, 4050) // the common ones
        val keys = ranks.map { GooglePlaceLayers.sortBand(it / 1000.0) }
        assertEquals(keys.sorted(), keys)
        assertEquals(listOf(0.0, 1.0, 2.0), keys.distinct())
    }

    @Test fun `stations counted apart do not crowd the museums off the map`() {
        val all = (1..330).map { g("Station $it", "0x1:0x$it", GNameKind.STATION, "subway") } + (1..80).map { g("Museum $it", "0x2:0x$it", look = "museum") }
        val kept = GooglePlaces.capped(all)
        assertEquals(200, kept.count { it.kind == GNameKind.STATION }); assertEquals(80, kept.count { it.kind == GNameKind.PLACE })
    }

    @Test fun `the room for Google's places stays while it holds the screen`() {
        fun shown(z: Int, x: Int, y: Int): GooglePlaces.Shown {
            val view = setOf(GTileKey(z, x, y)); val wide = (x - 1..x + 1).flatMap { i -> (y - 1..y + 1).map { GTileKey(z, i, it) } }.toSet()
            return GooglePlaces.Shown(z, GoogleAreasPlan.boxOf(wide), wide, emptyList(), need = GoogleAreasPlan.boxOf(view))
        }
        val first = GooglePlaceLayers.room(null, shown(12, 100, 200))
        assertEquals("a screen to spare on each side", 96 / 4096.0, first.x0, 1e-12)
        assertTrue("a pan inside it", GooglePlaceLayers.room(first, shown(12, 103, 200)) === first)
        assertTrue("a zoom in", GooglePlaceLayers.room(first, shown(14, 401, 803)) === first)
        assertFalse("a pan out of it", GooglePlaceLayers.room(first, shown(12, 105, 200)) === first)
        assertFalse("a zoom out", GooglePlaceLayers.room(first, shown(8, 6, 12)) === first)
    }

    @Test fun `no name twice - Vela's station badge and the open place win`() {
        val station = GooglePlaces.placeOf(g("Powell St", "0x7:0x8", GNameKind.STATION, "subway"))
        val cafe = GooglePlaces.placeOf(g("Cafe", "0x9:0xa"))
        val list = listOf(station, cafe)
        val rail = Transitous.MapStop(name = "Powell Street", lat = 10.0005, lon = 20.0, modes = listOf("SUBWAY"))
        assertEquals(listOf(cafe), GooglePlaces.withoutDoubles(list, listOf(rail), null))
        assertEquals("a bus stop is no station", list, GooglePlaces.withoutDoubles(list, listOf(rail.copy(modes = listOf("BUS"))), null))
        assertEquals("the page may know it by another name", listOf(station), GooglePlaces.withoutDoubles(list, emptyList(), cafe.copy(id = "x", name = "The Cafe")))
    }

    @Test fun aStopBesideAStationWearsItsOperatorsMarks() {
        val row = "mark-rail+train+mark-underground"
        val marked = GooglePlaces.placeOf(g("King's Cross", "0x7:0x8", GNameKind.STATION, row))
        val plain = GooglePlaces.placeOf(g("Powell St", "0xb:0xc", GNameKind.STATION, "subway"))
        val near = Transitous.MapStop(name = "Near", lat = 10.0002, lon = 20.0, modes = listOf("SUBWAY"))
        val stops = listOf(near.copy(name = "Far", lat = 10.001), near, near.copy(name = "Bus", lat = 10.0, modes = listOf("BUS")))
        assertEquals("one stop, the nearest rail stop", listOf(null, row, null), StationBadges.rows(stops, listOf(marked)))
        assertEquals("a plain station leaves the badges", listOf(null, null, null), StationBadges.rows(stops, listOf(plain)))
    }

    @Test fun aStopTakesGooglesSignOfTheStationBesideIt() {
        fun station(look: String, pic: String) = GooglePlaces.placeOf(g("Powell St", "0xb:0xc", GNameKind.STATION, look)).let { it.copy(mapLabel = it.mapLabel!!.copy(pic = pic)) }
        val stop = listOf(Transitous.MapStop(name = "Near", lat = 10.0002, lon = 20.0, modes = listOf("SUBWAY")))
        assertEquals(listOf("subway"), StationBadges.worn(stop, listOf(station("subway", "sign-a")), signs = true).map { it?.look })
        assertEquals("not without the pictures", listOf(null), StationBadges.worn(stop, listOf(station("subway", "sign-a")), signs = false))
        assertEquals("a plain station has no sign", listOf(null), StationBadges.worn(stop, listOf(station("subway", "")), signs = true))
    }

    /** King's Cross as Google's tiles list it, the tube station first as in the zoom 16 tiles, beside the stop icons of Transitous. The tube station
     *  is 30 m from the railway's icon and 64 m from its own. */
    @Test fun eachStationAtAnInterchangeDressesItsOwnStop() {
        fun station(title: String, look: String, lat: Double, lng: Double, id: String) =
            GooglePlaces.placeOf(GPlace(GNameKind.STATION, look, title, emptyList(), emptyList(), lat, lng, id, 100))
        val places = listOf(
            station("King's Cross St. Pancras", "mark-underground", 51.53066, -0.12317, "0x1:0x1"),
            station("King's Cross", "mark-rail+train", 51.53160, -0.12360, "0x1:0x2"),
        )
        val stops = listOf(
            Transitous.MapStop(name = "London Kings Cross", lat = 51.530884, lon = -0.122926, modes = listOf("REGIONAL_RAIL", "BUS")),
            Transitous.MapStop(name = "King's Cross St. Pancras Underground Station", lat = 51.530450, lon = -0.122310, modes = listOf("SUBWAY")),
        )
        assertEquals(listOf("mark-rail+train", "mark-underground"), StationBadges.rows(stops, places))
        assertEquals("one stop for both: the nearer station of its kind", listOf("mark-rail+train"), StationBadges.rows(stops.take(1), places))
    }

    /** Measured on screenshots: the row of King's Cross at two zooms, of Penn Station at one. */
    @Test fun aRowOfStationMarksHasItsWidth() {
        assertEquals(103f, StationBadges.widthPx("mark-rail+train+mark-underground", 2), 1f)
        assertEquals(113f, StationBadges.widthPx("mark-rail+train+mark-underground", 3), 1.5f)
        assertEquals(96f, StationBadges.widthPx("train+mark-amtrak+mark-mta", 2), 1.5f)
        assertTrue(StationBadges.has("mark-jr+train+mark-tokyometro+mark-toei")); assertFalse(StationBadges.has("mark-rail+mark-nobody"))
    }
}
