package app.vela.core.airport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AirportIdentityTest {
    private val keys = listOf("DFW", "CVG", "PIT", "MIA", "CLT", "MCO", "IAH", "HOU", "DEN", "LAS", "CHS").associateWith { "test-key-0123456789" }
    init { AirportKeys.read = { keys } }

    @Test fun `a named airport with the right category and place resolves`() {
        assertEquals("YVR", AirportIdentity.iataFor("Vancouver International Airport", "Airport", 49.19, -123.18))
        assertEquals("DUB", AirportIdentity.iataFor("Dublin Airport", "International airport", 53.43, -6.25))
        assertEquals("FRA", AirportIdentity.iataFor("Frankfurt Airport", "Airport", 50.04, 8.56))
        assertEquals("DTW", AirportIdentity.iataFor("Detroit Metropolitan Wayne County Airport", "Airport", 42.21, -83.35))
    }

    @Test fun `a bare map label with no category resolves only when it names an airport`() {
        assertEquals("SLC", AirportIdentity.iataFor("Salt Lake City International Airport", null, 40.79, -111.98))
        assertNull(AirportIdentity.iataFor("Salt Lake City", null, 40.79, -111.98))
    }

    @Test fun `the same name far from the airport is not it`() {
        assertNull(AirportIdentity.iataFor("Portland International Jetport Airport", "Airport", 43.64, -70.31))
        assertNull(AirportIdentity.iataFor("Victoria Airport", "Airport", 40.0, -100.0))
    }

    @Test fun `two airports of one city are told apart by place`() {
        assertEquals("YYZ", AirportIdentity.iataFor("Toronto Pearson International Airport", "Airport", 43.68, -79.62))
        assertEquals("YTZ", AirportIdentity.iataFor("Billy Bishop Toronto City Airport", "Airport", 43.63, -79.40))
    }

    @Test fun `hotels parking terminals and non airport categories are refused`() {
        assertNull(AirportIdentity.iataFor("Vancouver Airport Hotel", "Hotel", 49.19, -123.18))
        assertNull(AirportIdentity.iataFor("Vancouver International Airport Parking", "Parking lot", 49.19, -123.18))
        assertNull(AirportIdentity.iataFor("Vancouver International Airport Terminal", "Airport terminal", 49.19, -123.18))
        assertNull(AirportIdentity.iataFor("Vancouver International Airport", "Hotel", 49.19, -123.18))
        assertNull(AirportIdentity.iataFor("Vancouver Harbour Water Airport", "Airport", 49.19, -123.18))
    }

    @Test fun `an airport outside the registry is null`() {
        assertNull(AirportIdentity.iataFor("Phoenix Sky Harbor International Airport", "Airport", 33.43, -112.01))
        assertNull(AirportIdentity.iataFor(null, "Airport", 1.0, 1.0))
    }

    @Test fun `a registered code is normalized and an unknown one is refused`() {
        assertEquals("YVR", AirportIdentity.registered(" yvr "))
        assertNull(AirportIdentity.registered("PHX"))
        assertNull(AirportIdentity.registered(null))
    }

    @Test fun `sources get a name and a page`() {
        assertEquals("CATSA", AirportIdentity.sourceLabel("catsa-acsta.gc.ca"))
        assertEquals("https://www.catsa-acsta.gc.ca/en/airport/vancouver-international-airport", AirportIdentity.sourcePage("YVR", "catsa-acsta.gc.ca"))
        assertEquals("https://www.pdx.com", AirportIdentity.sourcePage("PDX", "pdx.com"))
        assertNull(AirportIdentity.sourcePage("YVR", "example.org"))
    }

    @Test fun `every registry airport has a reference entry`() {
        val registry = AirportAdapters.default().keys
        assertEquals(registry, AirportIdentity.ENTRIES.map { it.iata }.toSet())
    }
}
