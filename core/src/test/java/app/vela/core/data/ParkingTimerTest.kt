package app.vela.core.data

import app.vela.core.model.ParkingTimer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ParkingTimerTest {
    private val t0 = 1_800_000_000_000L
    private val min = 60_000L

    @Test fun `the minutes left are rounded up and end at the end`() {
        val t = ParkingTimer.start(60, t0)
        assertEquals(60, t.minutesLeft(t0))
        assertEquals(60, t.minutesLeft(t0 + 1_000))
        assertEquals(1, t.minutesLeft(t0 + 60 * min - 1))
        assertNull(t.minutesLeft(t0 + 60 * min))
    }

    @Test fun `more time counts from the end, and from now once that has passed`() {
        val t = ParkingTimer.start(60, t0, "Level 2")
        assertEquals(70, t.extended(15, t0 + 5 * min).minutesLeft(t0 + 5 * min))
        val late = t.copy(alerted = true).extended(15, t0 + 90 * min)
        assertEquals(15, late.minutesLeft(t0 + 90 * min))
        assertFalse("it alarms again", late.alerted)
        assertEquals("Level 2", late.note)
    }

    @Test fun `a timer is one minute to a day long`() {
        assertEquals(1, ParkingTimer.start(0, t0).minutesLeft(t0))
        assertEquals(ParkingTimer.MAX_MIN, ParkingTimer.start(99_999, t0).minutesLeft(t0))
    }

    @Test fun `the timer and its note stay out of a settings backup`() {
        assertTrue(SettingsBackup.skip("parking_timer"))
        assertFalse(SettingsBackup.skip("parking_lat"))
    }

    @Test fun `a note names the level, the zone and the stall`() {
        assertEquals(ParkingNote("B2", "C", "214"), ParkingNote.parse("Level B2, Zone C, Stall 214"))
        assertEquals(ParkingNote("3", null, "18A"), ParkingNote.parse("floor 3 #18A"))
        assertEquals(ParkingNote(null, null, "7"), ParkingNote.parse("Bay 7 by the elevator"))
        assertEquals(ParkingNote(), ParkingNote.parse("Next to the pharmacy"))
        assertEquals(ParkingNote(), ParkingNote.parse(""))
    }
}
