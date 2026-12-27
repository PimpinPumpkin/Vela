package app.vela.core.data.google.parse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A restaurant closed on Monday opens its week with `[1,[null,1]]`, not an hour list (San Francisco, saved Search page excerpt). */
class SearchPopularClosedDayTest {
    private fun fixture() = checkNotNull(javaClass.classLoader!!.getResourceAsStream("google/popular_week_closed_monday_sf.txt")) { "missing fixture" }
        .readBytes().toString(Charsets.UTF_8)

    @Test fun `a week that starts with a closed Monday is read`() {
        val pt = checkNotNull(SearchPopularTimesParser.parse(fixture()))
        assertEquals(7, pt.days.size)
        assertTrue(pt.days.first { it.dayOfWeek == 1 }.hours.isEmpty())
        assertTrue(pt.days.first { it.dayOfWeek == 2 }.hours.any { it.occupancy > 0 })
    }

    @Test fun `a decimal comma in the time spent is shown with a point`() {
        assertEquals("1.5-3 hours", checkNotNull(SearchPopularTimesParser.parse(fixture())).timeSpent)
        assertEquals("30 min to 2.5 hr", SearchPopularTimesParser.timeSpent("People typically spend 30 min to 2.5 hr here"))
    }

    @Test fun `all days with hours still parse through the first marker`() {
        fun day(dow: Int) = "[$dow,[[[6,[10,null,\"6a\",\"Usually not busy\",null,\"6 AM\"]]]]]"
        val page = (1..7).joinToString(",", "[", "]") { day(it) }
        assertEquals(7, checkNotNull(SearchPopularTimesParser.parse(page)).days.size)
    }
}
