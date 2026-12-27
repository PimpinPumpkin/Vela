package app.vela.core.placedata

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.destinationPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaceMatcherTest {
    private fun cand(name: String, at: LatLng?, address: String? = null) =
        ParsedPlace(PlaceDataSource.BING, name, at, address)

    /** The ten Davis and Sacramento places the matcher was made with: (place, address as the app holds it,
     *  name and address Apple returned, meters between the app's point and Apple's). */
    private data class Row(val place: Place, val appleName: String, val appleAddress: String?, val meters: Double)
    private val rows = listOf(
        Row(Place("CA1", "Redrum Burger", LatLng(38.5403, -121.73886), address = "978 Olive Dr, Davis, CA 95616"), "Redrum Burger", "978 Olive Dr, Davis, CA 95616", 3.0),
        Row(Place("CA3", "Davis Food Co-op", LatLng(38.54931, -121.74002), address = "620 G St, Davis, CA 95616"), "Davis Food Co-op", "620 G St, Davis, CA 95616", 18.0),
        Row(Place("CA4", "UC Davis Medical Center", LatLng(38.55483, -121.45546), address = "4301 X St, Sacramento, CA 95817"), "UC Davis Medical Center", "4301 X St, Sacramento, CA 95817", 72.0),
        Row(Place("CA5", "Hyatt Regency Sacramento", LatLng(38.57745, -121.49094), address = "1209 L St, Sacramento, CA 95814"), "Hyatt Regency Sacramento", "1209 L St, Sacramento, CA 95814", 18.0),
        Row(Place("CA6", "Central Park (Davis)", LatLng(38.54512, -121.74461), address = "401 B St, Davis, CA 95616"), "Central Park", "401 B St, Davis, CA 95616", 122.0),
        Row(Place("CA7", "Davis Senior High School", LatLng(38.5583, -121.7502), address = "315 W 14th St, Davis, CA 95616"), "Davis Senior High School", "315 West 14th Street, Davis, CA 95616", 211.0),
        Row(Place("CA8", "Davis Amtrak Station", LatLng(38.54343, -121.73768)), "Davis Station", "Davis, CA", 25.0),
        Row(Place("CA9", "Rite Aid", LatLng(38.5464, -121.758), address = "655 Russell Blvd, Davis, CA 95616"), "Rite Aid", "655 Russell Blvd, Davis, CA 95616", 34.0),
        Row(Place("CA10", "Shell", LatLng(38.54083, -121.73801), address = "1010 Olive Dr, Davis, CA 95616"), "Shell", "1010 Olive Dr, Davis, CA 95616", 27.0),
    )

    @Test fun `the right entity is accepted for all research places`() {
        for (r in rows) {
            val c = cand(r.appleName, r.place.location.destinationPoint(r.meters, 0.0), r.appleAddress)
            val res = PlaceMatcher.evaluate(r.place, c)
            assertTrue("${r.place.name} should match", res.accepted)
            assertTrue(res.confidence in 0.6..1.0)
        }
    }

    @Test fun `exact name and address outranks a shortened name with only distance`() {
        val a = PlaceMatcher.evaluate(rows[1].place, cand("Davis Food Co-op", rows[1].place.location, "620 G St, Davis"))
        val b = PlaceMatcher.evaluate(rows[6].place, cand("Davis Station", rows[6].place.location.destinationPoint(25.0, 0.0)))
        assertTrue(a.confidence > 0.95)
        assertTrue(b.accepted && b.nameScore == 0.75 && b.confidence < a.confidence)
    }

    @Test fun `wrong entity 1 Bing first card is another branch of the same chain`() {
        // Bing's first card for the closed coffee shop at 231 E St: same name, a campus branch 1.5 km away.
        val res = PlaceMatcher.evaluate(Fixtures.peets, cand("Peet's Coffee", LatLng(38.542503, -121.759262), "232 Shields Ave, Davis, CA 95616"))
        assertFalse(res.accepted)
        assertEquals(1.0, res.nameScore, 0.0)
        assertTrue(res.distanceM!! > 1000)
    }

    @Test fun `wrong entity 2 a bike parking lot named after the station is not the station`() {
        val res = PlaceMatcher.evaluate(Fixtures.amtrak, cand("BikeLink : Davis Amtrak Station (North Parking)", LatLng(38.54375, -121.73687), "840 2nd St, Davis, CA 95616"))
        assertFalse(res.accepted)
        assertEquals(0.0, res.nameScore, 0.0)
    }

    @Test fun `wrong entity 3 same chain at another address in town`() {
        val rite = rows[7].place
        val other = cand("Rite Aid", rite.location.destinationPoint(1200.0, 90.0), "2020 Example Ave, Davis, CA 95616")
        assertFalse(PlaceMatcher.evaluate(rite, other).accepted)
        assertNull(PlaceMatcher.best(rite, listOf(other)))
    }

    @Test fun `distance limit is 75 m when no address is known`() {
        val p = Place("p", "Shell", LatLng(38.54083, -121.73801))
        assertTrue(PlaceMatcher.evaluate(p, cand("Shell", p.location.destinationPoint(74.0, 10.0))).accepted)
        assertFalse(PlaceMatcher.evaluate(p, cand("Shell", p.location.destinationPoint(80.0, 10.0))).accepted)
    }

    @Test fun `a matching address accepts a far point and a wrong address near the point does not`() {
        val p = rows[1].place
        assertTrue(PlaceMatcher.evaluate(p, cand("Davis Food Co-op", p.location.destinationPoint(400.0, 0.0), "620 G Street")).accepted)
        assertFalse(PlaceMatcher.evaluate(p, cand("Davis Food Co-op", p.location.destinationPoint(400.0, 0.0), "700 G St")).accepted)
    }

    @Test fun `best picks the matching candidate out of a list`() {
        val p = Fixtures.coop
        val list = listOf(
            cand("Davis Food Co-op Cafe", p.location, "620 G St"),
            cand("Davis Food Co-op", p.location.destinationPoint(20.0, 0.0), "620 G St, Davis"),
        )
        assertEquals("Davis Food Co-op", PlaceMatcher.best(p, list)!!.first.name)
    }

    @Test fun `names normalize across punctuation case accents and parentheses`() {
        assertEquals(PlaceMatcher.normalizeName("Peet\u2019s Coffee"), PlaceMatcher.normalizeName("PEET'S coffee (231 E St)"))
        assertEquals("caf\u00e9 du monde".let(PlaceMatcher::normalizeName), PlaceMatcher.normalizeName("Cafe du Monde"))
        assertEquals("ben and jerrys", PlaceMatcher.normalizeName("The Ben & Jerry's, Inc."))
    }

    @Test fun `street keys ignore suffix spelling units and city`() {
        assertEquals(PlaceMatcher.streetKey("1411 W Covell Blvd 114 B, Davis, CA"), PlaceMatcher.streetKey("1411 West Covell Boulevard"))
        assertNotNull(PlaceMatcher.streetKey("620 G St"))
        assertNull(PlaceMatcher.streetKey("Davis, CA"))
        assertFalse(PlaceMatcher.sameAddress("Davis, CA", "Davis, CA"))
    }

    @Test fun `the same street address in another city is not the place`() {
        val p = Place("p", "Starbucks", LatLng(39.80, -89.64), address = "100 Main St, Springfield, IL")
        val far = cand("Starbucks", LatLng(42.10, -72.59), "100 Main St, Springfield, MA")
        assertFalse(PlaceMatcher.evaluate(p, far).accepted)
        val near = cand("Starbucks", p.location.destinationPoint(300.0, 0.0), "100 Main St, Springfield, IL")
        assertTrue(PlaceMatcher.evaluate(p, near).accepted)
    }

    @Test fun `non Latin names match themselves and no longer collide on a shared digit`() {
        assertEquals(1.0, PlaceMatcher.nameScore("東京駅", "東京駅"), 0.0)
        assertEquals(0.0, PlaceMatcher.nameScore("セブンイレブン 1号店", "ローソン 1号店"), 0.0)
    }

    @Test fun `a suffix word that starts the street name does not end the key`() {
        assertFalse(PlaceMatcher.sameAddress("100 Highway 50", "100 Highway 99"))
        assertTrue(PlaceMatcher.sameAddress("100 Highway 50", "100 Hwy 50"))
        assertFalse(PlaceMatcher.sameAddress("123 St. Charles Ave", "123 St. Mary St"))
        assertTrue(PlaceMatcher.sameAddress("500 Court St", "500 Court Street"))
    }

    @Test fun `a candidate that repeats one word is not a shortened form`() {
        assertEquals(0.0, PlaceMatcher.nameScore("Pizza Hut Express", "Pizza Pizza"), 0.0)
    }
}
