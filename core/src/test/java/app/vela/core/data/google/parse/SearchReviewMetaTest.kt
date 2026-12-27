package app.vela.core.data.google.parse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The line under a review's stars ("Dine in | Dinner | CA$40-50") and the fresh-review flag, read from the Search review reply. */
class SearchReviewMetaTest {
    private fun attr(id: String, label: String, group: Int): String =
        "[[\"$id\"],\"Q?\",[[[[\"E:X\"],\"$label\",2]],1],null,null,\"Name\",null,null,null,null,null,null,null,$group]"

    private fun aspect(id: String, group: Int): String =
        "[[\"$id\"],\"Food\",null,null,null,\"Food\",null,null,null,null,null,[5],null,$group]"

    private fun review(author: String, age: String, flag: String, attrs: String?): String {
        val slots = MutableList(49) { "null" }
        slots[1] = "4"
        slots[2] = "[\"$age\",$flag,\"1793898509290\"]"
        slots[3] = "[\"$author\",\"https://lh3.googleusercontent.com/a-/x=s64\",\"https://www.google.com/maps/contrib/1/reviews\",7,4,[null,0]]"
        slots[5] = "\"Ci9meta$author\""
        slots[27] = "\"Nice\""
        if (attrs != null) slots[30] = attrs
        return slots.joinToString(",", "[", "]")
    }

    private fun reply(vararg reviews: String) =
        ")]}'\n[[null],[null,null,null,null,null,null,null,null,null,null,[null,null,${reviews.joinToString(",", "[", "]")},null,null,null,null]]]"

    @Test fun headlineAnswersJoinInGoogleOrderAndOthersAreLeftOut() {
        val attrs = listOf(
            attr("GUIDED_DINING_MODE", "Dine in", 1),
            attr("GUIDED_DINING_MEAL_TYPE", "Dinner", 1),
            attr("GUIDED_DINING_PRICE_RANGE", "CA$40\u201350", 1),
            aspect("GUIDED_DINING_FOOD_ASPECT", 2),
            attr("GUIDED_DINING_NOISE_LEVEL", "Moderate noise", 3),
        ).joinToString(",", "[", "]")
        val r = SearchReviewParser.parse(reply(review("Ana", "2 weeks ago", "null", attrs)))!!.reviews.single()
        assertEquals(listOf("Dine in", "Dinner", "CA$40\u201350"), r.visitDetails)
    }

    @Test fun multiChoiceAnswersAreJoinedAndEntitiesDecoded() {
        val multi = "[[[\"GUIDED_DINING_MEAL_TYPE\"],\"Q\",[[[[\"E:A\"],\"Lunch\",2],[[\"E:B\"],\"Brunch &amp; Co\",2]],1],null,null,\"M\",null,null,null,null,null,null,null,1]]"
        val r = SearchReviewParser.parse(reply(review("Gus", "a month ago", "null", multi)))!!.reviews.single()
        assertEquals(listOf("Lunch, Brunch & Co"), r.visitDetails)
    }

    @Test fun missingOrUnusableAnswersLeaveNoDetails() {
        val none = SearchReviewParser.parse(reply(review("Ben", "a month ago", "null", null)))!!.reviews.single()
        assertTrue(none.visitDetails.isEmpty())
        val only3 = "[" + attr("GUIDED_DINING_NOISE_LEVEL", "Loud", 3) + "]"
        assertTrue(SearchReviewParser.parse(reply(review("Cy", "a month ago", "null", only3)))!!.reviews.single().visitDetails.isEmpty())
        val blank = "[" + attr("GUIDED_DINING_MEAL_TYPE", " ", 1) + ",[[\"GUIDED_DINING_PRICE_RANGE\"],\"Q\",null,null,null,\"P\",null,null,null,null,null,null,null,1]]"
        assertTrue(SearchReviewParser.parse(reply(review("Di", "a month ago", "null", blank)))!!.reviews.single().visitDetails.isEmpty())
    }

    @Test fun freshFlagIsReadFromTheAgeSlot() {
        val feed = SearchReviewParser.parse(reply(
            review("Eve", "a week ago", "2", null),
            review("Fay", "3 months ago", "null", null),
        ))!!.reviews
        assertTrue(feed[0].recent)
        assertFalse(feed[1].recent)
    }

    @Test fun authorLineTimeAndIdAreRead() {
        val r = SearchReviewParser.parse(reply(review("Gil", "vor 2 Wochen", "null", null)))!!.reviews.single()
        assertEquals(7, r.authorReviews)
        assertFalse(r.localGuide)
        assertEquals(1793898509290L, r.postedAt)
        assertEquals("Ci9metaGil", r.id)
    }
}
