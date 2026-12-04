package app.vela.core.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchKindTest {
    @Test fun aChainIsAName() {
        assertTrue(SearchKind.isName("Safeway", listOf("Safeway", "Safeway", "Safeway Fuel Station", "Safeway Pharmacy")))
        assertTrue(SearchKind.isName("peet's coffee", listOf("Peet's Coffee", "Peet's Coffee")))
    }

    @Test fun aKindOfPlaceIsNot() {
        assertFalse(SearchKind.isName("pharmacy", listOf("CVS", "Davis Pharmacy", "Rite Aid", "Kaiser Pharmacy")))
        assertFalse(SearchKind.isName("food", listOf("Burgers and Brew", "Zia's Delicatessen", "Food Co-op")))
        assertFalse(SearchKind.isName("Restaurants", listOf("Restaurants Plus", "Restaurants R Us")))
    }

    @Test fun nothingFoundIsNotAName() {
        assertFalse(SearchKind.isName("Safeway", emptyList()))
    }

    @Test fun `a name keeps Google's order and a chain or a kind of place does not`() {
        fun list(vararg named: Pair<String, String>) = named.mapIndexed { i, (n, c) ->
            app.vela.core.model.Place(id = "p$i", name = n, category = c, location = app.vela.core.model.LatLng(38.5449, -121.7405))
        }
        assertTrue(SearchKind.keepsGoogleOrder("cafe de flore", list("Café de Flore" to "Coffee shop", "MyKeypers Flat" to "Apartment", "Café de Flore" to "Building")))
        assertTrue(SearchKind.keepsGoogleOrder("olive garden sacramento", list("Olive Garden Italian Restaurant" to "Italian restaurant", "Olive Garden Italian Restaurant" to "Italian restaurant")))
        assertTrue(SearchKind.keepsGoogleOrder("neptune oyster", list("Neptune Oyster" to "Seafood restaurant")))
        assertFalse(SearchKind.keepsGoogleOrder("starbucks", list("Starbucks" to "Coffee shop", "Starbucks" to "Coffee shop", "Starbucks" to "Coffee shop")))
        assertFalse(SearchKind.keepsGoogleOrder("pizza", list("Steve's Pizza" to "Pizza restaurant", "Village Pizza & Pints" to "Pizza restaurant")))
        assertFalse(SearchKind.keepsGoogleOrder("gas station", list("Chevron" to "Gas station", "Shell" to "Gas station")))
        assertFalse(SearchKind.keepsGoogleOrder("thai food", list("Sophia's Thai Kitchen" to "Thai restaurant", "Thai Canteen" to "Thai restaurant")))
    }

    @Test fun `a search names another place with near, in or around`() {
        assertEquals("pizza" to "sacramento", SearchKind.otherPlace("pizza near sacramento"))
        assertEquals("coffee" to "Davis, CA", SearchKind.otherPlace("coffee in Davis, CA"))
        assertEquals("tacos" to "95616", SearchKind.otherPlace("tacos around 95616"))
        // The caller checks that the place is a town or an address; a chain's name passes through.
        assertEquals("jack" to "the box", SearchKind.otherPlace("jack in the box"))
        assertNull(SearchKind.otherPlace("pizza near me"))
        assertNull(SearchKind.otherPlace("pizza"))
    }
}
