package app.vela.core.area

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Review A1-1 points 5 (region gating), 6 (hotel score) and 7 (dateline box). */
class AreaReviewA1Test {
    private fun place(name: String, lat: Double, lng: Double) = Place(
        id = "g:$name", name = name, location = LatLng(lat, lng),
    )

    // Point 5: a region code is expanded only for its own country.
    @Test fun foreignRegionCodesStayUntouched() {
        val perth = place("Perth", -31.95, 115.86).copy(address = "Perth, WA, Australia")
        assertEquals("WA", AreaText.headerSubtitle(perth, AreaKind.CITY))
        val darwin = place("Darwin", -12.46, 130.84).copy(address = "Darwin, NT, Australia")
        assertEquals("NT", AreaText.headerSubtitle(darwin, AreaKind.CITY))
        val tijuana = place("Tijuana", 32.51, -117.03).copy(address = "Tijuana, BC, Mexico")
        assertEquals("BC", AreaText.headerSubtitle(tijuana, AreaKind.CITY))
        val milan = place("Milan", 45.46, 9.19).copy(address = "Milan, MI, Italy")
        assertEquals("MI", AreaText.headerSubtitle(milan, AreaKind.CITY))
    }

    @Test fun homeCountriesStillExpand() {
        val davis = place("Davis", 38.5449, -121.7405).copy(address = "Sacramento Valley, CA, USA")
        assertEquals("California", AreaText.headerSubtitle(davis, AreaKind.CITY))
        val dover = place("Dover", 39.16, -75.53).copy(address = "Dover, DE, U.S.A.")
        assertEquals("Delaware", AreaText.headerSubtitle(dover, AreaKind.CITY))
    }

    // Point 6: hotels without a review count keep rating order; bad counts never poison the sort.
    @Test fun unratedHotelsKeepRatingOrder() {
        val alpha = place("Alpha Motel", 38.54, -121.74).copy(rating = 2.0, reviewCount = null)
        val zebra = place("Zebra Resort", 38.55, -121.75).copy(rating = 4.9, reviewCount = null)
        val zero = place("Zero Inn", 38.56, -121.76).copy(rating = 3.5, reviewCount = 0)
        assertEquals(
            listOf("Zebra Resort", "Zero Inn", "Alpha Motel"),
            HotelParser.offers(listOf(alpha, zebra, zero)).map { it.name },
        )
    }

    @Test fun negativeReviewCountNeverNaN() {
        val low = place("Low Lodge", 38.54, -121.74).copy(rating = 2.0, reviewCount = -5)
        val high = place("High Hotel", 38.55, -121.75).copy(rating = 4.9, reviewCount = -2)
        assertFalse(HotelParser.score(4.9, -2).isNaN())
        assertEquals(
            listOf("High Hotel", "Low Lodge"),
            HotelParser.offers(listOf(low, high)).map { it.name },
        )
    }

    // Point 7: an area box reaching past +180 still keeps results just across the dateline.
    @Test fun datelineResultsStayInsideArea() {
        val fiji = LatLng(-18.0, 178.0)
        val center = place("Suva", -18.14, 178.44)
        val across = place("Lau Villa", -18.2, -179.5) // about 260 km east, across the line
        val sydney = place("Sydney Flat", -33.87, 151.21)
        assertTrue(AreaSearchWindow.inArea(center, fiji, AreaKind.COUNTRY))
        assertTrue(AreaSearchWindow.inArea(across, fiji, AreaKind.COUNTRY))
        assertFalse(AreaSearchWindow.inArea(sydney, fiji, AreaKind.COUNTRY))
    }

    @Test fun datelineWorksFromTheNegativeSide() {
        val center = LatLng(-18.0, -179.5)
        val across = place("West Villa", -18.1, 179.5)
        assertTrue(AreaSearchWindow.inArea(across, center, AreaKind.COUNTRY))
    }
}
