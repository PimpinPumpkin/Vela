package app.vela.core.area

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A label resolves to the same-named area nearest the tap, whatever administrative level Google files it under, and never to a
 *  same-named place far away (look-alike names: a small town or district named like a famous city). */
class LabelTapLevelTest {
    private val hongKongCountry = Place(id = "g:hk", name = "Hong Kong", location = LatLng(22.32, 114.17), areaType = "country")
    private val singaporeCountry = Place(id = "g:sg", name = "Singapore", location = LatLng(1.35, 103.82), areaType = "country")
    private val tokyoRegion = Place(id = "g:tk", name = "Tokyo", location = LatLng(35.68, 139.69), areaType = "administrative_area_level_1")
    private val parisFrance = Place(id = "g:fr", name = "Paris", location = LatLng(48.8566, 2.3522), areaType = "locality")
    private val parisTexas = Place(id = "g:tx", name = "Paris", location = LatLng(33.66, -95.55), areaType = "locality")
    private val richmondDistrict = Place(id = "g:rd", name = "Richmond District", location = LatLng(37.78, -122.48), areaType = "neighborhood")
    private val richmondCity = Place(id = "g:rc", name = "Richmond", location = LatLng(37.936, -122.347), areaType = "locality")

    @Test fun cityLabelTakesACountryTypedRowOfThatName() {
        assertEquals(hongKongCountry, LabelTap.pick("city", "Hong Kong", LatLng(22.30, 114.16), listOf(hongKongCountry)))
        assertEquals(singaporeCountry, LabelTap.pick("city", "Singapore", LatLng(1.36, 103.80), listOf(singaporeCountry)))
    }

    @Test fun regionLabelTakesACityOrRegionRowOfThatName() {
        assertEquals(tokyoRegion, LabelTap.pick("state", "Tokyo", LatLng(35.7, 139.6), listOf(tokyoRegion)))
        assertEquals(parisFrance, LabelTap.pick("state", "Paris", LatLng(48.9, 2.4), listOf(parisFrance)))
    }

    @Test fun otherLevelRowStillNeedsTheNameAndTheReach() {
        // Same level family, different name: refused.
        assertNull(LabelTap.pick("city", "Macau", LatLng(22.30, 114.16), listOf(hongKongCountry)))
        // Same name, far beyond the city window: refused.
        assertNull(LabelTap.pick("city", "Hong Kong", LatLng(35.0, 139.0), listOf(hongKongCountry)))
    }

    @Test fun lookAlikeNameResolvesToTheNearerPlaceNotTheFamousOne() {
        val rows = listOf(parisFrance, parisTexas)
        assertEquals(parisTexas, LabelTap.pick("town", "Paris", LatLng(33.67, -95.56), rows))
        assertEquals(parisFrance, LabelTap.pick("town", "Paris", LatLng(48.85, 2.35), rows))
        // Only the famous city is in the reply and the tap is in Texas: nothing, so the sheet stays the label's own place.
        assertNull(LabelTap.pick("town", "Paris", LatLng(33.67, -95.56), listOf(parisFrance)))
    }

    @Test fun rowNamedWithTheAdministrativeWordIsTheSameCity() {
        val row = Place(id = "g:tc", name = "Taipei City", location = LatLng(25.04, 121.56))
        assertEquals("locality", LabelTap.pick("city", "Taipei", LatLng(25.05, 121.57), listOf(row))?.areaType)
        assertNull(LabelTap.pick("city", "Taipei", LatLng(25.05, 121.57), listOf(row.copy(name = "Taipei Zoo"))))
    }

    @Test fun untypedRowOfThatNameTakesTheLabelsKind() {
        val taipei = Place(id = "g:tp", name = "Taipei", location = LatLng(25.04, 121.56))
        assertEquals("locality", LabelTap.pick("city", "Taipei", LatLng(25.05, 121.55), listOf(taipei))?.areaType)
        // Far away or a business with an address and hours is still refused.
        assertNull(LabelTap.pick("city", "Taipei", LatLng(35.0, 139.0), listOf(taipei)))
        val shop = taipei.copy(category = "Restaurant", hours = listOf("Monday: 9 AM-5 PM"))
        assertNull(LabelTap.pick("city", "Taipei", LatLng(25.05, 121.55), listOf(shop)))
    }

    @Test fun neighborhoodLabelNeverTakesTheSameNamedCity() {
        // "Richmond" the district label is a neighborhood; the city of that name 20 km away is not its place.
        assertNull(LabelTap.pick("suburb", "Richmond", LatLng(37.78, -122.48), listOf(richmondCity)))
        assertEquals(richmondDistrict, LabelTap.pick("suburb", "Richmond", LatLng(37.78, -122.48), listOf(richmondCity, richmondDistrict.copy(name = "Richmond"))).let { it?.copy(name = "Richmond District") })
    }
}
