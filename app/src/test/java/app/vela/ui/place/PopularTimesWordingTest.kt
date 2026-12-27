package app.vela.ui.place

import app.vela.core.model.HourBusyness
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The popular-times line says "Usually ..." (the typical value), never "right now" (live data is not served). */
class PopularTimesWordingTest {
    private val hours = listOf(HourBusyness(9, 5), HourBusyness(10, 25), HourBusyness(11, 45), HourBusyness(12, 70), HourBusyness(13, 95))

    @Test fun `typical tiers follow Google's wording ladder`() {
        // The steps: 34% not too busy, 52..78% a little busy, 85%+ as busy as it gets (week peak = 100).
        assertEquals(TypicalBusy.NOT_BUSY, typicalBusy(0))
        assertEquals(TypicalBusy.NOT_BUSY, typicalBusy(24))
        assertEquals(TypicalBusy.NOT_TOO_BUSY, typicalBusy(25))
        assertEquals(TypicalBusy.NOT_TOO_BUSY, typicalBusy(34))
        assertEquals(TypicalBusy.NOT_TOO_BUSY, typicalBusy(51))
        assertEquals(TypicalBusy.A_LITTLE_BUSY, typicalBusy(52))
        assertEquals(TypicalBusy.A_LITTLE_BUSY, typicalBusy(61))
        assertEquals(TypicalBusy.A_LITTLE_BUSY, typicalBusy(70))
        assertEquals(TypicalBusy.A_LITTLE_BUSY, typicalBusy(78))
        assertEquals(TypicalBusy.A_LITTLE_BUSY, typicalBusy(81))
        assertEquals(TypicalBusy.AS_BUSY_AS_IT_GETS, typicalBusy(82))
        assertEquals(TypicalBusy.AS_BUSY_AS_IT_GETS, typicalBusy(85))
        assertEquals(TypicalBusy.AS_BUSY_AS_IT_GETS, typicalBusy(100))
    }

    @Test fun `today's chart speaks of the current hour, unpicked`() {
        val line = popularTimesHeadline(hours, isToday = true, currentHour = 11, pickedHour = null)!!
        assertEquals(11, line.hour)
        assertEquals(TypicalBusy.NOT_TOO_BUSY, line.busy)
        assertFalse(line.picked)
    }

    @Test fun `another day has no line until a bar is tapped`() {
        assertNull(popularTimesHeadline(hours, isToday = false, currentHour = 11, pickedHour = null))
        val line = popularTimesHeadline(hours, isToday = false, currentHour = 11, pickedHour = 13)!!
        assertEquals(TypicalBusy.AS_BUSY_AS_IT_GETS, line.busy)
        assertTrue(line.picked)
    }

    @Test fun `a tapped bar wins over the current hour`() {
        val line = popularTimesHeadline(hours, isToday = true, currentHour = 11, pickedHour = 9)!!
        assertEquals(9, line.hour)
        assertEquals(TypicalBusy.NOT_BUSY, line.busy)
        assertTrue(line.picked)
    }

    @Test fun `an hour outside the chart has no line`() {
        assertNull(popularTimesHeadline(hours, isToday = true, currentHour = 3, pickedHour = null))
        // A stale tapped hour (not in this day's bars) falls back to the current hour.
        assertNotNull(popularTimesHeadline(hours, isToday = true, currentHour = 12, pickedHour = 4))
        assertEquals(12, popularTimesHeadline(hours, isToday = true, currentHour = 12, pickedHour = 4)!!.hour)
    }
}
