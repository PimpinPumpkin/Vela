package app.vela.core.data.google.parse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** "Price per person" out of the Search page that popular times already read (no request of its own). */
class MenuPriceParseTest {
    private val dataRow = "x,[\"\$10–20\",\"\$10 to \$20\",120,[[\"E:USD_10_TO_20\",\"\$10–20\",\"\$10 to \$20\",60.5],[\"E:USD_20_TO_30\",\"\$20–30\"]]],y"

    @Test fun `the data row gives the range and the number of reports`() {
        assertEquals("\$10–20" to 120, SearchPopularTimesParser.price(dataRow))
    }

    @Test fun `the block's own markup gives the same`() {
        val html = "<span class=\"GKdNbc\">Price per person:</span><span> \$10–20<span class=\"URF6Fe\"></span><div class=\"BfVpR\"> Reported by 1,200 people</div></span>"
        assertEquals("\$10–20" to 1200, SearchPopularTimesParser.price(html))
    }

    @Test fun `markup inside a script string uses escaped angle brackets`() {
        val esc = "jsl.dh(\"id\",\"\\x3cspan class=\\\"GKdNbc\\\">Price per person:\\x3c/span>\\x3cspan> \$10\\u201320\\x3cspan class=\\\"U\\\">\\x3c/span>\\x3c/span>\")"
        assertEquals("\$10–20", SearchPopularTimesParser.price(esc)?.first)
    }

    @Test fun `a unicode escaped dash is decoded`() {
        val row = "[\"\$10\\u201320\",\"\$10 to \$20\",5,[[\"E:USD_10_TO_20\""
        assertEquals("\$10–20" to 5, SearchPopularTimesParser.price(row))
    }

    @Test fun `no price and no digits give nothing`() {
        assertNull(SearchPopularTimesParser.price("nothing here"))
        assertNull(SearchPopularTimesParser.price("Price per person:</span><span> free </span>"))
    }

    private fun week(): String {
        val day = { d: Int -> "[$d,[[[10,[40,null,\"10am\"]],[11,[80,null,\"11am\"]]]]]" }
        return "[" + (1..7).joinToString(",") { day(it) } + "]"
    }

    @Test fun `a page with a week carries the price on the popular times`() {
        val t = SearchPopularTimesParser.parse("pre " + week() + " mid " + dataRow + " People typically spend 30 min to 1 hr here")!!
        assertEquals("\$10–20", t.priceRange)
        assertEquals(120, t.priceReports)
        assertEquals("30 min to 1 hr", t.timeSpent)
    }

    @Test fun `a page with a week and no price leaves it empty`() {
        val t = SearchPopularTimesParser.parse(week())!!
        assertNull(t.priceRange)
        assertNull(t.priceReports)
    }
}
