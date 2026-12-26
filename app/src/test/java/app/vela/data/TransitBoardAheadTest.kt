package app.vela.data

import app.vela.core.model.StopDeparture
import app.vela.core.model.StopDepartureLine
import app.vela.core.model.StopDepartures
import app.vela.core.model.TransitMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A board seen earlier, shown while the new one is asked (SPEC 8, Stops and boards). */
class TransitBoardAheadTest {
    private fun line(label: String, vararg at: Long) = StopDepartureLine(label = label, mode = TransitMode.BUS, headsign = "Memorial Union", upcoming = at.map { StopDeparture(clockText = "$it", epochSec = it, realtime = true) })

    @Test fun `only what still lies ahead is left, and nothing of it is live`() {
        val seen = StopDepartures("5th St & G St", listOf(line("42A", 100, 400, 900), line("A", 100, 200)))
        val now = TransitBoardCache.ahead(seen, 300)!!
        assertEquals(listOf("42A"), now.lines.map { it.label })
        assertEquals(listOf(400L, 900L), now.lines[0].upcoming.map { it.epochSec })
        assertTrue(now.lines[0].upcoming.none { it.realtime })
        assertEquals("5th St & G St", now.stationName)
    }

    @Test fun `with every bus gone, or no times in it, there is nothing to show`() {
        assertNull(TransitBoardCache.ahead(StopDepartures("x", listOf(line("42A", 100))), 300))
        assertNull(TransitBoardCache.ahead(StopDepartures("x", listOf(StopDepartureLine(label = "A", mode = TransitMode.BUS, headsign = null, upcoming = listOf(StopDeparture(clockText = "soon"))))), 300))
    }
}
