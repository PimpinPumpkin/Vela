package app.vela.core.airport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AirportDisplayTest {
    private fun cp(name: String, lo: Int? = null, hi: Int? = null, status: CheckpointStatus = CheckpointStatus.OPEN, kind: CheckpointKind = CheckpointKind.SECURITY, note: String? = null) =
        Checkpoint(name = name, minMinutes = lo, maxMinutes = hi, status = status, kind = kind, note = note)

    private fun wait(vararg c: Checkpoint, at: Long = 1_000L) = AirportWait("YVR", c.toList(), "catsa-acsta.gc.ca", at)

    @Test fun `range text reads like the source`() {
        assertEquals("< 5 min", cp("a", 0, 5).rangeText())
        assertEquals("10\u201320 min", cp("a", 10, 20).rangeText())
        assertEquals("19 min", cp("a", 19, 19).rangeText())
        assertEquals("30+ min", cp("a", 30, null).rangeText())
        assertEquals("12 min", cp("a", null, 12).rangeText())
        assertEquals("< 1 min", cp("a", 0, 0).rangeText())
        assertNull(cp("a").rangeText())
    }

    @Test fun `a qualitative word is capitalized`() {
        assertEquals("Low", cp("a", note = "low").noteText())
        assertNull(cp("a", note = "  ").noteText())
    }

    @Test fun `the chip figure is the worst open screening checkpoint`() {
        val w = wait(cp("dom", 0, 5), cp("intl", 10, 20), cp("closed", 40, 50, status = CheckpointStatus.CLOSED), cp("pass", 60, 70, kind = CheckpointKind.PASSPORT))
        assertEquals(WaitFigure(20, false), w.chipFigure())
    }

    @Test fun `an open ended wait is flagged and no number means no chip`() {
        assertEquals(WaitFigure(30, true), wait(cp("a", 30, null)).chipFigure())
        assertNull(wait(cp("a", note = "low")).chipFigure())
        assertNull(wait(cp("a", status = CheckpointStatus.UNKNOWN)).chipFigure())
    }

    @Test fun `freshness window`() {
        val w = wait(cp("a", 0, 5), at = 1_000L)
        assertTrue(w.isFresh(1_000L + AIRPORT_SHOW_MAX_AGE_MS))
        assertFalse(w.isFresh(1_001L + AIRPORT_SHOW_MAX_AGE_MS))
        assertFalse(w.isFresh(500L))
    }

    @Test fun `rows list open first then unknown then closed keeping source order`() {
        val w = wait(cp("closed", status = CheckpointStatus.CLOSED), cp("none", status = CheckpointStatus.UNKNOWN), cp("b", 5, 10), cp("a", 0, 5))
        assertEquals(listOf("b", "a", "none", "closed"), w.displayRows().map { it.name })
    }
}
