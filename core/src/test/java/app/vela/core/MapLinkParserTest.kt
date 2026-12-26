package app.vela.core

import app.vela.core.data.MapLinkParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapLinkParserTest {

    @Test fun geoPoint() {
        val l = MapLinkParser.parse("geo:38.5449,-121.7405")!!
        assertEquals(38.5449, l.lat!!, 1e-6)
        assertEquals(-121.7405, l.lng!!, 1e-6)
        assertNull(l.query)
    }

    @Test fun geoZoomIsHonored() {
        val l = MapLinkParser.parse("geo:38.5449,-121.7405?z=17")!!
        assertEquals(17.0, l.zoom!!, 1e-6)
        // Junk/out-of-range zooms are dropped, never crash.
        assertNull(MapLinkParser.parse("geo:38.5449,-121.7405?z=potato")!!.zoom)
        assertNull(MapLinkParser.parse("geo:38.5449,-121.7405?z=99")!!.zoom)
        // Google web links carry it after the @coords.
        val g = MapLinkParser.parse("https://www.google.com/maps/place/Foo/@38.5,-121.7,15z")!!
        assertEquals(15.0, g.zoom!!, 1e-6)
    }

    @Test fun geoZeroWithQueryIsSearch() {
        val l = MapLinkParser.parse("geo:0,0?q=Temple%20Coffee")!!
        assertEquals("Temple Coffee", l.query)
        assertNull(l.lat)
    }

    @Test fun geoLabeledPoint() {
        val l = MapLinkParser.parse("geo:0,0?q=38.5,-121.7(Home)")!!
        assertEquals("Home", l.query)
        assertEquals(38.5, l.lat!!, 1e-6)
        assertEquals(-121.7, l.lng!!, 1e-6)
    }

    @Test fun geoNamedNearPoint() {
        val l = MapLinkParser.parse("geo:38.5,-121.7?q=Pier 39")!!
        assertEquals("Pier 39", l.query)
        assertEquals(38.5, l.lat!!, 1e-6)
    }

    /** The exact shape Vela's "Map pin (geo:)" share emits: a labeled point that
     *  also pins the coordinates — must round-trip back to name + coords. */
    @Test fun geoSelfShareRoundTrips() {
        val l = MapLinkParser.parse("geo:38.5449,-121.7405?q=38.5449,-121.7405(Temple%20Coffee)")!!
        assertEquals("Temple Coffee", l.query)
        assertEquals(38.5449, l.lat!!, 1e-6)
        assertEquals(-121.7405, l.lng!!, 1e-6)
    }

    /** The share link encodes the parentheses, so a mail app's tap target keeps the closing one,
     *  and it reads back as the same name and point (issue #1020). */
    @Test fun geoShareLinkEncodesItsParenthesesAndRoundTrips() {
        val link = MapLinkParser.geoShareLink(38.5449, -121.7405, "Temple Coffee (Downtown)")
        assertEquals("geo:38.5449,-121.7405?q=38.5449,-121.7405%28Temple%20Coffee%20%28Downtown%29%29", link)
        val l = MapLinkParser.parse(link)!!
        assertEquals("Temple Coffee (Downtown)", l.query)
        assertEquals(38.5449, l.lat!!, 1e-6)
        assertEquals("geo:38.5449,-121.7405?q=38.5449,-121.7405", MapLinkParser.geoShareLink(38.5449, -121.7405, " "))
    }

    /** A link sent before the fix, cut off at its ")" by the mail app, still names the place. */
    @Test fun geoLinkWithoutItsClosingParenthesisKeepsTheName() {
        val l = MapLinkParser.parse("geo:38.5449,-121.7405?q=38.5449,-121.7405(Temple%20Coffee")!!
        assertEquals("Temple Coffee", l.query)
        assertEquals(-121.7405, l.lng!!, 1e-6)
        assertTrue(l.pinned)
    }

    /** A point given with its own name is pinned; a name searched near a point is not. */
    @Test fun aLabeledPointIsPinnedAndANameNearAPointIsNot() {
        assertTrue(MapLinkParser.parse("geo:0,0?q=38.5449,-121.7405(Temple%20Coffee)")!!.pinned)
        assertTrue(MapLinkParser.parse(MapLinkParser.geoShareLink(38.5449, -121.7405, "Temple Coffee"))!!.pinned)
        assertFalse(MapLinkParser.parse("geo:38.5449,-121.7405?q=Temple%20Coffee")!!.pinned)
        assertFalse(MapLinkParser.parse("geo:38.5449,-121.7405?q=38.5449,-121.7405")!!.pinned)
        assertFalse(MapLinkParser.parse("geo:0,0?q=Temple%20Coffee")!!.pinned)
    }

    /** The share link Vela writes for a place with no Google id ("Name lat,lng" as the query)
     *  opens that point under that name. */
    @Test fun aNameThenItsPointIsPinned() {
        val l = MapLinkParser.parse("https://www.google.com/maps/search/?api=1&query=Temple%20Coffee%2038.5449%2C-121.7405")!!
        assertEquals("Temple Coffee", l.query)
        assertEquals(38.5449, l.lat!!, 1e-9)
        assertEquals(-121.7405, l.lng!!, 1e-9)
        assertTrue(l.pinned)
        // A name that ends in a number keeps it.
        val r = MapLinkParser.parse("https://www.google.com/maps/search/?api=1&query=Pier%2039%2037.8087%2C%20-122.4098")!!
        assertEquals("Pier 39", r.query)
        assertEquals(37.8087, r.lat!!, 1e-9)
        assertTrue(r.pinned)
        // An address with a ZIP code is still a search.
        val a = MapLinkParser.parse("https://www.google.com/maps/search/?api=1&query=1451%20W%20Covell%20Blvd%2C%20Davis%2C%20CA%2095616")!!
        assertEquals(null, a.lat)
        assertFalse(a.pinned)
    }

    /** That link's text pasted into the search box drops the pin, with or without a space. */
    @Test fun aPairWithALabelPastedIsACoordinate() {
        for (t in listOf("38.5449,-121.7405(Temple Coffee", "38.5449,-121.7405 (Temple Coffee)", "geo:38.5449,-121.7405(Temple Coffee)")) {
            val l = MapLinkParser.parseBareCoordinate(t)!!
            assertEquals(38.5449, l.lat!!, 1e-6)
        }
        assertNull(MapLinkParser.parseBareCoordinate("1451 W Covell Blvd (Davis)"))
    }

    /** A pair is one point in any spacing: after the comma, around it, spaces alone, or a mail
     *  app's no-break space, with or without a label (issue #1123). */
    @Test fun aPairInAnySpacingIsOnePoint() {
        val forms = listOf(
            "38.5449, -121.7405", "38.5449,  -121.7405", "38.5449 , -121.7405", " 38.5449 -121.7405 ",
            "38.5449   -121.7405", "38.5449, -121.7405", "38.5449 -121.7405", "38.5449\t-121.7405",
            "38.5449 -121.7405 (Temple Coffee)", "38.5449, -121.7405(Temple Coffee", "geo:38.5449 -121.7405",
        )
        for (t in forms) {
            val l = MapLinkParser.parseBareCoordinate(t)
            assertEquals(t, 38.5449, l?.lat ?: Double.NaN, 1e-9)
            assertEquals(t, -121.7405, l?.lng ?: Double.NaN, 1e-9)
        }
        assertEquals(48.8566 to 2.3522, MapLinkParser.pairOf("48.8566 2.3522"))
    }

    /** Text with two numbers in it stays a search. */
    @Test fun numbersThatAreNotAPairStayASearch() {
        val searches = listOf(
            "1451 W Covell Blvd 95616", "1451 W Covell Blvd, Davis, CA 95616", "route 9 12", "38 -121",
            "38.5449 -121.7405 100.5", "38.5449 -121.7405 Davis", "Davis 38.5449 -121.7405", "I-80 12.5",
            "38.5449 - 121.7405", "91.5 10.5", "45.5 190.5", "38.5449-121.7405",
        )
        for (t in searches) assertNull(t, MapLinkParser.parseBareCoordinate(t))
    }

    @Test fun aLinkWithASpacedPairOpensThePoint() {
        // A space after the comma, encoded, in the geo: point itself.
        MapLinkParser.parse("geo:38.5449,%20-121.7405")!!.let { assertEquals(-121.7405, it.lng!!, 1e-9); assertNull(it.query) }
        // The geo: point keeps its ";u=" accuracy.
        assertEquals(38.5449, MapLinkParser.parse("geo:38.5449,-121.7405;u=35")!!.lat!!, 1e-9)
        // A labeled q= with spaces, or a space alone between the halves.
        for (raw in listOf("geo:0,0?q=38.5449,%20-121.7405%20(Temple%20Coffee)", "geo:0,0?q=38.5449%20-121.7405(Temple%20Coffee)")) {
            val l = MapLinkParser.parse(raw)!!
            assertEquals(raw, "Temple Coffee", l.query)
            assertEquals(raw, 38.5449, l.lat!!, 1e-9)
            assertEquals(raw, -121.7405, l.lng!!, 1e-9)
        }
        // An address in q= is still searched.
        assertEquals("1451 W Covell Blvd 95616", MapLinkParser.parse("geo:0,0?q=1451%20W%20Covell%20Blvd%2095616")!!.query)
        // Web links: q=, /search/ and a directions destination.
        for (raw in listOf(
            "https://www.google.com/maps?q=38.5449+-121.7405",
            "https://www.google.com/maps/search/38.5449,+-121.7405",
            "https://maps.google.com/maps?ll=38.5449,%20-121.7405",
        )) {
            val l = MapLinkParser.parse(raw)!!
            assertNull(raw, l.query)
            assertEquals(raw, 38.5449, l.lat!!, 1e-9)
        }
        val trip = MapLinkParser.parse("https://www.google.com/maps/dir/?api=1&destination=38.5449%20-121.7405")!!
        assertTrue(trip.directions)
        assertNull(trip.query)
        assertEquals(-121.7405, trip.lng!!, 1e-9)
    }

    @Test fun mapsPlaceUrl() {
        val l = MapLinkParser.parse("https://www.google.com/maps/place/Temple+Coffee/@38.55,-121.74,15z")!!
        assertEquals("Temple Coffee", l.query)
        assertEquals(38.55, l.lat!!, 1e-6)
    }

    @Test fun mapsSearchUrl() {
        val l = MapLinkParser.parse("https://www.google.com/maps/search/coffee+davis")!!
        assertEquals("coffee davis", l.query)
    }

    @Test fun mapsQueryParam() {
        val l = MapLinkParser.parse("https://maps.google.com/?q=Sacramento")!!
        assertEquals("Sacramento", l.query)
    }

    @Test fun mapsCoordQueryIsPoint() {
        val l = MapLinkParser.parse("https://www.google.com/maps?q=38.5,-121.7")!!
        assertEquals(38.5, l.lat!!, 1e-6)
        assertNull(l.query)
    }

    @Test fun nonMapLinkIsNull() {
        assertNull(MapLinkParser.parse("https://example.com/foo"))
        assertNull(MapLinkParser.parse("geo:0,0"))
    }

    @Test fun hasTargetGate() {
        assertTrue(MapLinkParser.parse("geo:38.5,-121.7")!!.hasTarget)
    }

    @Test fun bareTypedCoordinates() {
        val ok = MapLinkParser.parseBareCoordinate("37.7749, -122.4194")!!
        assertEquals(37.7749, ok.lat!!, 1e-9)
        assertEquals(-122.4194, ok.lng!!, 1e-9)
        // geo: prefix works too
        assertEquals(31.7767, MapLinkParser.parseBareCoordinate("geo:31.7767,35.2274")!!.lat!!, 1e-9)
        // an address with numbers is NOT a coordinate
        assertNull(MapLinkParser.parseBareCoordinate("1451 W Covell Blvd, Davis"))
        // trailing text disqualifies (must be the whole string)
        assertNull(MapLinkParser.parseBareCoordinate("37.7, -122.4 area"))
        // out-of-range values are rejected
        assertNull(MapLinkParser.parseBareCoordinate("91.0, 10.0"))
        assertNull(MapLinkParser.parseBareCoordinate("47.0, 181.0"))
        // integers without a decimal point stay a search
        assertNull(MapLinkParser.parseBareCoordinate("5, 7"))
    }

    @Test fun `a place link with only a feature id keeps the id and says where its cell is`() {
        val l = MapLinkParser.parse("https://www.google.com/maps/place/Davis+Food+Co-op/data=!4m2!3m1!1s0x8085299a7b6c6f0b:0x9ab2c3d4e5f60718!18m1!1e1?utm_source=mstt_1")!!
        assertEquals("Davis Food Co-op", l.query)
        assertEquals("0x8085299a7b6c6f0b:0x9ab2c3d4e5f60718", l.featureId)
        assertNull(l.lat)
        val cell = MapLinkParser.featureCell(l.featureId)!!
        assertEquals(38.55, cell.lat, 0.05)
        assertEquals(-121.73, cell.lng, 0.05)
        assertNull(MapLinkParser.featureCell(null))
        assertNull(MapLinkParser.parse("https://www.google.com/maps/place/Davis+Ace+Hardware/@38.5449,-121.7405,17z")!!.featureId)
    }

    @Test fun `a Street View link from the web map opens the panorama, facing its way`() {
        val l = MapLinkParser.parse("https://www.google.com/maps/@38.5449,-121.7405,3a,75y,90.5h,90t/data=!3m6!1e1!3m4!1sAbCdEfGhIjKlMnOpQrStUv!2e0!7i16384!8i8192?entry=ttu")!!
        assertTrue(l.streetView)
        assertEquals(38.5449, l.lat!!, 1e-6)
        assertEquals(-121.7405, l.lng!!, 1e-6)
        assertEquals(90.5, l.heading!!, 1e-6)
        assertEquals("AbCdEfGhIjKlMnOpQrStUv", l.panoId)
        // The same place's map view is no Street View.
        assertEquals(false, MapLinkParser.parse("https://www.google.com/maps/@38.5449,-121.7405,17z")!!.streetView)
    }

    @Test fun `the documented pano action and the old layer=c link open it too`() {
        val a = MapLinkParser.parse("https://www.google.com/maps/@?api=1&map_action=pano&viewpoint=38.5449%2C-121.7405&heading=-45&pitch=10&fov=80")!!
        assertTrue(a.streetView)
        assertEquals(38.5449, a.lat!!, 1e-6)
        assertEquals(-45.0, a.heading!!, 1e-6)
        assertNull(a.panoId)
        val p = MapLinkParser.parse("https://www.google.com/maps/@?api=1&map_action=pano&pano=AbCdEfGhIjKlMnOpQrStUv")!!
        assertTrue(p.streetView)
        assertEquals("AbCdEfGhIjKlMnOpQrStUv", p.panoId)
        assertNull(p.lat)
        val c = MapLinkParser.parse("http://maps.google.com/maps?q=&layer=c&cbll=38.5449,-121.7405&cbp=12,210,0,0,0")!!
        assertTrue(c.streetView)
        assertEquals(-121.7405, c.lng!!, 1e-6)
        assertEquals(210.0, c.heading!!, 1e-6)
    }

    @Test fun `a directions link is never taken for Street View`() {
        val d = MapLinkParser.parse("https://www.google.com/maps/dir/?api=1&destination=38.5449,-121.7405")!!
        assertEquals(false, d.streetView)
        assertTrue(d.directions)
    }
}
