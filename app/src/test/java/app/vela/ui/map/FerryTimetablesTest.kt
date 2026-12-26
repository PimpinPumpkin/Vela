package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.StopDeparture
import app.vela.core.model.StopDepartureLine
import app.vela.core.model.StopDepartures
import app.vela.core.model.TransitMode
import app.vela.data.TransitBoardCache
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A saved ferry timetable: what is left of it, and that a failed save loses nothing (San Francisco's ferry terminal). */
class FerryTimetablesTest {
    @get:Rule val dir = TemporaryFolder()
    private val terminal = LatLng(37.7956, -122.3934)
    private val now = 1_800_000_000L
    private fun line(to: String, vararg at: Long, mode: TransitMode = TransitMode.FERRY) =
        StopDepartureLine(label = "F", mode = mode, headsign = to, upcoming = at.map { StopDeparture(clockText = "x", epochSec = it) })
    private val board = StopDepartures("Ferry Terminal", listOf(line("Larkspur", now - 600, now + 7_200), line("Sausalito", now + 600), line("Gone", now - 600)))

    @Test fun onlySailingsStillToComeAreShownTheNextLineFirst() {
        val left = FerryTimetables.left(board, now)!!
        assertEquals(listOf("Sausalito", "Larkspur"), left.lines.map { it.headsign })
        assertEquals(listOf(now + 7_200), left.lines[1].upcoming.map { it.epochSec })
        assertNull(FerryTimetables.left(board, now + 86_400))
    }

    @Test fun aSavedTimetableOutlivesTheAppAndAFailedUpdateKeepsIt() = runBlocking {
        var reply: StopDepartures? = board
        val asked = ArrayList<Long>()
        fun open() = FerryTimetables(dir.root) { _, from, until -> asked += until - from; reply }
        assertTrue(open().save(terminal, now))
        assertEquals(listOf(3 * 86_400L), asked)
        reply = null
        val again = open()
        assertFalse(again.save(terminal, now))
        assertEquals(2, again.upcoming(LatLng(37.79565, -122.39345), now)!!.board.lines.size)
        assertNull(again.upcoming(LatLng(38.55, -121.74), now))
        again.remove(terminal)
        assertNull(open().upcoming(terminal, now))
    }

    @Test fun aPartThatEndsEarlierDoesNotReplaceAFullerCopy() = runBlocking {
        var reply: StopDepartures? = board
        val t = FerryTimetables(dir.root) { _, _, _ -> reply }
        assertTrue(t.save(terminal, now))
        reply = FerryTimetables.left(board, now)!!.let { b -> b.copy(lines = b.lines.take(1).map { l -> l.copy(upcoming = l.upcoming.take(1)) }) }
        assertFalse(t.save(terminal, now))
        assertEquals(2, t.upcoming(terminal, now)!!.board.lines.size)
        assertTrue("once the copy has run out, anything is better", t.save(terminal, now + 7_300))
    }

    @Test fun theOldestTerminalMakesRoom() {
        val c = TransitBoardCache(dir.newFile("few.json").also { it.delete() }, 2)
        for (i in 0..2) { c.put(37.0 + i, -122.0, board); Thread.sleep(3) }
        assertNull(c.get(37.0, -122.0))
        assertEquals("Ferry Terminal", c.get(39.0, -122.0)!!.board.stationName)
    }

    @Test fun theRowIsForFerriesOnly() {
        assertTrue(FerryTimetables.hasFerry(board))
        assertFalse(FerryTimetables.hasFerry(StopDepartures("Bus stop", listOf(line("Downtown", now, mode = TransitMode.BUS)))))
        assertFalse(FerryTimetables.hasFerry(null))
    }
}
