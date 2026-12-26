package app.vela.core.search

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CategoryRelevanceTest {
    private fun place(name: String, category: String?, fuelPrice: String? = null) =
        Place(id = name, name = name, location = LatLng(38.5449, -121.7405), category = category, fuelPrice = fuelPrice)

    // The near misses a "Gas station" reply carried, nearest first, ahead of the stations.
    private val reply = listOf(
        place("Acme Petroleum", "Oil & natural gas company"),
        place("Corner Mart", "Convenience store"),
        place("Delta Petroleum Corp", "Corporate office"),
        place("Brandx", "Gas station"),
        place("Brandy", "Petrol station"),
        place("Truck Plaza", "Truck stop"),
    )

    @Test fun `a fuel search keeps the stations and drops the near misses, in order`() {
        val kept = CategoryRelevance.refine("Gas station", reply).map { it.name }
        assertEquals(listOf("Brandx", "Brandy", "Truck Plaza"), kept)
    }

    @Test fun `the wording of the query does not matter`() {
        for (q in listOf("gas station", "Petrol station", " gas ", "Fuel", "gasoline")) {
            assertEquals(q, 3, CategoryRelevance.refine(q, reply).size)
        }
    }

    @Test fun `a live price makes a station whatever its category says`() {
        val priced = place("Mini Mart", "Convenience store", fuelPrice = "\$1.56/Regular")
        assertTrue(CategoryRelevance.isFuelStation(priced))
        assertEquals(listOf("Mini Mart"), CategoryRelevance.refine("Gas station", listOf(reply[0], priced)).map { it.name })
    }

    @Test fun `a word in the name never makes a station`() {
        assertFalse(CategoryRelevance.isFuelStation(place("Gas Station Pizza", "Pizza restaurant")))
        assertFalse(CategoryRelevance.isFuelStation(place("Petrol Heads Cafe", "Cafe")))
        assertFalse(CategoryRelevance.isFuelStation(place("Acme", "Petroleum product supplier")))
    }

    @Test fun `a reply with no station in it comes back as it came`() {
        val noStations = reply.take(3)
        assertEquals(noStations, CategoryRelevance.refine("Gas station", noStations))
        assertTrue(CategoryRelevance.refine("Gas station", emptyList()).isEmpty())
    }

    @Test fun `the fuel word of the other app languages counts`() {
        for (c in listOf("Station-service", "Tankstelle", "Gasolinera", "Distributore di benzina", "Stacja paliw",
            "Bensinstation", "Tankstation", "Posto de gasolina", "Заправка", "加油站", "ガソリンスタンド", "주유소", "תחנת דלק")) {
            assertTrue(c, CategoryRelevance.isFuelStation(place("X", c)))
        }
    }

    @Test fun `other searches are untouched`() {
        for (q in listOf("coffee", "Restaurants", "Shell", "pharmacy", "gas station pizza")) {
            assertEquals(q, reply, CategoryRelevance.refine(q, reply))
        }
    }
}
