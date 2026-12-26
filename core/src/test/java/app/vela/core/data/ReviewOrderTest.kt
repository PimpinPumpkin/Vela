package app.vela.core.data

import app.vela.core.data.ReviewOrder.Sort
import app.vela.core.model.Review
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Google's reviews and other sites' in one list. All names and texts are made up. */
class ReviewOrderTest {
    private fun google(who: String, text: String? = "Good food at $who's table", stars: Int = 5, age: String? = "a month ago", at: Long? = null, id: String? = who) =
        Review(who, null, stars, age, text, id = id, postedAt = at)
    private fun site(site: String, who: String, text: String = "Seen by $who", stars: Int = 4, date: String = "Nov 7, 2026") =
        Review(who, null, stars, date, text, site = site, url = "https://example.com/$who")
    private fun names(l: List<Review>) = l.map { it.author }
    private val now = 1_798_000_000_000L // December 23, 2026

    @Test fun `other sites follow Google's first reviews in a fixed order, and later pages come after them`() {
        val g = listOf(google("A"), google("B"), google("C"))
        val o = listOf(site("Zomato", "Z"), site("Tripadvisor", "T"), site("Yelp", "Y"))
        assertEquals(listOf("A", "B", "Y", "T", "Z", "C"), names(ReviewOrder.merged(g, 2, o)))
        assertEquals(3, ReviewOrder.firstCount(-1, 3))
        assertEquals(2, ReviewOrder.firstCount(2, 3))
        assertEquals(1, ReviewOrder.firstCount(2, 1))
    }

    @Test fun `a review Google has too is shown once, as Google's`() {
        val words = "The burger was cooked just right and the fries came hot to the table."
        val g = listOf(google("Ann L", words))
        assertEquals(listOf("Ann L"), names(ReviewOrder.merged(g, 1, listOf(site("Yelp", "Ann", "The burger was cooked just right, and the fries came hot...")))))
        // Short praise is not a fingerprint.
        assertEquals(2, ReviewOrder.merged(listOf(google("Bo", "Great food!")), 1, listOf(site("Yelp", "Cy", "Great food!"))).size)
    }

    @Test fun `a translated review matches by its own words, and a repeated id is dropped`() {
        val own = "Die Pommes waren heiß und der Burger war genau richtig gebraten."
        val g = listOf(google("Dee", "The fries were hot").copy(originalText = own), google("Dee"))
        assertEquals(listOf("Dee"), names(ReviewOrder.merged(g, 2, listOf(site("Yelp", "D.", own)))))
    }

    @Test fun `search, stars and topic hold for every site`() {
        val y = site("Yelp", "Yan", "Loved the patio", stars = 3)
        assertTrue(ReviewOrder.matches(y, "PATIO", 0, null))
        assertTrue(ReviewOrder.matches(y, "yan", 3, "patio"))
        assertFalse(ReviewOrder.matches(y, "", 5, null))
        assertFalse(ReviewOrder.matches(y, "", 0, "fries"))
        assertFalse(ReviewOrder.matches(google("Q", null), "", 0, "fries"))
        assertTrue(ReviewOrder.matches(google("R", "Hot fries").copy(originalText = "Heiße Pommes"), "pommes", 0, null))
    }

    @Test fun `newest sorts across sites and languages`() {
        val l = listOf(
            google("words", age = "3 weeks ago"), google("german", age = "vor 2 Tagen", at = now - 2 * 86_400_000L),
            site("Yelp", "yelp", date = "Dec 13, 2026"), google("unknown", age = "someday"), google("page", age = "vor einer Woche"),
        )
        assertEquals(listOf("german", "page", "yelp", "words", "unknown"), names(ReviewOrder.sorted(l, Sort.NEWEST, now)))
    }

    @Test fun `stars sort both ways and a review without stars is never the lowest`() {
        val l = listOf(google("two", stars = 2), google("none", stars = 0), site("Yelp", "five", stars = 5))
        assertEquals(listOf("five", "two", "none"), names(ReviewOrder.sorted(l, Sort.HIGHEST, now)))
        assertEquals(listOf("two", "five", "none"), names(ReviewOrder.sorted(l, Sort.LOWEST, now)))
        assertEquals(l, ReviewOrder.sorted(l, Sort.RELEVANT, now))
    }

    @Test fun `another site's dates are read in both forms`() {
        assertEquals(ReviewOrder.dateOf("2026-11-07"), ReviewOrder.dateOf("Nov 7, 2026"))
        assertNull(ReviewOrder.dateOf("a week ago"))
        assertEquals(45, ReviewOrder.daysSince(ReviewOrder.dateOf("Nov 8, 2026")!!, now))
    }
}
