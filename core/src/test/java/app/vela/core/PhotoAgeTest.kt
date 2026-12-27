package app.vela.core

import app.vela.core.util.PhotoAge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

/** Google's photo age steps: days under a month, then months, then years. */
class PhotoAgeTest {
    private val today = LocalDate.of(2026, 10, 4)

    @Test fun `days under a month`() {
        assertEquals(PhotoAge.Age(PhotoAge.Unit.DAYS, 22), PhotoAge.of("2026-09-12", today))
        assertEquals(PhotoAge.Age(PhotoAge.Unit.DAYS, 1), PhotoAge.of("2026-10-03", today))
        assertEquals(PhotoAge.Age(PhotoAge.Unit.TODAY, 0), PhotoAge.of("2026-10-04", today))
    }

    @Test fun `months then years`() {
        assertEquals(PhotoAge.Age(PhotoAge.Unit.MONTHS, 3), PhotoAge.of("2026-06-20", today))
        assertEquals(PhotoAge.Age(PhotoAge.Unit.MONTHS, 11), PhotoAge.of("2025-10-20", today))
        assertEquals(PhotoAge.Age(PhotoAge.Unit.YEARS, 1), PhotoAge.of("2025-09-01", today))
        assertEquals(PhotoAge.Age(PhotoAge.Unit.YEARS, 4), PhotoAge.of("2022-02-11", today))
    }

    @Test fun `a month-only date counts from the middle of the month`() {
        assertEquals(PhotoAge.Age(PhotoAge.Unit.DAYS, 19), PhotoAge.of("2026-09", today))
    }

    @Test fun `old cached strings and junk read as null`() {
        assertNull(PhotoAge.of("May 2026", today))
        assertNull(PhotoAge.of("2026-13-01", today))
        assertNull(PhotoAge.of(null, today))
    }
}
