package app.vela.core

import app.vela.core.data.MapLinkParser
import app.vela.core.model.TravelMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Directions links other apps hand to a maps app (issue #632). */
class MapLinkDirectionsTest {

    /** What Vela shares has to be a link a messaging app will make tappable, and one Vela reads back
     *  as directions. It used to be a `geo:` URI: never linkified, and a point rather than a route. */
    @Test fun aSharedRouteIsAnHttpsLinkThatParsesBackAsDirections() {
        val url = MapLinkParser.directionsUrl(38.544907461782995, -121.74052355108655, TravelMode.DRIVE)
        assertTrue(url.startsWith("https://"))
        assertEquals("https://www.google.com/maps/dir/?api=1&destination=38.544907,-121.740524&travelmode=driving", url)
        val back = MapLinkParser.parse(url)!!
        assertTrue(back.directions)
        assertEquals(38.544907, back.lat!!, 1e-9)
        assertEquals(-121.740524, back.lng!!, 1e-9)
        assertEquals(TravelMode.DRIVE, back.mode)
        // The sender's own position is not in it.
        assertNull(back.origin)
    }

    @Test fun aSharedRouteCarriesTheModeOnScreen() {
        for ((mode, word) in listOf(TravelMode.WALK to "walking", TravelMode.BICYCLE to "bicycling", TravelMode.TRANSIT to "transit")) {
            val url = MapLinkParser.directionsUrl(38.5449, -121.7405, mode)
            assertTrue(url.endsWith("&travelmode=$word"))
            assertEquals(mode, MapLinkParser.parse(url)!!.mode)
        }
        assertFalse(MapLinkParser.directionsUrl(38.5449, -121.7405, null).contains("travelmode"))
    }

    /** The negative control: the old share parses, but as a pin, not as directions. */
    @Test fun theOldGeoShareWasNotDirections() {
        val old = "geo:38.544907461782995,-121.74052355108655?q=38.544907461782995,-121.74052355108655(Davis%20Food%20Co-op)"
        assertFalse(MapLinkParser.parse(old)!!.directions)
    }

    @Test fun telegramDirectionsButton() {
        // Telegram's LocationActivity.openDirections, with and without a known position.
        val l = MapLinkParser.parse("http://maps.google.com/maps?saddr=38.550000,-121.760000&daddr=38.544900,-121.740500")!!
        assertTrue(l.directions)
        assertEquals(38.5449, l.lat!!, 1e-6); assertEquals(-121.7405, l.lng!!, 1e-6)
        assertEquals(38.55, l.origin!!.lat!!, 1e-6)
        val noStart = MapLinkParser.parse("http://maps.google.com/maps?saddr=&daddr=38.544900,-121.740500")!!
        assertTrue(noStart.directions); assertNull(noStart.origin)
    }

    @Test fun classicFormTakesTheLastStopAndTheMode() {
        val l = MapLinkParser.parse("https://maps.google.com/maps?saddr=Current+Location&daddr=Davis,+CA+to:1451+W+Covell+Blvd,+Davis&dirflg=w")!!
        assertEquals("1451 W Covell Blvd, Davis", l.query)
        assertNull(l.origin)
        assertEquals(TravelMode.WALK, l.mode)
    }

    @Test fun mapsUrlsApi() {
        val l = MapLinkParser.parse("https://www.google.com/maps/dir/?api=1&origin=Sacramento&destination=1451%20W%20Covell%20Blvd%2C%20Davis&travelmode=bicycling")!!
        assertTrue(l.directions)
        assertEquals("1451 W Covell Blvd, Davis", l.query)
        assertEquals("Sacramento", l.origin!!.query)
        assertEquals(TravelMode.BICYCLE, l.mode)
        val coords = MapLinkParser.parse("https://www.google.com/maps/dir/?api=1&destination=38.5449,-121.7405")!!
        assertEquals(38.5449, coords.lat!!, 1e-6); assertNull(coords.origin); assertNull(coords.mode)
    }

    @Test fun pathForm() {
        val l = MapLinkParser.parse("https://www.google.com/maps/dir/Sacramento,+CA/Davis,+CA/@38.55,-121.6,11z/data=!4m2!4m1!3e0")!!
        assertTrue(l.directions)
        assertEquals("Davis, CA", l.query); assertEquals("Sacramento, CA", l.origin!!.query)
        val fromHere = MapLinkParser.parse("https://www.google.com/maps/dir//38.5449,-121.7405/")!!
        assertNull(fromHere.origin); assertEquals(38.5449, fromHere.lat!!, 1e-6)
    }

    @Test fun googleNavigationIntent() {
        val l = MapLinkParser.parse("google.navigation:q=2000+Sutter+Pl,+Davis,+CA&mode=w")!!
        assertTrue(l.directions)
        assertEquals("2000 Sutter Pl, Davis, CA", l.query)
        assertEquals(TravelMode.WALK, l.mode)
        val ll = MapLinkParser.parse("google.navigation:ll=38.5449,-121.7405")!!
        assertEquals(-121.7405, ll.lng!!, 1e-6)
    }

    @Test fun placeAndSearchLinksAreNotDirections() {
        assertFalse(MapLinkParser.parse("https://www.google.com/maps/place/Foo/@38.5,-121.7,15z")!!.directions)
        assertFalse(MapLinkParser.parse("https://www.google.com/maps/search/coffee")!!.directions)
        assertFalse(MapLinkParser.parse("geo:38.5449,-121.7405")!!.directions)
        // A directions link with no destination is not a target at all.
        assertNull(MapLinkParser.parse("https://www.google.com/maps/dir/?api=1&origin=Davis"))
    }

    @Test fun `a plus code in a classic link keeps its plus`() {
        // %2B is the code's own "+"; the "+" between words are spaces.
        val l = MapLinkParser.parse("https://maps.google.com/maps?daddr=849VCWC8%2BR9+Mountain+View")!!
        assertEquals("849VCWC8+R9 Mountain View", l.query)
        val chained = MapLinkParser.parse("https://maps.google.com/maps?saddr=Davis,+CA&daddr=Sacramento,+CA+to:849VCWC8%2BR9+Mountain+View")!!
        assertEquals("849VCWC8+R9 Mountain View", chained.query)
    }

    @Test fun `a planned trip keeps its stops and each place's own coordinate`() {
        // The desktop address bar's form: every place in the path, its coordinate in the blob.
        val l = MapLinkParser.parse(
            "https://www.google.com/maps/dir/Sacramento,+California/Davis,+California/San+Francisco,+California/" +
                "@38.2,-122.0,9z/am=t/data=!4m20!4m19" +
                "!1m5!1m1!1s0x809ac672b28397f9:0x921f6aaa74197fdb!2m2!1d-121.4943996!2d38.5815719" +
                "!1m5!1m1!1s0x808529999495543f:0xed7bb8fb4c8510c0!2m2!1d-121.7405167!2d38.5449065" +
                "!1m5!1m1!1s0x80859a6d00690021:0x4a501367f076adff!2m2!1d-122.4194155!2d37.7749295!3e0" +
                "?entry=ttu&g_ep=EgoyMDI2",
        )!!
        assertTrue(l.directions)
        assertEquals("San Francisco, California", l.query)
        assertEquals(37.7749295, l.lat!!, 1e-6); assertEquals(-122.4194155, l.lng!!, 1e-6)
        assertEquals("Sacramento, California", l.origin!!.query)
        assertEquals(38.5815719, l.origin!!.lat!!, 1e-6)
        assertEquals(1, l.stops.size)
        assertEquals("Davis, California", l.stops[0].query)
        assertEquals(38.5449065, l.stops[0].lat!!, 1e-6); assertEquals(-121.7405167, l.stops[0].lng!!, 1e-6)
        assertEquals(TravelMode.DRIVE, l.mode)
    }

    @Test fun `stops survive without a blob, and a blob that lists other places is ignored`() {
        val plain = MapLinkParser.parse("https://www.google.com/maps/dir/Sacramento/Davis/Vacaville/San+Francisco/")!!
        assertEquals(listOf("Davis", "Vacaville"), plain.stops.map { it.query })
        assertNull(plain.stops[0].lat); assertNull(plain.lat)
        // A blob with a place for each of the path's, the second one empty: the first gets its pin.
        val half = MapLinkParser.parse(
            "https://www.google.com/maps/dir/Sacramento/Davis/data=!4m8!4m7!1m5!1m1!1s0x1:0x2!2m2!1d-121.4944!2d38.5816!1m0!3e2",
        )!!
        assertEquals(38.5816, half.origin!!.lat!!, 1e-6)
        assertNull(half.lat)
        assertEquals(TravelMode.WALK, half.mode)
        // Two places in the path, one in the blob: which is which is unknown, so names only.
        val odd = MapLinkParser.parse("https://www.google.com/maps/dir/Sacramento/Davis/data=!4m7!4m6!1m5!1m1!1s0x1:0x2!2m2!1d-121.7405!2d38.5449")!!
        assertNull(odd.lat); assertNull(odd.origin!!.lat)
    }

    @Test fun `the blob's places are read in order, an empty one as none`() {
        val pins = MapLinkParser.dirPins("https://www.google.com/maps/dir/A/B/C/data=!4m14!4m13!1m5!1m1!1s0x1:0x2!2m2!1d-121.5!2d38.5!1m0!1m5!1m1!1s0x3:0x4!2m2!1d-122.4!2d37.7!3e0")
        assertEquals(3, pins.size)
        assertEquals(38.5, pins[0]!!.first, 1e-9); assertEquals(-121.5, pins[0]!!.second, 1e-9)
        assertNull(pins[1])
        assertEquals(37.7, pins[2]!!.first, 1e-9)
        assertTrue(MapLinkParser.dirPins("https://www.google.com/maps/dir/A/B/").isEmpty())
    }

    @Test fun `classic and Maps URLs links keep their stops too`() {
        val classic = MapLinkParser.parse("https://maps.google.com/maps?saddr=Sacramento&daddr=Davis,+CA+to:Vacaville+to:San+Francisco")!!
        assertEquals("San Francisco", classic.query)
        assertEquals(listOf("Davis, CA", "Vacaville"), classic.stops.map { it.query })
        val api = MapLinkParser.parse("https://www.google.com/maps/dir/?api=1&origin=Sacramento&destination=San+Francisco&waypoints=Davis%7C38.3566,-121.9877")!!
        assertEquals(2, api.stops.size)
        assertEquals("Davis", api.stops[0].query)
        assertEquals(38.3566, api.stops[1].lat!!, 1e-6)
    }

    @Test fun `a path of addresses keeps every stop by the address it carries`() {
        val l = MapLinkParser.parse(
            "https://www.google.com/maps/dir/1451+W+Covell+Blvd,+Davis,+CA+95616/" +
                "620+G+St,+Davis,+CA+95616/Woodland,+CA/Sacramento,+CA/@38.6,-121.6,10z",
        )!!
        assertTrue(l.directions)
        assertEquals("1451 W Covell Blvd, Davis, CA 95616", l.origin!!.query)
        assertEquals(listOf("620 G St, Davis, CA 95616", "Woodland, CA"), l.stops.map { it.query })
        assertTrue(l.stops.none { it.via })
        assertEquals("Sacramento, CA", l.query)
        // Each place shows by what the link calls it until it has been looked up.
        assertEquals(listOf("620 G St, Davis, CA 95616", "Woodland, CA"), l.stops.map { it.label })
    }

    @Test fun `a path with an empty start is a trip from here with its stops`() {
        val l = MapLinkParser.parse("https://www.google.com/maps/dir//Davis,+CA/Woodland,+CA/Sacramento,+CA/")!!
        assertNull(l.origin)
        assertEquals(listOf("Davis, CA", "Woodland, CA"), l.stops.map { it.query })
        assertEquals("Sacramento, CA", l.query)
    }

    @Test fun `Maps URLs waypoints split on a plain pipe, and a blank origin means here`() {
        val l = MapLinkParser.parse(
            "https://www.google.com/maps/dir/?api=1&origin=&destination=Sacramento,+CA" +
                "&waypoints=Davis,+CA|1451+W+Covell+Blvd,+Davis,+CA+95616|38.5449,-121.7405&travelmode=driving",
        )!!
        assertNull(l.origin)
        assertEquals(TravelMode.DRIVE, l.mode)
        assertEquals("Sacramento, CA", l.query)
        assertEquals(3, l.stops.size)
        assertEquals("Davis, CA", l.stops[0].query)
        assertEquals("1451 W Covell Blvd, Davis, CA 95616", l.stops[1].query)
        assertNull(l.stops[2].query)
        assertEquals(38.5449, l.stops[2].lat!!, 1e-6)
        // A coordinate with no name shows as the coordinate.
        assertEquals("38.54490, -121.74050", l.stops[2].label)
    }

    @Test fun `encoded Maps URLs waypoints keep their order and names`() {
        val l = MapLinkParser.parse(
            "https://www.google.com/maps/dir/?api=1&origin=Davis%2C%20CA&destination=Sacramento%2C%20CA" +
                "&waypoints=620%20G%20St%2C%20Davis%7CWoodland%2C%20CA",
        )!!
        assertEquals("Davis, CA", l.origin!!.query)
        assertEquals(listOf("620 G St, Davis", "Woodland, CA"), l.stops.map { it.query })
        assertEquals("Sacramento, CA", l.query)
    }

    @Test fun `a whole Maps address is a link, a sentence that mentions one is not`() {
        assertTrue(MapLinkParser.isMapsUrl("https://www.google.com/maps/dir/Sacramento/Davis/"))
        assertTrue(MapLinkParser.isMapsUrl("google.co.uk/maps/place/Big+Ben/@51.5007,-0.1246,17z"))
        assertTrue(MapLinkParser.isMapsUrl("https://maps.google.com/maps?saddr=A&daddr=B"))
        assertTrue(MapLinkParser.isMapsUrl("https://www.google.com/maps?q=coffee"))
        assertFalse(MapLinkParser.isMapsUrl("see https://www.google.com/maps/dir/Sacramento/Davis/"))
        assertFalse(MapLinkParser.isMapsUrl("https://www.google.com/search?q=maps"))
        assertFalse(MapLinkParser.isMapsUrl("google maps"))
    }

    @Test fun `points dragged onto the route come out as vias, in travel order`() {
        // The first place's block is 1m10 with one dragged point, the second 1m15 with two.
        val l = MapLinkParser.parse(
            "https://www.google.com/maps/dir/Sacramento/Davis/San+Francisco/@38.2,-122.0,9z/data=!4m34!4m33" +
                "!1m10!1m1!1s0x1:0x2!2m2!1d-121.4944!2d38.5816!3m4!1m2!1d-121.6!2d38.5!3s0x3:0x4" +
                "!1m15!1m1!1s0x5:0x6!2m2!1d-121.7405!2d38.5449!3m4!1m2!1d-121.9!2d38.4!3s0x7:0x8!3m4!1m2!1d-122.1!2d38.2!3s0x9:0xa" +
                "!1m5!1m1!1s0xb:0xc!2m2!1d-122.4194!2d37.7749!3e0",
        )!!
        assertEquals(38.5816, l.origin!!.lat!!, 1e-6)
        assertEquals(37.7749, l.lat!!, 1e-6)
        assertEquals(listOf(true, false, true, true), l.stops.map { it.via })
        assertEquals(38.5, l.stops[0].lat!!, 1e-9); assertEquals(-121.6, l.stops[0].lng!!, 1e-9)
        assertEquals("Davis", l.stops[1].query); assertEquals(38.5449, l.stops[1].lat!!, 1e-6)
        assertEquals(38.2, l.stops[3].lat!!, 1e-9)
        assertNull(l.stops[0].query)
    }

    @Test fun `a dragged point is never taken for the place's own coordinate`() {
        // A block with a dragged point and no coordinate of its own: the place keeps its name only.
        val blob = MapLinkParser.dirBlob("https://www.google.com/maps/dir/A/B/data=!4m10!4m9!1m4!3m4!1m2!1d-121.6!2d38.5!1m0!3e0")
        assertEquals(2, blob.size)
        assertNull(blob[0].pin)
        assertEquals(1, blob[0].vias.size)
        assertEquals(38.5, blob[0].vias[0].first, 1e-9)
        assertTrue(blob[1].vias.isEmpty())
    }

    @Test fun `a two place trip with a dragged point has no stops, only the via`() {
        val l = MapLinkParser.parse(
            "https://www.google.com/maps/dir/Sacramento/Davis/data=!4m19!4m18!1m10!1m1!1s0x1:0x2!2m2!1d-121.4944!2d38.5816!3m4!1m2!1d-121.6!2d38.62!3s0x3:0x4!1m5!1m1!1s0x5:0x6!2m2!1d-121.7405!2d38.5449!3e0",
        )!!
        assertEquals(1, l.stops.size)
        assertTrue(l.stops[0].via)
        assertEquals(38.62, l.stops[0].lat!!, 1e-9)
    }
}
