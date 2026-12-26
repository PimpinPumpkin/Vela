package app.vela.core.data.google.parse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Google Search's inline popular-times week ([SearchPopularTimesParser]). */
class SearchPopularTimesParserTest {
    private fun dayJson(dow: Int, hours: List<Pair<Int, Int>>, note: String = "Usually not too busy"): String {
        val hs = hours.joinToString(",") { (h, pct) -> """[$h,[$pct,null,"label","$note",null,"time"]]""" }
        return """[$dow,[[$hs]]]"""
    }

    @Test fun parsesFullWeekEmbeddedInHtmlAndAfterMidnightHours() {
        val week = (1..7).joinToString(",", prefix = "[", postfix = "]") { dow ->
            val hours = if (dow == 6) listOf(22 to 80, 24 to 45, 25 to 20) else listOf(9 to 30, 13 to 75)
            // Include a bracket inside a string literal to verify matchBracket skips strings.
            dayJson(dow, hours, note = "Busy [peak]")
        }
        val html = "<html><script>var x = {\"a\":1, \"pt\":$week, \"b\":2};</script></html>"

        val parsed = SearchPopularTimesParser.parse(html)
        assertNotNull(parsed)
        assertEquals(7, parsed!!.days.size)
        assertEquals((1..7).toList(), parsed.days.map { it.dayOfWeek })
        assertEquals(30, parsed.days[0].hours.first { it.hour == 9 }.occupancy)
        assertEquals(75, parsed.days[0].hours.first { it.hour == 13 }.occupancy)

        val sat = parsed.days.first { it.dayOfWeek == 6 }
        assertEquals(listOf(22 to 80, 0 to 45, 1 to 20), sat.hours.map { it.hour to it.occupancy })
    }

    @Test fun parsesWeekWhenClosedOnMonday() {
        val rest = (2..7).joinToString(",") { dow -> dayJson(dow, listOf(10 to 40, 14 to 85)) }
        val html = "<div>noise</div><script>[[1,[null,1]],$rest]</script>"

        val parsed = SearchPopularTimesParser.parse(html)
        assertNotNull(parsed)
        assertEquals(7, parsed!!.days.size)
        assertTrue(parsed.days[0].hours.isEmpty())
        assertEquals(40, parsed.days[1].hours[0].occupancy)
    }

    @Test fun hasWeekSeesAWeekThatStartsOpenOrClosedOnMonday() {
        val open = (1..7).joinToString(",", prefix = "[", postfix = "]") { dow -> dayJson(dow, listOf(10 to 40)) }
        val closedMonday = "[[1,[null,1]]," + (2..7).joinToString(",") { dow -> dayJson(dow, listOf(10 to 40)) } + "]"
        assertTrue(SearchPopularTimesParser.hasWeek("<script>$open</script>"))
        assertTrue(SearchPopularTimesParser.hasWeek("<script>$closedMonday</script>"))
        assertFalse(SearchPopularTimesParser.hasWeek("<html>enablejs?sei=abc</html>"))
    }

    @Test fun rejectsAllZeroIncompleteOrMissingWeek() {
        val zeros = (1..7).joinToString(",", prefix = "[", postfix = "]") { dow -> dayJson(dow, listOf(9 to 0, 10 to 0)) }
        assertNull(SearchPopularTimesParser.parse("<script>$zeros</script>"))

        val shortWeek = (1..5).joinToString(",", prefix = "[", postfix = "]") { dow -> dayJson(dow, listOf(9 to 50)) }
        assertNull(SearchPopularTimesParser.parse("<script>$shortWeek</script>"))

        assertNull(SearchPopularTimesParser.parse("<html><body>no histogram here</body></html>"))
    }
}
