package app.vela.ui.place

import app.vela.core.data.google.parse.PhotoChip
import app.vela.core.data.google.parse.SearchPhotosParser
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MenuPlaceServesFoodTest {
    private val menuChip = PhotoChip(SearchPhotosParser.FILTER_MENU, "Menu", null, false)
    private val foodChip = PhotoChip(FOOD_TAB_TOKEN, "Food & drink", null, false)
    private val dishChip = PhotoChip("dish-token", "Noodles", null, true)

    @Test fun pharmacyWithMenuPhotoChipGetsNoTab() {
        assertFalse(menuPlaceServesFood("Pharmacy", null, listOf(menuChip, dishChip)))
        assertFalse(menuPlaceServesFood("Drug store", "SearchResult.TYPE_DRUGSTORE", listOf(menuChip)))
        assertFalse(menuPlaceServesFood("Pharmacy", null, null))
    }

    @Test fun restaurantKeepsTheTabWithOrWithoutChips() {
        assertTrue(menuPlaceServesFood("Restaurant", null, listOf(menuChip)))
        assertTrue(menuPlaceServesFood("Restaurant", null, null))
        assertTrue(menuPlaceServesFood("Restaurant", null, listOf(dishChip)))
    }

    @Test fun cafeWithTextMenuOnlyIsUnchanged() {
        assertTrue(menuPlaceServesFood("Cafe", null, emptyList()))
        assertTrue(menuPlaceServesFood("Coffee shop", "SearchResult.TYPE_CAFE", null))
        assertTrue(menuPlaceServesFood(null, null, null))
    }

    @Test fun supermarketFollowsGoogleChips() {
        assertFalse(menuPlaceServesFood("Supermarket", null, null))
        assertFalse(menuPlaceServesFood("Supermarket", null, listOf(dishChip)))
        assertTrue(menuPlaceServesFood("Supermarket", null, listOf(menuChip)))
        assertTrue(menuPlaceServesFood("Grocery store", null, listOf(foodChip)))
    }

    @Test fun foodAndDrinkChipCountsForAnyPlace() {
        assertTrue(menuPlaceServesFood("Gas station", null, listOf(foodChip)))
    }
}
