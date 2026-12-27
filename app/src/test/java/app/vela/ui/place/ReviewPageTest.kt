package app.vela.ui.place

import app.vela.core.data.ReviewOrder
import app.vela.core.model.Review
import app.vela.core.model.VisitAnswer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a card and a review's own page say about the visit (ReviewsTabUi.kt, ReviewPageUi.kt). */
class ReviewPageTest {
    private val answers = listOf(
        VisitAnswer("Food", score = 5), VisitAnswer("Visited on", values = listOf("Weekday")),
        VisitAnswer("Service", score = 4), VisitAnswer("Seating type", values = listOf("Bar area", "Patio")),
    )
    private fun words(text: String?, a: List<VisitAnswer> = answers) = reviewWords(text, "", a) { it.joinToString(", ") }

    @Test fun `the scores follow the words on one line, then each answer`() {
        assertEquals("Good.\nFood: 5 | Service: 4\nVisited on: Weekday\nSeating type: Bar area, Patio", words("Good.").text)
        assertEquals("Good.", words("Good.", emptyList()).text)
    }

    @Test fun `scores without words stand alone, their names marked`() {
        val t = words(null)
        assertEquals("Food: 5 | Service: 4\nVisited on: Weekday\nSeating type: Bar area, Patio", t.text)
        assertEquals(listOf("Food", "Service", "Visited on", "Seating type"), t.spanStyles.map { t.text.substring(it.start, it.end) })
    }

    @Test fun `only a short text is drawn large`() {
        assertTrue(pageTextIsLarge(346))
        assertFalse(pageTextIsLarge(702))
    }

    private fun visit(price: String?, meal: String?) = Review("A", null, 5, null, "Words.", visitPrice = price, visitMeal = meal)

    @Test fun `prices are offered cheapest first and meals most named first, and a pick keeps only its reviews`() {
        val list = listOf(visit("More than \$100", "Dinner"), visit("\$20-30", "Lunch"), visit("\$1-10", "Dinner"), visit("\$20-30", null), visit(null, "Dinner"))
        assertEquals(listOf("\$1-10", "\$20-30", "More than \$100"), ReviewOrder.prices(list))
        assertEquals(listOf("Dinner", "Lunch"), ReviewOrder.meals(list))
        val f = ReviewFilter()
        f.price = "\$20-30"
        assertEquals(2, list.count(f::matches))
        f.meal = "Lunch"
        assertEquals(1, list.count(f::matches))
    }
}
