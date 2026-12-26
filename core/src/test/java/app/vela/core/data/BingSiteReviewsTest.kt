package app.vela.core.data

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import app.vela.core.model.SiteReview
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** More reviews of a place from the module of Bing's own page. The shapes are the module's, every name and text is made up. */
class BingSiteReviewsTest {
    private fun review(site: String, who: String, ten: Int = 10) =
        """{"Text":"Words of $who","Rating":{"ReviewRating":$ten,"ProviderName":"$site","ReviewerName":"$who","ReviewTimeStamp":"Nov 7, 2026"},""" +
            """"FullReviewLink":{"Url":"https://www.example.com/$who"}}"""
    private fun counts(vararg n: Pair<Int, Int>) = n.joinToString(",", "\"Histogram\":{\"Values\":[", "]}") { (b, c) -> "{\"BucketId\":$b,\"Count\":$c}" }
    private fun data(site: String, histogram: String?, vararg who: String) =
        "{\"Reviews\":{\"Values\":[" + who.joinToString(",") { review(site, it) } + "]}" + (histogram?.let { ",$it" } ?: "") + "}"
    private fun attr(json: String) = json.replace("\"", "&quot;")

    private fun card(histogram: String? = counts(10 to 86, 8 to 51, 6 to 22, 4 to 18, 2 to 23), other: Boolean = true) =
        """<div reqBaseUrl="/local/mprreviewsdata?q=Some Place&amp;ypid=YN1&amp;PublisherId=Yelp" revData="${attr(data("Yelp", histogram, "A", "B", "C"))}"></div>""" +
            if (other) """<div data-fetchurl="/local/mprreviewsdata?q=Some Place&amp;ypid=YN1&amp;mprinit=1&amp;PublisherId=Tripadvisor"></div>""" else ""

    private fun plan(card: String, now: Long = 0L) = BingSiteReviews.plan(card, BingPlaces.reviewsOf(BingPlaces.reviewData(card)!!), now)!!

    private fun run(p: BingSiteReviews.Pages, asked: MutableList<String>, cards: IntArray = IntArray(1), now: Long = 0L, answer: (String) -> String?) = runBlocking {
        BingSiteReviews.next(p, get = { asked += it; answer(it) }, card = { cards[0]++ }, now = { now }, pause = {})
    }

    @Test fun `the card names the other site first and then its own site's stars by their share`() {
        val p = plan(card())
        assertEquals(listOf("A", "B", "C"), p.reviews.map { it.author })
        assertEquals(listOf("Tripadvisor" to null, "Yelp" to 10, "Yelp" to 8, "Yelp" to 6, "Yelp" to 4, "Yelp" to 2), p.queue.map { it.site to it.stars })
        // 43 percent of 15 is more than one answer holds; 9 percent is under the small share.
        assertEquals(listOf(3, 3, 2, 1, 2), p.queue.drop(1).map { it.keep })
        assertTrue(p.queue[0].path.startsWith("/local/mprreviewsdata?q=Some+Place&ypid=YN1"))
        assertTrue(p.queue[1].path, "ypid=YN1" in p.queue[1].path && "PublisherId=Yelp" in p.queue[1].path && "bucketId=10" in p.queue[1].path)
    }

    @Test fun `a well rated place without counts gets one review of each low star`() {
        val q = plan(card(histogram = "\"Provider\":{\"AverageRating\":9}", other = false)).queue
        assertEquals(listOf(3, 3, 3, 1, 1), q.map { it.keep })
    }

    @Test fun `a card without the module has no pages`() = assertNull(BingSiteReviews.plan("<div></div>", emptyList(), 0))

    @Test fun `two requests at a time, a repeat adds nothing, and the other site brings its own stars`() {
        val asked = ArrayList<String>()
        val p = run(plan(card()), asked) { path ->
            if ("Tripadvisor" in path) """<div revData="${attr(data("Tripadvisor", counts(10 to 90, 2 to 10), "T"))}"></div>""" else data("Yelp", null, "A", "D", "E", "F")
        }
        assertEquals(2, asked.size)
        assertEquals(listOf("A", "B", "C", "T", "D", "E", "F"), p.reviews.map { it.author })
        assertEquals(listOf(8, 6, 4, 2, 10, 2), p.queue.map { it.stars })
        assertTrue(p.hasMore)
    }

    @Test fun `a site that stops answering loses its turn, and two failures end it`() {
        val asked = ArrayList<String>()
        // The other site's own request fails first and says nothing about Yelp, whose stars then fail twice.
        val once = run(plan(card()), asked) { null }
        assertTrue(once.hasMore)
        val p = run(once, asked) { null }
        assertFalse(p.hasMore)
        assertEquals(3, asked.size)
        assertEquals(3, p.reviews.size)
    }

    @Test fun `an old id is warmed by asking the card again`() {
        val cards = IntArray(1)
        run(plan(card()), ArrayList(), cards, now = BingSiteReviews.WARM_MS) { data("Yelp", null, "D") }
        assertEquals(0, cards[0])
        run(plan(card()), ArrayList(), cards, now = BingSiteReviews.WARM_MS + 1) { data("Yelp", null, "D") }
        assertEquals(1, cards[0])
    }

    @Test fun `a place never costs more than its share of requests`() {
        var p = plan(card())
        val asked = ArrayList<String>()
        var n = 0
        while (p.hasMore) p = run(p, asked) { data("Yelp", counts(10 to 50, 8 to 50), "N${n++}") }
        assertTrue(asked.size < BingSiteReviews.MAX_REQUESTS)
    }

    @Test fun `only a whole pushed path is used`() {
        fun pushed(path: String) = CalibrationStore.parseBundle("""{"version": 99, "bingReviewsPath": "$path"}""")!!.bingReviewsPath
        assertEquals("/r?i={ID}&s={SITE}&b={STARS}", pushed("/r?i={ID}&s={SITE}&b={STARS}"))
        for (bad in listOf("https://example.com/{ID}{SITE}{STARS}", "/r?i={ID}&s={SITE}", "")) assertEquals(bad, Calibration.DEFAULT.bingReviewsPath, pushed(bad))
    }

    @Test fun `a review keeps its site and its page`() {
        val r = SiteReview("Yelp", "A", 4, "Nov 7, 2026", "Words", "https://www.example.com/A").toReview()
        assertEquals("Yelp", r.site)
        assertEquals("https://www.example.com/A", r.url)
        assertEquals(4, r.rating)
    }
}
