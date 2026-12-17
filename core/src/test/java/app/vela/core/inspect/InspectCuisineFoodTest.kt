package app.vela.core.inspect

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Apple's level-3 category of most restaurants is a cuisine; the inspection row was skipped for them (measured 2026-12-06). */
class InspectCuisineFoodTest {
    private fun food(c: String?) = InspectionFoodPlace.isFoodPlace(listOf(c), null)

    @Test fun cuisineCategoriesAreFoodPlaces() {
        for (c in listOf("European Cuisine", "Asian Cuisine", "Middle Eastern Cuisine", "South Asian Cuisine")) assertTrue(c, food(c))
    }

    @Test fun aHotelAndOtherNonFoodStayOut() {
        for (c in listOf("Hotel", "Travel Accommodation", "Guest House", "Pharmacy")) assertFalse(c, food(c))
    }
}
