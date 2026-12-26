package app.vela.core.area

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Second-pass area fixes: Delaware typing, area-centered windows, header text. */
class AreaPass2Test {
    private val sacramento = LatLng(38.5816, -121.4944)
    private fun place(name: String, lat: Double, lng: Double) = Place(
        id = "g:$name", name = name, location = LatLng(lat, lng),
    )

    // Finding 5: the Delaware probe reply carries `us_state` with no category.
    @Test fun decodeDetectsUsStateToken() {
        // Captured tbm-map reply for "Delaware, United States" (finding 5 probe):
        // node[209] decodes to "Delaware, United States" + `us_state`.
        assertEquals(
            "us_state",
            AreaClassifier.decodePlaceType("ChdEZWxhd2FyZSwgVW5pdGVkIFN0YXRlc5IBCHVzX3N0YXRl4AEA"),
        )
    }

    @Test fun usStateClassifiesAsRegion() {
        assertEquals(AreaKind.REGION, AreaClassifier.classify("us_state", null))
        assertEquals(AreaKind.REGION, AreaClassifier.classify(null, "us_state"))
        val delaware = place("Delaware", 38.9108, -75.5277).copy(areaType = "us_state")
        assertEquals(AreaKind.REGION, AreaClassifier.classify(delaware))
        assertTrue(AreaClassifier.isArea(delaware))
    }

    // Finding 2: window and query naming by kind.
    @Test fun cityQueriesStayPlainRegionAndCountryNameTheArea() {
        val city = place("Davis", 38.5449, -121.7405)
        assertEquals("hotels", AreaSearchWindow.hotelQuery(city, AreaKind.CITY))
        assertEquals("tourist attractions", AreaSearchWindow.attractionQuery(city, AreaKind.CITY))
        val region = place("Sacramento County", 38.58, -121.49)
        assertEquals("hotels in Sacramento County", AreaSearchWindow.hotelQuery(region, AreaKind.REGION))
        assertEquals(
            "tourist attractions in Sacramento County",
            AreaSearchWindow.attractionQuery(region, AreaKind.REGION),
        )
        val country = place("Portugal", 39.5, -8.0)
        assertEquals("hotels in Portugal", AreaSearchWindow.hotelQuery(country, AreaKind.COUNTRY))
    }

    @Test fun windowGrowsWithKind() {
        assertEquals(60_000.0, AreaSearchWindow.spanMeters(AreaKind.CITY), 0.001)
        assertEquals(500_000.0, AreaSearchWindow.spanMeters(AreaKind.REGION), 0.001)
        assertEquals(1_400_000.0, AreaSearchWindow.spanMeters(AreaKind.COUNTRY), 0.001)
        assertTrue(AreaSearchWindow.spanMeters(AreaKind.COUNTRY) > AreaSearchWindow.spanMeters(AreaKind.REGION))
    }

    @Test fun resultSixtyKmOutsideCityBoxIsDropped() {
        val center = LatLng(38.5449, -121.7405)
        val near = place("Downtown Hotel", 38.60, -121.74) // about 6 km out: kept
        val far = place("Far Resort", 39.14, -121.74) // about 66 km out: dropped
        assertTrue(AreaSearchWindow.inArea(near, center, AreaKind.CITY))
        assertFalse(AreaSearchWindow.inArea(far, center, AreaKind.CITY))
        assertEquals(listOf(near), AreaSearchWindow.filter(listOf(near, far), center, AreaKind.CITY))
    }

    @Test fun regionBoxKeepsInStateDropsFarCountry() {
        val center = LatLng(38.58, -121.49)
        val inState = place("Lake Hotel", 39.0, -120.0)
        val far = place("Distant Tower", 40.7, -74.0)
        assertEquals(listOf(inState), AreaSearchWindow.filter(listOf(inState, far), center, AreaKind.REGION))
    }

    // Finding 8: header subtitle and region line.
    @Test fun citySubtitleSpellsOutTheRegion() {
        val city = place("Abbotsford", 49.05, -122.30)
            .copy(address = "Fraser Valley, BC, Canada")
        assertEquals("British Columbia", AreaText.headerSubtitle(city, AreaKind.CITY))
        assertEquals("Fraser Valley, BC", AreaText.regionLineFor(city))
    }

    @Test fun davisSubtitleAndRegion() {
        val city = place("Davis", 38.5449, -121.7405)
            .copy(address = "Sacramento Valley, CA, United States")
        assertEquals("California", AreaText.headerSubtitle(city, AreaKind.CITY))
        assertEquals("Sacramento Valley, CA", AreaText.regionLineFor(city))
    }

    @Test fun countryHasNoSubtitleRegionDropsCountry() {
        val country = place("Portugal", 39.5, -8.0).copy(address = "Portugal")
        assertNull(AreaText.headerSubtitle(country, AreaKind.COUNTRY))
        assertEquals("Portugal", AreaText.regionLineFor(country))
        val short = place("Davis", 38.5449, -121.7405).copy(address = "Davis, CA")
        assertNull(AreaText.headerSubtitle(short, AreaKind.CITY))
        assertEquals("Davis, CA", AreaText.regionLineFor(short))
    }

    // Finding 12: count abbreviation.
    @Test fun countsAbbreviateOverOneThousand() {
        assertEquals("999", AreaText.countShort(999))
        assertEquals("3.2K", AreaText.countShort(3206))
        assertEquals("6.6K", AreaText.countShort(6606))
        assertEquals("39K", AreaText.countShort(38978))
    }

    // Finding 10: price date words.
    @Test fun priceRangeNamesMonthOnce() {
        assertEquals("Dec 6" to "7", AreaText.priceRangeWords("2026-12-06", "2026-12-07"))
        assertEquals("Dec 30" to "Jan 2", AreaText.priceRangeWords("2026-12-30", "2027-01-02"))
        assertNull(AreaText.priceRangeWords("soon", "2026-12-07"))
        assertNull(AreaText.priceRangeWords(null, "2026-12-07"))
    }

    // Finding 3: hotel order (priced first, rating weighted by reviews).
    @Test fun hotelsOrderPricedFirstThenWeightedRating() {
        val priced = place("Priced Inn", 38.54, -121.74)
            .copy(rating = 4.2, reviewCount = 300, hotelPriceText = "CA$97")
        val rich = place("Grand Unpriced", 38.55, -121.75)
            .copy(rating = 4.8, reviewCount = 5000)
        val modest = place("Motel Unpriced", 38.56, -121.76)
            .copy(rating = 4.8, reviewCount = 50)
        val ordered = HotelParser.offers(listOf(modest, rich, priced)).map { it.name }
        assertEquals(listOf("Priced Inn", "Grand Unpriced", "Motel Unpriced"), ordered)
    }
}
