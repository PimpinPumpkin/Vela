package app.vela.ui.place

import app.vela.core.model.DayBusyness
import app.vela.core.model.HourBusyness
import app.vela.core.model.PopularTimes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The popular-times card's pure parts: the pager's day order, the x-axis span and the two hour spellings. */
class PopularTimesUiTest {
    private fun day(dow: Int, from: Int, to: Int, busyFrom: Int, busyTo: Int) =
        DayBusyness(dow, (from..to).map { HourBusyness(it, if (it in busyFrom..busyTo) 50 else 0) })

    @Test fun `pages run Sunday first then Monday to Saturday`() {
        val pt = PopularTimes((1..7).map { day(it, 6, 23, 10, 20) })
        assertEquals(listOf(7, 1, 2, 3, 4, 5, 6), popularDayOrder(pt).map { it.dayOfWeek })
    }

    @Test fun `a mall's axis is every hour of its data`() {
        // Data 6 a.m. to 11 p.m., bars 10 a.m. to 8 p.m. (Saturday), 10 a.m. to 6 p.m. (Sunday).
        val pt = PopularTimes(listOf(day(6, 6, 23, 10, 20), day(7, 6, 23, 10, 18)))
        assertEquals((6..23).toList(), popularAxis(pt).hours)
    }

    @Test fun `a place with bars all day keeps its whole sequence`() {
        val pt = PopularTimes(listOf(DayBusyness(6, (4..23).map { HourBusyness(it, 30) } + (0..3).map { HourBusyness(it, 5) })))
        val axis = popularAxis(pt).hours
        assertEquals(24, axis.size)
        assertEquals(4, axis.first())
        assertEquals(3, axis.last())
    }

    @Test fun `no bars at all keeps the data sequence and no data gives an empty axis`() {
        assertEquals((6..9).toList(), popularAxis(PopularTimes(listOf(day(1, 6, 9, 99, 99)))).hours)
        assertTrue(popularAxis(PopularTimes(emptyList())).hours.isEmpty())
    }

    @Test fun `hour spellings`() {
        val us = java.util.Locale.ENGLISH
        assertEquals("3 p.m.", hourWords(15, false, us))
        assertEquals("12 a.m.", hourWords(0, false, us))
        assertEquals("12 p.m.", hourWords(12, false, us))
        assertEquals("15:00", hourWords(15, true, us))
        assertEquals("9 AM", hourWords(9, false, java.util.Locale.US))
        assertEquals("9am", axisLabel(9, false, us))
        assertEquals("12pm", axisLabel(12, false, us))
        assertEquals("12am", axisLabel(0, false, us))
        assertEquals("9a", axisLabel(9, false, java.util.Locale.US))
        assertEquals("12p", axisLabel(12, false, java.util.Locale.US))
        assertEquals("21", axisLabel(21, true))
    }
}
