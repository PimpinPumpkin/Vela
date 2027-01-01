package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * What the readers type into an authority's search. Twelve kinds of names that lists store in other ways than the map: the phrase must be the
 * beginning as it is usually typed ("chick-fil-a": live on 2026-12-25 "chick fil" found nothing), a word must be a part of every spelling ("mcdonald").
 */
class InspectSearchWordTest {
    private val names = listOf(
        "McDonald's" to "mcdonald", "Tim Hortons" to "tim hortons", "Tim Horton's" to "tim horton",
        "A&W" to "a&w", "A & W" to "a&w", "Church's Texas Chicken" to "church", "Chick-fil-A" to "chick-fil-a",
        "7-Eleven" to "7-eleven", "Café Rouge" to "café rouge", "Señor Frog\u2019s" to "señor frog",
        "St. Louis Bar & Grill" to "st. louis", "The Saint John Alehouse" to "saint john",
    )

    @Test fun aSearchForAPartOfTheNameEndsAtTheApostrophe() {
        assertEquals("McDonald", EstoniaOrdersSource(InspectionHttp { null }).queryWord("McDonald's"))
        assertEquals("McDonald", FasfcSource { null }.queryWord("McDonald\u2019s"))
        assertEquals("Neuhaus", FasfcSource { null }.queryWord("Neuhaus Grand Place"))
        assertEquals("mcdonald", MaricopaSource(InspectionHttp { null }).searchWord("McDonald's"))
        assertEquals("mcdonald", HarrisCountySource(InspectionHttp { null }).searchWord("McDonald\u2019s"))
    }

    /** The nearest-places reply lists "LA CHALOUPE D'OR, Grand-Place 24-25": the same range in the place's own address found nothing (live 2026-12-25). */
    @Test fun aBelgianPlaceWithARangeOfHouseNumbersIsFound() = runBlocking {
        val card = InspectSearchWordTest::class.java.getResource("/inspect/be_range_card.html")!!.readText()
        for (at in listOf("Grand-Place 24-25, 1000 Bruxelles", "Grand-Place 24, 1000 Bruxelles", "Grand-Place 25, 1000 Brussels, Belgium")) {
            assertEquals(at, "Food hygiene rating: Very good", FasfcSource { card }.lookup("La Chaloupe d'Or", at, 50.8466, 4.3527)?.headline)
        }
        assertNull(FasfcSource { card }.lookup("La Chaloupe d'Or", "Grand-Place 27, 1000 Bruxelles", 50.8466, 4.3527))
    }

    @Test fun aSearchForAPhraseGetsTheBeginningAsTyped() {
        for ((name, phrase) in names) assertEquals(name, phrase, phraseStart(name))
        assertNull(phraseStart("Q"))
    }

    @Test fun anAttributeIsReadInBothQuotesAndAnyOrder() {
        for (tag in listOf("<div data-id = \"1\" data-get-url='/a?b=\"c\"' id=\"x\">", "<div id='x' data-get-url = '/a?b=\"c\"' data-id='1'>")) {
            assertEquals("/a?b=\"c\"", htmlAttr(tag, "data-get-url"))
            assertEquals("1", htmlAttr(tag, "data-id"))
            assertEquals("x", htmlAttr(tag, "id")) // not the end of data-id
        }
        assertNull(htmlAttr("<div data-id=\"1\">", "id"))
    }
}
