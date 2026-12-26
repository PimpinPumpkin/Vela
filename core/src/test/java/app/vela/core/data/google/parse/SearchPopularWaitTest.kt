package app.vela.core.data.google.parse

import org.junit.Assert.assertEquals
import org.junit.Test

/** The hour's wait wording and an "up to" time spent, out of a Search result page. */
class SearchPopularWaitTest {

    private fun fixture() = checkNotNull(javaClass.classLoader!!.getResourceAsStream("google/popular_week_closed_monday_sf.txt")) { "missing fixture" }
        .bufferedReader().readText()

    @Test fun `each hour keeps Google's wait wording`() {
        val tuesday = checkNotNull(SearchPopularTimesParser.parse(fixture())).days.first { it.dayOfWeek == 2 }
        assertEquals("No wait", tuesday.hours.first { it.hour == 17 }.wait)
    }

    @Test fun `an up-to time keeps its words, bold or not`() {
        assertEquals("up to 1.5 hours", SearchPopularTimesParser.timeSpent("People typically spend up to 1.5 hours here"))
        assertEquals("up to 1.5 hours", SearchPopularTimesParser.timeSpent("People typically spend up to <b>1.5 hours</b> here"))
        assertEquals("up to 45 min", SearchPopularTimesParser.timeSpent("People typically spend <b>up to 45 min</b> here"))
    }
}
