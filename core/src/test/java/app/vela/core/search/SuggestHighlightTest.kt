package app.vela.core.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which part of a suggestion title is the typed part (drawn gray): Google's [0, n] range on a prefix match. */
class SuggestHighlightTest {
    @Test fun `a prefix is one range as long as the typed text`() {
        assertEquals(listOf(0 until 8), SuggestHighlight.typedRanges("Davis Co", "Davis Community Garden"))
        assertEquals(listOf(0 until 8), SuggestHighlight.typedRanges("davis co ", "Davis Community Garden"))
    }

    @Test fun `words that are not a prefix match where a word of the title starts with them`() {
        val title = "Sample Davis Food Co-op"
        assertEquals(listOf(7 until 12, 13 until 15), SuggestHighlight.typedRanges("davis fo", title))
        assertEquals(listOf(7 until 12, 18 until 20, 21 until 23), SuggestHighlight.typedRanges("davis co op", title))
    }

    @Test fun `nothing typed or nothing matching gives no range`() {
        assertTrue(SuggestHighlight.typedRanges("", "Davis").isEmpty())
        assertTrue(SuggestHighlight.typedRanges("   ", "Davis").isEmpty())
        assertTrue(SuggestHighlight.typedRanges("zzz", "Davis Community Garden").isEmpty())
    }

    @Test fun `a typed word is only found at the start of a title word`() {
        assertTrue(SuggestHighlight.typedRanges("vis", "Davis Community Garden").isEmpty())
    }
}
