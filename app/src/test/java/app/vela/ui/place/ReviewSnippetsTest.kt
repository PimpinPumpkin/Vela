package app.vela.ui.place

import app.vela.core.model.Review
import app.vela.core.model.ReviewTopic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewSnippetsTest {
    private fun rv(author: String, text: String?) = Review(author, null, 5, "a month ago", text)

    @Test fun sentenceWithTheTopicIsQuotedWithEllipsesWhereTextWasLeftOut() {
        val reviews = listOf(rv("Ana", "Great place. Can't go wrong with a classic Bellini to start."))
        val s = ReviewSnippets.pick(listOf(ReviewTopic("bellini", 35)), reviews).single()
        assertEquals("\u201c\u2026Can't go wrong with a classic Bellini to start.\u201d", s.text)
        assertEquals("Bellini", s.text.substring(s.boldFrom, s.boldTo))
        assertEquals("Ana", s.review.author)
    }

    @Test fun trailingTextAddsATrailingEllipsisAndTheFirstSentenceHasNoLeadingOne() {
        val reviews = listOf(rv("Ben", "I really like the patio. The staff were kind and quick."))
        val s = ReviewSnippets.pick(listOf(ReviewTopic("patio", 80)), reviews).single()
        assertEquals("\u201cI really like the patio.\u2026\u201d", s.text)
        assertEquals("patio", s.text.substring(s.boldFrom, s.boldTo))
    }

    @Test fun eachReviewIsUsedOnceAndAtMostTwoRowsComeBack() {
        val reviews = listOf(
            rv("A", "The patio and the bellini were both lovely."),
            rv("B", "Bellini was fine."),
            rv("C", "Patio is nice."),
            rv("D", "Fries were great."),
        )
        val topics = listOf(ReviewTopic("patio", 3), ReviewTopic("bellini", 2), ReviewTopic("fries", 1))
        val out = ReviewSnippets.pick(topics, reviews)
        assertEquals(listOf("A", "B"), out.map { it.review.author })
    }

    @Test fun aTopicInsideAnotherWordIsNotAMatchAndReviewsWithoutTextAreSkipped() {
        val reviews = listOf(rv("A", null), rv("B", "A cold-brewed tea"), rv("C", "Their pie is the best"))
        assertTrue(ReviewSnippets.pick(listOf(ReviewTopic("brew", 1)), reviews).isEmpty())
        assertEquals(listOf("C"), ReviewSnippets.pick(listOf(ReviewTopic("pie", 1)), reviews).map { it.review.author })
    }

    @Test fun aDotInsideANumberDoesNotEndTheSentence() {
        val s = ReviewSnippets.pick(listOf(ReviewTopic("stars", 1)), listOf(rv("A", "Easily 4.5 stars for the food. Come hungry."))).single()
        assertEquals("\u201cEasily 4.5 stars for the food.\u2026\u201d", s.text)
        assertEquals("stars", s.text.substring(s.boldFrom, s.boldTo))
    }

    @Test fun aLongSentenceIsCutToAWindowAroundTheTopic() {
        val long = "We went on a long weekend with the whole family and after a lot of walking around the market " +
            "we finally sat down on the patio where the staff brought drinks and snacks and everyone was happy to rest"
        val s = ReviewSnippets.pick(listOf(ReviewTopic("patio", 1)), listOf(rv("A", long))).single()
        assertTrue(s.text.length < long.length)
        assertTrue(s.text.startsWith("\u201c\u2026"))
        assertTrue(s.text.endsWith("\u2026\u201d"))
        assertEquals("patio", s.text.substring(s.boldFrom, s.boldTo))
    }
}
