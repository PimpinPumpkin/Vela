package app.vela.core.inspect

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** sp-foodworld2-1201: the food-place gate (explicit list, not the map's icon grouping) and the business-name abbreviation table. */
class InspectFoodPlaceTest {
    private fun food(c: String?, type: String? = null) = InspectionFoodPlace.isFoodPlace(listOf(c), type)

    @Test fun realFoodPlacesPass() {
        val yes = listOf(
            "Bar", "Restaurant", "Italian restaurant", "Cafe", "Coffee shop", "Bagel shop", "Juice shop", "Dessert shop", "Candy store", "Chocolate shop",
            "Meal takeaway", "Meal delivery", "Caterer", "Catering service", "Hot dog stand", "Sports bar", "Wine bar", "Pub", "Bakery", "Fast food restaurant",
            "Food court", "Ice cream shop", "Delicatessen", "Butcher shop", "Grocery store", "Supermarket", "Food truck", "Pizza takeout", "Sushi restaurant",
            "Hotel restaurant", "Brewery", "Frozen yogurt shop", "Convenience store", "Donut shop",
        )
        for (c in yes) assertTrue(c, food(c))
    }

    @Test fun otherBusinessesAreNotFood() {
        val no = listOf(
            "Barber shop", "Hotel", "Motel", "Gas station", "Hardware store", "Pet food store", "Flea market", "Bank", "Pharmacy", "Car dealer",
            "Furniture store", "Airport lounge", "Food bank", "Law firm", "Dentist", "Tire shop", "Bar association", null, "",
        )
        for (c in no) assertFalse(c ?: "null", food(c))
    }

    @Test fun googleTypeTokenWinsOverWords() {
        assertTrue(food("Shop", "SearchResult.TYPE_RESTAURANT"))
        assertTrue(food(null, "SearchResult.TYPE_CAFE"))
        assertTrue(food("Pizza", "SearchResult.TYPE_MEAL_TAKEAWAY"))
        assertFalse(food("Hotel", "SearchResult.TYPE_LODGING"))
        assertFalse(food(null, "SearchResult.TYPE_PHARMACY"))
        assertFalse(food(null, null))
    }

    @Test fun aHotelCountsOnlyWhenTypedAsARestaurantOrBar() {
        assertFalse(food("Hotel"))
        assertTrue(food("Hotel bar"))
        assertTrue(food("Hotel restaurant"))
    }

    @Test fun abbreviatedBusinessNamesAreTheSameBusiness() {
        assertTrue(InspectionMatcher.sameBusiness("Primanti Bros.", "Primanti Brothers"))
        assertTrue(InspectionMatcher.sameBusiness("Smith & Sons Rest.", "Smith and Sons Restaurant"))
        assertTrue(InspectionMatcher.sameBusiness("Joe's Pizza Co", "Joes Pizza Company"))
        assertTrue(InspectionMatcher.sameBusiness("The Golden Dragon LLC", "Golden Dragon"))
        assertTrue(InspectionMatcher.sameBusiness("St. Louis Bread Incorporated", "Saint Louis Bread"))
        assertTrue(InspectionMatcher.sameBusiness("Luigi's Ristorante", "Luigis Restaurant"))
    }

    @Test fun theNameGuardStillRejectsADifferentBusinessAtTheSameAddress() {
        assertFalse(InspectionMatcher.sameBusiness("Primanti Bros", "Marcello Brothers"))
        val here = LatLng(40.4406, -79.9959)
        val list = listOf(Premises("Marcello Brothers Pizza", "46 18th St", 40.4406, -79.9959, "1"))
        assertNull(InspectionMatcher.match("Primanti Bros.", "46 18th St, Pittsburgh, PA", here, list))
        val same = listOf(Premises("Primanti Brothers", "46 18th St", 40.4406, -79.9959, "2"))
        assertNotNull(InspectionMatcher.match("Primanti Bros.", "46 18th St, Pittsburgh, PA", here, same))
        assertEquals("brothers", InspectionMatcher.NAME_ABBREV["bros"])
    }
}
