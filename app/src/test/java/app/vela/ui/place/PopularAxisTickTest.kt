package app.vela.ui.place

import app.vela.core.model.DayBusyness
import app.vela.core.model.HourBusyness
import app.vela.core.model.PopularTimes
import org.junit.Assert.assertEquals
import org.junit.Test

/** The popular-times axis starts on a tick label (a place busy from 11 a.m. is drawn from 9). */
class PopularAxisTickTest {
    private fun day(dow: Int, from: Int, to: Int, busyFrom: Int, busyTo: Int) =
        DayBusyness(dow, (from..to).map { HourBusyness(it, if (it in busyFrom..busyTo) 50 else 0) })

    @Test fun `bars from 11 am start the axis at 9am`() {
        assertEquals((9..23).toList(), popularAxis(PopularTimes(listOf(day(6, 6, 23, 11, 23)))).hours)
    }

    @Test fun `bars from 10 am keep the empty hour 9`() {
        assertEquals((9..20).toList(), popularAxis(PopularTimes(listOf(day(6, 6, 23, 10, 20)))).hours)
    }

    @Test fun `the axis never reaches before the data`() {
        assertEquals((7..9).toList(), popularAxis(PopularTimes(listOf(day(6, 7, 9, 8, 9)))).hours)
    }
}
