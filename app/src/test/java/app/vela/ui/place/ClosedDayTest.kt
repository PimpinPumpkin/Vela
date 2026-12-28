package app.vela.ui.place

import app.vela.core.model.DayBusyness
import app.vela.core.model.HourBusyness
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class ClosedDayTest {
    private val flat = (6..23).map { HourBusyness(it, 0) }
    private val sunday = DayBusyness(7, flat)

    @Test fun `a day with no bars shows what the hours say, in their language`() {
        assertEquals("Closed", closedDayText(sunday, listOf("Saturday: 9 AM–5 PM", "Sunday: Closed"), Locale.US))
        assertEquals("Geschlossen", closedDayText(sunday, listOf("Samstag: 09:00–17:00", "Sonntag: Geschlossen"), Locale.GERMANY))
        assertEquals("Fermé", closedDayText(sunday, listOf("dimanche: Fermé"), Locale.FRANCE))
        assertEquals("Closed", closedDayText(DayBusyness(7, emptyList()), listOf("Sunday: Closed · Christmas Day"), Locale.US))
    }

    @Test fun `the chart stays when the day has bars, is open, or is not in the hours`() {
        assertNull(closedDayText(DayBusyness(7, flat + HourBusyness(5, 12)), listOf("Sunday: Closed"), Locale.US))
        assertNull(closedDayText(sunday, listOf("Sunday: 9 AM–5 PM"), Locale.US))
        assertNull(closedDayText(sunday, listOf("Saturday: Closed"), Locale.US))
        assertNull(closedDayText(sunday, listOf("Sonntag: Geschlossen"), Locale.US))
        assertNull(closedDayText(sunday, emptyList(), Locale.US))
    }
}
