package app.vela.web

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which places the Search page's navigation is worth its requests for. */
class PopularNavRulesTest {
    private fun place(featureId: String? = "0x1:0x2", category: String? = "Grocery store", placeType: String? = null) =
        Place(id = "p", name = "Market", location = LatLng(37.77, -122.42), category = category, featureId = featureId, placeType = placeType)

    @Test fun visitableAreasWithACategoryAreAskedButAreasAndAddressesAreNot() {
        assertTrue(PageResourceRules.navWanted(place(placeType = "neighborhood", category = "Park")))
        assertTrue(PageResourceRules.navWanted(place(placeType = "sublocality", category = "Beach")))
        assertTrue(PageResourceRules.navWanted(place(placeType = "neighborhood", category = null))) // a park inside a neighborhood often carries only this token
        assertFalse(PageResourceRules.navWanted(place(placeType = "country", category = null)))
        assertFalse(PageResourceRules.navWanted(place(placeType = "street_address", category = "Park")))
    }

    @Test fun aHeldWeekIsAskedAgainOnlyForTheLiveBar() {
        val held = place().copy(popularTimes = app.vela.core.model.PopularTimes(emptyList()))
        assertFalse(PageResourceRules.navWanted(held))
        assertTrue(PageResourceRules.navWanted(held, wantLive = true))
    }

    @Test fun businessesGetTheNavigationOthersDoNot() {
        assertTrue(PageResourceRules.navWanted(place()))
        assertFalse(PageResourceRules.navWanted(place(placeType = "locality", category = null)))
        assertFalse(PageResourceRules.navWanted(place(featureId = null, category = null))) // a dropped pin
        assertFalse(PageResourceRules.navWanted(place(placeType = "SearchResult.TYPE_TRANSIT_STATION")))
    }
}
