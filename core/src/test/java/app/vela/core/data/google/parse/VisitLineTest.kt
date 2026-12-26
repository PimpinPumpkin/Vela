package app.vela.core.data.google.parse

import app.vela.core.model.Review
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** When the visit was, and the meal and price of the line under the stars, from a real reply with names and texts taken out. */
class VisitLineTest {
    private fun fixture(name: String) = javaClass.getResource("/google/reviews/$name")!!.readText()
    private fun search(name: String) = SearchReviewParser.parse(fixture(name))!!.reviews

    @Test fun `Google's visit line comes as it writes it`() {
        assertEquals(listOf("Visited in December", "Visited in December"), search("search_fr_cafe_en.txt").map { it.visitedText })
    }

    @Test fun `the price and the meal are told apart by Google's question`() {
        val r = search("search_fr_cafe_en.txt").first()
        assertEquals(r.visitDetails.toSet(), setOfNotNull(r.visitPrice, r.visitMeal))
        assertEquals(true, r.visitPrice!!.contains('\u20ac'))
        val french = search("search_fr_restaurant.txt").single()
        assertEquals("20\u201330\u00a0\u20ac", french.visitPrice)
        assertNull(french.visitMeal)
        val meal = search("search_fr_cafe_en.txt")[1]
        assertEquals("Breakfast", meal.visitMeal)
        assertNull(meal.visitPrice)
    }

    @Test fun `the Maps feed carries the same two`() {
        val r = ReviewFeedParser.parse(fixture("maps_gb_restaurant_en.txt"))!!.reviews.single()
        assertEquals("Dinner", r.visitMeal)
        assertEquals("\u00a350\u201360", r.visitPrice)
    }

    @Test fun `a reply without them leaves them out`() {
        val r = search("search_it_hotel.txt").single()
        assertNull(r.visitedText)
        assertNull(r.visitPrice)
        assertNull(r.visitMeal)
        val old = """{"author":"A","authorPhoto":null,"rating":5,"relativeTime":null,"text":null}"""
        assertNull(Json.decodeFromString(Review.serializer(), old).visitedText)
    }
}
