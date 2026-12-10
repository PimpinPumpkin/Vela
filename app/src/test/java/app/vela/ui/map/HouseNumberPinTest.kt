package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Test

/** A tapped house number keeps its own number, whatever the reverse geocode answers. The geocode
 *  places here are what `RevealParser` makes of recorded Google replies. */
class HouseNumberPinTest {
    private val at = LatLng(37.788, -122.401)

    private fun tap(number: String, geo: Place?, tileStreet: String? = null): Place =
        HouseNumberPin.of(Place(id = "addr:$number@${at.lat},${at.lng}", name = number, location = at), number, geo, tileStreet)

    private fun geo(name: String, address: String?) = Place(id = "pin:${at.lat},${at.lng}", name = name, location = at, address = address)

    private fun assertPin(name: String, address: String, pin: Place) {
        assertEquals(name, pin.name)
        assertEquals(address, pin.address)
    }

    @Test fun noAnswerKeepsTheNumberAlone() {
        assertPin("57", "57", tap("57", null))
    }

    @Test fun aStreetAddressGivesItsStreetToTheTappedNumber() {
        val google = geo("55 New Montgomery St", "55 New Montgomery St, San Francisco, CA 94105")
        assertPin("57 New Montgomery St", "57 New Montgomery St, San Francisco, CA 94105", tap("57", google))
        // The map's road agrees (Street and St fold together): the geocode's spelling stays.
        assertPin("57 New Montgomery St", "57 New Montgomery St, San Francisco, CA 94105", tap("57", google, "New Montgomery Street"))
        // Around a corner the map's road wins, and the geocode keeps the town.
        assertPin("2 Market Street", "2 Market Street, San Francisco, CA 94105", tap("2", google, "Market Street"))
        // The geocode found the tapped house itself: its street stands.
        assertPin("55 New Montgomery St", "55 New Montgomery St, San Francisco, CA 94105", tap("55", google, "Market Street"))
    }

    @Test fun aRangeLosesItsNumbers() {
        val google = geo("501-555 Antioch Dr", "501-555 Antioch Dr, Davis, CA 95616")
        assertPin("520 Antioch Dr", "520 Antioch Dr, Davis, CA 95616", tap("520", google))
    }

    @Test fun aLandmarkWithoutAStreetLendsOnlyItsTown() {
        val google = geo("Big Ben", "London SW1A 2JR, UK")
        assertPin("1 Bridge Street", "1 Bridge Street, London SW1A 2JR, UK", tap("1", google, "Bridge Street"))
        assertPin("1", "1", tap("1", google))
    }

    @Test fun aNominatimAnswerReadsAsBefore() {
        val osm = geo("1451 West Covell Boulevard", "1451 West Covell Boulevard, Davis, California 95616")
        assertPin("1455 West Covell Boulevard", "1455 West Covell Boulevard, Davis, California 95616", tap("1455", osm))
    }
}
