package app.vela.ui.place

import app.vela.core.model.StopDeparture
import app.vela.core.model.StopDepartureLine
import app.vela.core.model.StopDepartures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The board's one list by time (StopBoardUi.kt). */
class StopBoardUiTest {
    private val now = 1_798_000_000L
    private fun line(name: String, vararg minutes: Int) =
        StopDepartureLine(label = name, upcoming = minutes.map { StopDeparture(epochSec = now + it * 60L) })
    private val board = StopDepartures(lines = listOf(line("5", -20, -2, 3, 40), line("14", -5, 1, 90)))
    private fun minutes(l: List<BoardRow>) = l.map { ((it.dep.epochSec!! - now) / 60).toInt() }

    @Test fun `all lines run in one list by time and the ones that left are apart, newest first`() {
        val (gone, next) = boardRows(board, null, now)
        assertEquals(listOf(-2, -5, -20), minutes(gone))
        assertEquals(listOf(1, 3, 40, 90), minutes(next))
    }

    @Test fun `a picked line is alone in the list`() = assertEquals(listOf(1, 90), minutes(boardRows(board, "14", now).second))

    @Test fun `a departure without a time comes last and is never a previous one`() {
        val (gone, next) = boardRows(StopDepartures(lines = listOf(StopDepartureLine(label = "X", upcoming = listOf(StopDeparture())), line("5", 3))), null, now)
        assertEquals(0, gone.size)
        assertNull(next.last().dep.epochSec)
    }

    @Test fun `a clock splits into its face and half of the day`() {
        assertEquals("4:35" to "PM", clockParts("4:35\u202fPM"))
        assertEquals("16:35" to null, clockParts("16:35"))
        assertEquals("" to null, clockParts(null))
    }

    @Test fun `days are counted from today`() {
        assertEquals(0L, boardDay(now, now, null))
        assertEquals(2L, boardDay(now + 48 * 3600, now, null))
    }
}
