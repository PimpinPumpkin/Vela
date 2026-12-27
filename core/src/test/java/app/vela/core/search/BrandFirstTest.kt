package app.vela.core.search

import app.vela.core.config.Calibration
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Test

class BrandFirstTest {
    private var n = 0
    private fun place(name: String, category: String) = Place(id = "p${n++}", name = name, location = LatLng(38.54, -121.74), category = category)
    private fun order(query: String, places: List<Place>, c: Calibration = Calibration.DEFAULT) = BrandFirst.order(query, places, c).map { it.name }

    /** "starbucks" from Davis, nearest first (2026-12-27). */
    private val coffee = listOf(
        place("Mishka's Café", "Coffee shop"),
        place("Starbucks", "Coffee shop"),
        place("Starbucks Coffee Company", "Coffee shop"),
        place("Peet's Coffee", "Coffee shop"),
        place("Starbucks Coffee Company", "Coffee shop"),
        place("Starbucks Coffee Company", "Coffee shop"),
    )
    private val branches = listOf("Starbucks", "Starbucks Coffee Company", "Starbucks Coffee Company", "Starbucks Coffee Company")

    @Test fun `a chain's branches lead the places Google adds, each in the order they came`() {
        assertEquals(branches + listOf("Mishka's Café", "Peet's Coffee"), order("starbucks", coffee))
        assertEquals(branches + listOf("Mishka's Café", "Peet's Coffee"), order("Starbucks coffee", coffee))
    }

    @Test fun `words after the name are set aside`() {
        assertEquals(branches + listOf("Mishka's Café", "Peet's Coffee"), order("starbucks open now", coffee))
    }

    @Test fun `a name a letter or two off is the chain's`() {
        assertEquals(branches + listOf("Mishka's Café", "Peet's Coffee"), order("starbuks", coffee))
        // A short name is another name with one letter changed.
        val shops = listOf(place("Moss", "Clothing store")) + List(3) { place("Ross", "Clothing store") }
        assertEquals("Moss", order("moss", shops).first())
        assertEquals("Moss", order("mosss", shops).first())
    }

    @Test fun `a kind of place is left as it is`() {
        assertEquals(coffee.map { it.name }, order("coffee", coffee))
        assertEquals(coffee.map { it.name }, order("coffee shop open now", coffee))
        val pizza = listOf(
            place("Village Bakery", "Pizza restaurant"), place("Pizza Guys", "Pizza restaurant"),
            place("Pizza Guys", "Pizza delivery"), place("Pizza Guys", "Pizza restaurant"),
        )
        assertEquals(pizza.map { it.name }, order("pizza", pizza))
        val gas = listOf(place("Shell", "Gas station"), place("Arco", "Gas station"), place("Arco", "Gas station"), place("Arco", "Gas station"))
        assertEquals(gas.map { it.name }, order("gas station", gas))
        assertEquals(gas.map { it.name }, order("cheap gas", gas))
    }

    @Test fun `the dial off keeps the list`() {
        assertEquals(coffee.map { it.name }, order("starbucks", coffee, Calibration.DEFAULT.copy(tuning = mapOf("brandFirst" to 0.0))))
    }

    @Test fun `a list of only branches, and an empty one, stay`() {
        assertEquals(branches, order("starbucks", coffee.filter { it.name.startsWith("Starbucks") }))
        assertEquals(emptyList<String>(), order("starbucks", emptyList()))
    }
}
