package app.vela.core.data.google.parse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Google Search's paged review feed ([SearchReviewParser]): payload building and reply parsing. */
class SearchReviewParserTest {
    private fun reviewSlot(
        stars: Int = 5,
        time: String? = "2 weeks ago",
        author: String? = "Alex M",
        avatar: String? = "https://lh3.googleusercontent.com/a/avatar1",
        photos: List<String> = emptyList(),
        text: String? = "Great coffee",
        translatedText: String? = null,
        translatedFlag: Int? = null,
    ): String {
        val slots = MutableList<String>(44) { "null" }
        slots[1] = stars.toString()
        slots[2] = if (time != null) """["$time"]""" else "null"
        slots[3] = """[${author?.let { "\"$it\"" } ?: "null"},${avatar?.let { "\"$it\"" } ?: "null"}]"""
        if (photos.isNotEmpty()) {
            slots[14] = photos.joinToString(",", prefix = "[", postfix = "]") { """["$it"]""" }
        }
        if (text != null) slots[27] = "\"$text\""
        if (translatedText != null) slots[37] = "\"$translatedText\""
        if (translatedFlag != null) slots[43] = translatedFlag.toString()
        return slots.joinToString(",", prefix = "[", postfix = "]")
    }

    private fun wrap(reviewsJson: String, nextToken: String? = null): String {
        val block = MutableList(11) { "null" }
        val inner = MutableList(7) { "null" }
        inner[2] = reviewsJson
        inner[6] = nextToken?.let { "\"$it\"" } ?: "null"
        block[10] = inner.joinToString(",", prefix = "[", postfix = "]")
        return ")]}'\n[null,${block.joinToString(",", prefix = "[", postfix = "]")}]"
    }

    @Test fun requestPayloadBuildsFirstAndNextPagesAndSanitizes() {
        val p1 = SearchReviewParser.requestPayload("0x1a:0x2b!\"/?", null)
        assertTrue(p1.contains("[\"0x1a:0x2b\"]"))
        assertTrue(p1.contains(",null,null,null,null,0]]]"))

        val p2 = SearchReviewParser.requestPayload("0x1a:0x2b", "CAES_abc-123=/?")
        assertTrue(p2.contains("\"CAES_abc-123=\""))

        val custom = SearchReviewParser.requestPayload("0x1:0x2", "tok", "[[\"{FID}\"],{TOKEN}]")
        assertEquals("[[\"0x1:0x2\"],\"tok\"]", custom)
    }

    @Test fun parsesReviewsPhotosEntitiesTranslationAndToken() {
        val body = wrap(
            listOf(
                reviewSlot(
                    stars = 5,
                    time = "1 month ago",
                    author = "Jordan",
                    text = "Fresh bread &amp; tea<br>Worth the &quot;wait&quot; &#39;every&#39; time.",
                    photos = listOf("https://lh3.googleusercontent.com/p/photo1", "not-a-url"),
                ),
                reviewSlot(
                    stars = 4,
                    time = "3 days ago",
                    author = "Sam",
                    text = "Original text",
                    translatedText = "Translated text",
                    translatedFlag = 1,
                ),
                reviewSlot(
                    stars = 3,
                    time = "yesterday",
                    author = "Pat",
                    text = null,
                ),
            ).joinToString(",", prefix = "[", postfix = "]"),
            nextToken = "NEXT_TOKEN_1",
        )

        val feed = SearchReviewParser.parse(body)
        assertNotNull(feed)
        assertFalse(feed!!.end)
        assertEquals("NEXT_TOKEN_1", feed.nextToken)
        assertEquals(3, feed.reviews.size)

        val r0 = feed.reviews[0]
        assertEquals("Jordan", r0.author)
        assertEquals(5, r0.rating)
        assertEquals("1 month ago", r0.relativeTime)
        assertEquals("Fresh bread & tea\nWorth the \"wait\" 'every' time.", r0.text)
        assertEquals(listOf("https://lh3.googleusercontent.com/p/photo1"), r0.photos)

        val r1 = feed.reviews[1]
        assertEquals("Translated text", r1.text)

        val r2 = feed.reviews[2]
        assertEquals("Pat", r2.author)
        assertEquals(3, r2.rating)
        assertNull(r2.text)
    }

    @Test fun missingTokenMarksEndAndInvalidEntriesAreSkipped() {
        val body = wrap(
            listOf(
                reviewSlot(stars = 0, author = "BadStars"),
                reviewSlot(stars = 5, author = ""),
                reviewSlot(stars = 4, author = "Valid"),
            ).joinToString(",", prefix = "[", postfix = "]"),
            nextToken = null,
        )
        val feed = SearchReviewParser.parse(body)!!
        assertTrue(feed.end)
        assertNull(feed.nextToken)
        assertEquals(1, feed.reviews.size)
        assertEquals("Valid", feed.reviews[0].author)
    }

    @Test fun malformedOrMissingBlockReturnsNull() {
        assertNull(SearchReviewParser.parse(""))
        assertNull(SearchReviewParser.parse("not json"))
        assertNull(SearchReviewParser.parse(")]}'\n[null,[]]"))
    }
}
