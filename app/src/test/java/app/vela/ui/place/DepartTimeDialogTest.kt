package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Test

class DepartTimeDialogTest {
    @Test fun aLeaveTimeNobodyMovedIsLeaveNow() {
        assertEquals(0, timeDialogMode(tab = 1, atNow = true))
        assertEquals(1, timeDialogMode(tab = 1, atNow = false))
        assertEquals(2, timeDialogMode(tab = 2, atNow = true))
        assertEquals(3, timeDialogMode(tab = 3, atNow = true))
    }

    @Test fun theWheelsRowsAreTheHoursOfEitherClock() {
        assertEquals(0, timeDialogHour(0, pm = false)) // 12 AM
        assertEquals(12, timeDialogHour(0, pm = true)) // 12 PM
        assertEquals(23, timeDialogHour(11, pm = true))
        assertEquals(17, timeDialogHour(17, pm = null))
    }
}
