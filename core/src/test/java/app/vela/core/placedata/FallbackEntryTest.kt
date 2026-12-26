package app.vela.core.placedata

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which opened places ask Apple and Bing when they are not a Google listing (SPEC 5.9). */
class FallbackEntryTest {
    private val sf = LatLng(37.7690, -122.4280)

    /** A map pin of the open places layer, seeded from its tile the way `VelaMapView` builds it. */
    private val overturePin = Place(
        id = "overture:930bb7a7-2015-4328-9513-b30fdd44ef7a", name = "Whole Foods Market", location = sf,
        category = "Grocery store", address = "2001 Market St, San Francisco, CA 94114", phone = "+14156265700",
    )

    @Test fun `a seeded open-data pin asks as it is`() {
        assertEquals(overturePin, FallbackEntry.subject(overturePin, overturePin.category))
        assertTrue(FallbackGate.allowed(offline = false, lowData = false, place = FallbackEntry.subject(overturePin)!!))
    }

    @Test fun `a Recents row of open data asks although its stored entry has no category`() {
        // SavedPlace keeps id, name, point and address only: the gate alone would refuse it.
        val recent = Place(id = overturePin.id, name = overturePin.name, location = sf, address = overturePin.address)
        assertFalse(FallbackGate.allowed(offline = false, lowData = false, place = recent))
        val s = FallbackEntry.subject(recent)
        assertNotNull(s)
        assertEquals(FallbackEntry.OPEN_DATA_KIND, s!!.category)
        assertEquals(recent.id, s.id) // the answer lands on the open sheet, which is found by id
        assertEquals(recent.address, s.address)
    }

    @Test fun `a basemap shop tap asks with its tile kind`() {
        val tap = Place(id = "poi:12345", name = "Gus's Community Market", location = sf)
        assertEquals("grocery", FallbackEntry.subject(tap, "grocery")?.category)
        assertNull(FallbackEntry.subject(tap, null)) // a bare label with no kind is not known to be a business
        assertNull(FallbackEntry.subject(tap, "  "))
    }

    @Test fun `pins, transit stops and place-name labels never ask`() {
        assertNull(FallbackEntry.subject(Place(id = "pin:37.7,-122.4", name = "Dropped pin", location = sf, category = "Pin")))
        assertNull(FallbackEntry.subject(overturePin, overturePin.category, transit = true))
        assertNull(FallbackEntry.subject(Place(id = "poi:1", name = "Mission District", location = sf), "neighbourhood"))
        assertNull(FallbackEntry.subject(Place(id = "poi:2", name = "Alcatraz Island", location = sf), "island"))
        assertNull(FallbackEntry.subject(Place(id = "poi:3", name = "", location = sf), "shop"))
    }

    @Test fun `a Google listing asks as it is and an unrelated id gets no invented kind`() {
        val listing = Place(id = "g:1", name = "Safeway", location = sf, featureId = "0x1:0x2")
        assertEquals(listing, FallbackEntry.subject(listing))
        assertNull(FallbackEntry.subject(Place(id = "addr:1", name = "2020 Market St", location = sf)))
    }

    @Test fun `Apple and Bing media stand in under No Google and for a place that is no Google listing`() {
        assertTrue(FallbackEntry.standsIn(googleOff = true, place = Place(id = "g:1", name = "A", location = sf, featureId = "0x1:0x2")))
        assertTrue(FallbackEntry.standsIn(googleOff = false, place = overturePin)) // Vela data, Google on, Google did not match
        assertFalse(FallbackEntry.standsIn(googleOff = false, place = overturePin.copy(featureId = "0x1:0x2")))
        assertFalse(FallbackEntry.standsIn(googleOff = false, place = overturePin.copy(placeId = "ChIJabc")))
    }

    @Test fun `Apple is asked with the name and the street line`() {
        assertEquals("Safeway 2020 Market St", appleQuery(Place("a", "Safeway", sf, address = "2020 Market St, San Francisco, CA 94114")))
        assertEquals("Key Food 2401 Broadway", appleQuery(Place("b", "Key Food", sf, address = "2401 Broadway, New York, NY 10025")))
        assertEquals("Cafe de Flore 172 Boulevard Saint-Germain", appleQuery(Place("c", "Cafe de Flore", sf, address = "172 Boulevard Saint-Germain, 75006 Paris")))
        // A street line with no house number, or no address at all, asks by name alone.
        assertEquals("Safeway", appleQuery(Place("d", "Safeway", sf, address = "Market St, San Francisco, CA")))
        assertEquals("Safeway", appleQuery(Place("e", "Safeway", sf)))
    }

    @Test fun `the street line rides in the one Apple request and costs no extra`() {
        val sent = java.util.Collections.synchronizedList(mutableListOf<String>())
        val http = PlaceHttp { req -> sent += req.url + " " + (req.jsonBody ?: req.formBody ?: ""); null }
        kotlinx.coroutines.runBlocking {
            fetchFallbackDetails(Place("f", "Souvla", sf, category = "Restaurant", address = "517 Hayes St, San Francisco, CA 94102"), http, 1500)
        }
        val apple = sent.filter { "apple.com" in it }
        assertEquals(1, apple.size)
        assertTrue(apple.single(), "\"q\":\"Souvla 517 Hayes St\"" in apple.single())
    }
}
