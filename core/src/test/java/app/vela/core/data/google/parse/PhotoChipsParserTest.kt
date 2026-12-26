package app.vela.core.data.google.parse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The photo browser's chip list (tabs and dishes) and the Menu tab's pager request. Synthetic replies, Davis names only. */
class PhotoChipsParserTest {
    private fun chip(token: String, label: String, thumb: String) = "[\"$token\",[\"$thumb\"],\"$label\"]"

    // Shaped like Search's reply: a junk header, wrapper arrays, then the chip list; the = is how Google escapes "=".
    private val reply = ")]}'\n\n" + "[[[\"CvMB\"],[\"u8sKa\"],null,null,[[[\"Date\",\"x\"]]],null,null,[[" +
        listOf(
            chip("CgIgAQ\\u003d\\u003d", "All", "https://lh3.googleusercontent.com/a=w200-h200-n-k-no"),
            chip("CgIgARICGAI\\u003d", "Latest", "https://lh3.googleusercontent.com/b=w200-h200-n-k-no"),
            chip("CgIYIQ\\u003d\\u003d", "Menu", "https://lh3.googleusercontent.com/c=w200-h200-n-k-no"),
            chip("Cg0qCS9tLzA0ZG5yajAL", "Fried rice", "https://lh3.googleusercontent.com/d=w200-h200-n-k-no"),
            chip("Cg4qCi9tLzAzZ3E4eW4wCw\\u003d\\u003d", "Pad thai", "https://lh3.googleusercontent.com/e=w200-h200-n-k-no"),
            chip("CgIgARICCAI\\u003d", "Street View & 360", "https://streetviewpixels-pa.googleapis.com/v1/thumbnail?panoid\\u003dx"),
        ).joinToString(",") + "]]],[35,[{\"39\":[]}]],[4,[null,null,[\"Davis Test Kitchen\"]]]]"

    @Test fun `tabs and dishes are told apart and keep Google's order`() {
        val chips = PhotoChipsParser.parse(reply)
        assertEquals(listOf("All", "Latest", "Menu", "Fried rice", "Pad thai", "Street View & 360"), chips.map { it.label })
        assertEquals(listOf(false, false, false, true, true, false), chips.map { it.dish })
        assertEquals("CgIYIQ==", chips[2].token)
        assertEquals("https://lh3.googleusercontent.com/c=w200-h200-n-k-no", chips[2].thumbUrl)
    }

    @Test fun `a reply without chips or with junk gives nothing`() {
        assertTrue(PhotoChipsParser.parse("").isEmpty())
        assertTrue(PhotoChipsParser.parse(")]}'\n\n[[1,2,3]]").isEmpty())
        assertTrue(PhotoChipsParser.parse("<html>blocked</html>").isEmpty())
    }

    @Test fun `the Menu tab request carries the Menu token and the All request does not`() {
        val menu = SearchPhotosParser.requestBody("0xabc:0xdef", null, SearchPhotosParser.FILTER_MENU)
        assertTrue(menu.contains("CgIYIQ=="))
        assertFalse(menu.contains("CgIgAQ=="))
        val all = SearchPhotosParser.requestBody("0xabc:0xdef")
        assertTrue(all.contains("CgIgAQ=="))
        assertFalse(all.contains("CgIYIQ=="))
    }

    @Test fun `a next page keeps the filter`() {
        val b = SearchPhotosParser.requestBody("0xabc:0xdef", "NEXT123", SearchPhotosParser.FILTER_MENU)
        assertTrue(b.contains("NEXT123"))
        assertTrue(b.contains("CgIYIQ=="))
        assertNull(PhotoChipsParser.parse("[[[\"CgIYIQ==\"]]]").firstOrNull())
    }
}
