package app.vela.core.data.google.parse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The hidden Maps-page scrape: a card Google translated carries both texts and the language the page named. */
class ReviewsWebTranslationTest {
    @Test fun translatedCardKeepsBothTexts() {
        val r = ReviewsWebParser.parse("""[{"rid":"a","r":4,"a":"Mina","d":"a week ago","t":"A cozy classic coffee shop.","ot":"落ち着く喫茶店。","lg":"Japanese","p":[]}]""").single()
        assertEquals("A cozy classic coffee shop.", r.text)
        assertEquals("落ち着く喫茶店。", r.originalText)
        assertEquals("Japanese", r.originalLanguage)
    }

    @Test fun missingBlankOrIdenticalOriginalGivesNoToggle() {
        val none = ReviewsWebParser.parse("""[{"a":"Mina","r":5,"t":"Fine.","ot":"","lg":"Japanese"},{"a":"Ken","r":5,"t":"Fine.","ot":"Fine.","lg":"Japanese"},{"a":"Ola","r":5,"t":"Fine."}]""")
        assertEquals(3, none.size)
        none.forEach { assertNull(it.originalText); assertNull(it.originalLanguage) }
    }
}
