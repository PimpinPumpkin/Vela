package app.vela.core.area

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A tapped place-name label opens the Google row of the label's kind; rows are from real replies
 *  (the type token is what `AreaClassifier.decodePlaceType` read out of node 209). */
class LabelTapTest {
    private val juba = Place(id = "g:juba", name = "Juba", location = LatLng(4.8539, 31.5825), areaType = "locality")
    private val southSudan = Place(id = "g:ss", name = "South Sudan", location = LatLng(6.8770, 31.3070), areaType = "country")
    private val texas = Place(id = "g:tx", name = "Texas", location = LatLng(31.9686, -99.9018), areaType = "us_state")
    private val victoria = Place(id = "g:lv", name = "Lake Victoria", location = LatLng(-0.7558, 33.4384), category = "Lake", areaType = "lake")
    private val jubaShop = Place(id = "g:shop", name = "Juba", location = LatLng(4.85, 31.58), category = "Restaurant",
        address = "Airport Rd 12, Juba", hours = listOf("Monday: 9 AM-5 PM"))

    @Test fun classesMapToKinds() {
        assertEquals(AreaKind.CITY, LabelTap.kindFor("city"))
        assertEquals(AreaKind.CITY, LabelTap.kindFor("village"))
        assertEquals(AreaKind.REGION, LabelTap.kindFor("state"))
        assertEquals(AreaKind.COUNTRY, LabelTap.kindFor("country"))
        assertEquals(AreaKind.NEIGHBORHOOD, LabelTap.kindFor("suburb"))
        assertEquals(AreaKind.CONTINENT, LabelTap.kindFor("continent"))
        assertNull(LabelTap.kindFor("restaurant"))
        assertTrue(LabelTap.isNameLabel("island") && LabelTap.isNameLabel("lake"))
        assertTrue(!LabelTap.isNameLabel("bus_stop") && !LabelTap.isNameLabel(null))
    }

    @Test fun cityLabelTakesTheCityNotTheShopOfThatName() {
        // The label point sat 1.7 km from Google's center, past the old 1.5 km business cap.
        val at = LatLng(4.8689, 31.5925)
        assertEquals(juba, LabelTap.pick("city", "Juba", at, listOf(jubaShop, juba)))
    }

    @Test fun countryLabelReachesFarCenter() {
        // Google's center for the country is about 200 km from where the label is drawn.
        assertEquals(southSudan, LabelTap.pick("country", "South Sudan", LatLng(7.0, 29.4), listOf(southSudan)))
    }

    @Test fun stateLabelNeedsARegionRow() {
        assertEquals(texas, LabelTap.pick("state", "Texas", LatLng(31.2, -99.3), listOf(texas)))
        val shop = jubaShop.copy(name = "Texas")
        assertNull(LabelTap.pick("state", "Texas", LatLng(31.2, -99.3), listOf(shop)))
    }

    @Test fun nearestOfSameNamedAreasWins() {
        val far = juba.copy(id = "g:far", location = LatLng(-20.0, 50.0))
        assertEquals(juba, LabelTap.pick("town", "Juba", LatLng(4.85, 31.58), listOf(far, juba)))
        assertEquals(far, LabelTap.pick("town", "Juba", LatLng(-20.1, 50.1), listOf(juba, far)))
    }

    @Test fun rowOfTheWrongKindOrFarAwayIsRefused() {
        assertNull(LabelTap.pick("city", "Juba", LatLng(4.85, 31.58), listOf(jubaShop)))
        assertNull(LabelTap.pick("city", "Juba", LatLng(4.85, 31.58), listOf(southSudan.copy(name = "Juba"))))
        // The same name 1,000 km away is another place (a town label never reaches past the city window).
        assertNull(LabelTap.pick("city", "Juba", LatLng(15.0, 31.58), listOf(juba)))
        assertNull(LabelTap.pick("city", "Juba", LatLng(4.85, 31.58), emptyList()))
    }

    @Test fun waterLabelTakesANonBusinessRowOfThatName() {
        assertEquals(victoria, LabelTap.pick("lake", "Lake Victoria", LatLng(-1.0, 33.0), listOf(victoria)))
        assertNull(LabelTap.pick("lake", "Lake Victoria", LatLng(-1.0, 33.0), listOf(victoria.copy(hours = listOf("Monday: 9 AM-5 PM")))))
    }

    @Test fun islandRowWithAZipInItsAddressStillCounts() {
        val island = Place(id = "g:ri", name = "Roosevelt Island", location = LatLng(40.7605, -73.9510), category = "Island",
            address = "New York, NY 10044", areaType = "island")
        assertEquals(island, LabelTap.pick("island", "Roosevelt Island", LatLng(40.762, -73.949), listOf(island)))
        assertNull(LabelTap.pick("island", "Roosevelt Island", LatLng(40.762, -73.949), listOf(island.copy(category = "Restaurant"))))
    }

    @Test fun notALabelClassPicksNothing() {
        assertNull(LabelTap.pick("restaurant", "Juba", LatLng(4.85, 31.58), listOf(juba)))
    }

    @Test fun windowIsSizedByClass() {
        assertEquals(60_000.0, LabelTap.spanMeters("city"), 0.0)
        assertEquals(1_400_000.0, LabelTap.spanMeters("country"), 0.0)
        assertEquals(10_000.0, LabelTap.spanMeters("suburb"), 0.0)
        assertEquals("locality", LabelTap.typeToken(AreaKind.CITY))
        assertNull(LabelTap.typeToken(AreaKind.OTHER))
    }
}
