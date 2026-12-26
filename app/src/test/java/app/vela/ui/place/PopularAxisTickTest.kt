package app.vela.ui.place

import app.vela.core.model.DayBusyness
import app.vela.core.model.HourBusyness
import app.vela.core.model.PopularTimes
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The popular-times axis is every hour the data has: a cafe busy from 7 a.m. to 5 p.m. draws 18 slots, 6 a.m. to
 * 11 p.m., centered, and labels neither end.
 */
class PopularAxisTickTest {
    private fun day(dow: Int, from: Int, to: Int, busyFrom: Int, busyTo: Int) =
        DayBusyness(dow, (from..to).map { HourBusyness(it, if (it in busyFrom..busyTo) 50 else 0) })

    @Test fun `bars from 11 am keep the empty hours before them`() {
        assertEquals((6..23).toList(), popularAxis(PopularTimes(listOf(day(6, 6, 23, 11, 23)))).hours)
    }

    @Test fun `empty hours at both ends stay on the axis`() {
        assertEquals((6..23).toList(), popularAxis(PopularTimes(listOf(day(6, 6, 23, 10, 20)))).hours)
    }

    @Test fun `the axis never reaches before the data`() {
        assertEquals((7..9).toList(), popularAxis(PopularTimes(listOf(day(6, 7, 9, 8, 9)))).hours)
    }
}
