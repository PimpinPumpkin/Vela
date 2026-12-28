package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/** The filter sheet's picks: price per person off the row's own text, cuisines off the results, and all of them together. */
class FilterChoiceTest {
    private fun place(id: String, price: String? = null, level: Int? = null, category: String? = null, rating: Double? = null, reviews: Int? = null, open: Boolean? = null) =
        Place(id = id, name = id, location = LatLng(38.5, -121.7), priceText = price, priceLevel = level, category = category, rating = rating, reviewCount = reviews, openNow = open)

    @After fun reset() { ResultFilters.choice = FilterChoice() }

    @Test fun priceTextIsReadAsARange() {
        assertEquals(10..20, PriceFilter.range("$10\u201320", 2))
        assertEquals(100..Int.MAX_VALUE, PriceFilter.range("$100+", 4))
        assertEquals(1000..2000, PriceFilter.range("\u00a51,000\u20132,000", 1))
        assertEquals(10..25, PriceFilter.range("$$", 2))
        assertNull(PriceFilter.range(null, null))
    }

    @Test fun theUnitFollowsTheCurrency() {
        assertEquals(1, PriceFilter.unit(listOf(place("a", "$10\u201320"), place("b", "$20\u201330"))))
        assertEquals(10, PriceFilter.unit(listOf(place("a", "\u00a51,000\u20132,000"))))
        assertEquals("$1\u2013$100+", PriceFilter.label(FilterChoice(), "$", 1))
        assertEquals("\u00a550\u2013\u00a5500", PriceFilter.label(FilterChoice(priceLo = 5, priceHi = 50), "\u00a5", 10))
    }

    @Test fun aPriceOverlapsTheSliderOrDrops() {
        val c = FilterChoice(priceLo = 15, priceHi = 30)
        assertTrue(PriceFilter.passes(place("a", "$10\u201320"), c, 1))
        assertFalse(PriceFilter.passes(place("b", "$50\u2013100"), c, 1))
        assertFalse(PriceFilter.passes(place("c"), c, 1))
    }

    @Test fun cuisinesComeFromTheResultsOfAFoodSearch() {
        val rows = listOf(place("a", category = "Hamburger restaurant"), place("b", category = "Pizza"), place("c", category = "Pizza"), place("d", category = "Restaurant"))
        assertEquals(listOf("Pizza", "Hamburger"), cuisineOptions("Restaurants", rows))
        assertEquals(emptyList<String>(), cuisineOptions("coffee", rows))
    }

    @Test fun picksStackAndSort() {
        val rows = listOf(place("a", rating = 4.1, reviews = 300, open = true), place("b", rating = 4.8, reviews = 900, open = true), place("c", rating = 4.9, reviews = 50, open = true), place("d", rating = 4.7, reviews = 900, open = false))
        ResultFilters.choice = FilterChoice(sort = 1, minRating = 4.0, minReviews = 200, openOnly = true)
        assertEquals(listOf("b", "a"), ResultFilters.apply(rows, LocalDateTime.of(2026, 12, 22, 12, 0)).map { it.id })
        ResultFilters.choice = FilterChoice()
        assertEquals(rows, ResultFilters.apply(rows, LocalDateTime.of(2026, 12, 22, 12, 0)))
    }
}
