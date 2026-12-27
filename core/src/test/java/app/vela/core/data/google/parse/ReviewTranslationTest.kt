package app.vela.core.data.google.parse

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** A review written in another language: Google's own translation rides in the same reply (Search and Maps feed shapes), made-up text. */
class ReviewTranslationTest {
    private fun q(s: String) = JsonPrimitive(s).toString()

    private fun searchReview(author: String, lang: String, own: String, translated: String?, langName: String?, owner: String? = null, flag: String = "1"): String {
        val slots = MutableList(49) { "null" }
        slots[1] = "4"
        slots[2] = "[\"2 months ago\",null,\"1793898509290\"]"
        slots[3] = "[${q(author)},\"https://lh3.googleusercontent.com/a-/x=s64\",\"https://www.google.com/maps/contrib/1/reviews\",7,4,[null,0]]"
        slots[5] = q("Ci9tr$author")
        slots[26] = q(lang)
        slots[27] = q(own)
        if (translated != null) {
            slots[36] = q(langName ?: "")
            slots[37] = q(translated)
            slots[43] = flag
        }
        if (owner != null) slots[4] = owner
        return slots.joinToString(",", "[", "]")
    }

    private fun reply(vararg reviews: String) =
        ")]}'\n[[null],[null,null,null,null,null,null,null,null,null,null,[null,null,${reviews.joinToString(",", "[", "]")},null,null,null,null]]]"

    @Test fun searchReplyShowsTheTranslationAndKeepsTheOriginal() {
        val r = SearchReviewParser.parse(reply(searchReview("Ana", "ja", "とても良い<br>店です", "A very<br>nice shop", "Japanese")))!!.reviews.single()
        assertEquals("A very\nnice shop", r.text)
        assertEquals("とても良い\n店です", r.originalText)
        assertEquals("Japanese", r.originalLanguage)
    }

    @Test fun reviewInTheReadersLanguageHasNoOriginal() {
        val r = SearchReviewParser.parse(reply(searchReview("Ben", "en", "Nice", null, null)))!!.reviews.single()
        assertEquals("Nice", r.text)
        assertNull(r.originalText)
        assertNull(r.originalLanguage)
    }

    @Test fun translationWithoutTheFlagIsIgnored() {
        val r = SearchReviewParser.parse(reply(searchReview("Cy", "fr", "Tres bien", "Very good", "French", flag = "0")))!!.reviews.single()
        assertEquals("Tres bien", r.text)
        assertNull(r.originalText)
    }

    @Test fun identicalTranslationIsNotATranslation() {
        val r = SearchReviewParser.parse(reply(searchReview("Fay", "fr", "Top 10", "Top 10", "French")))!!.reviews.single()
        assertEquals("Top 10", r.text)
        assertNull(r.originalText)
        val f = ReviewFeedParser.parse(feedEnvelope(feedReview("Ivy", "true", listOf("Top 10", "Top 10"))))!!.reviews.single()
        assertNull(f.originalText)
        assertNull(f.originalLanguage)
    }

    @Test fun ownerReplyTranslationIsReadFromItsOwnSlots() {
        val owner = "[null,\"2 years ago\",\"Merci Linda\",null,\"French\",\"Thank you Linda\",null,\"English\",1,\"https://x\"]"
        val r = SearchReviewParser.parse(reply(searchReview("Di", "fr", "Super", "Great", "French", owner)))!!.reviews.single()
        assertEquals("Thank you Linda", r.ownerResponse)
        assertEquals("Merci Linda", r.ownerResponseOriginal)
        assertEquals("French", r.ownerResponseLanguage)
        assertEquals("2 years ago", r.ownerResponseTime)
    }

    @Test fun ownerReplyWithoutTranslationStaysPlain() {
        val owner = "[null,\"a year ago\",\"Thanks!\",null,\"\",null,null,null,null,\"https://x\"]"
        val r = SearchReviewParser.parse(reply(searchReview("Eve", "en", "Fine", null, null, owner)))!!.reviews.single()
        assertEquals("Thanks!", r.ownerResponse)
        assertNull(r.ownerResponseOriginal)
    }

    private fun feedReview(author: String, flag: String, texts: List<String>): String {
        val q2 = { s: String -> q(s) }
        val who = "[null,null,null,null,[null,null,null,null,null,[${q2(author)},\"https://lh3.googleusercontent.com/a-/a\"]],null,\"3 months ago\"]"
        val lang = if (flag == "true") "[\"ja\",\"en\",\"Japanese\",\"English\",true]" else "[\"en\"]"
        val body = "[[5],null,[]" + ",null".repeat(11) + ",$lang,[${texts.joinToString(",") { "[${q2(it)},null,[0,5]]" }}]]"
        return "[[${q2("Ci9feed$author")},$who,$body]]"
    }

    private fun feedEnvelope(vararg reviews: String): String {
        val payload = "[null,null,[${reviews.joinToString(",")}],null,null,true]"
        val row = "[[\"wrb.fr\",\"qv9Egd\",${q(payload)},null,null,null,\"generic\"]]"
        return ")]}'\n\n${row.length}\n$row\n"
    }

    @Test fun mapsFeedPairsOriginalFirstTranslationSecond() {
        val r = ReviewFeedParser.parse(feedEnvelope(feedReview("Gus", "true", listOf("おいしい", "Delicious"))))!!.reviews.single()
        assertEquals("Delicious", r.text)
        assertEquals("おいしい", r.originalText)
        assertEquals("Japanese", r.originalLanguage)
    }

    @Test fun mapsFeedReviewInTheReadersLanguageIsUntouched() {
        val r = ReviewFeedParser.parse(feedEnvelope(feedReview("Hal", "false", listOf("Tasty"))))!!.reviews.single()
        assertEquals("Tasty", r.text)
        assertNull(r.originalText)
        assertFalse(r.originalLanguage != null)
    }
}
