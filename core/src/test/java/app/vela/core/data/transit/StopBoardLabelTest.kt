package app.vela.core.data.transit

import app.vela.core.model.StopDeparture
import app.vela.core.model.StopDepartureLine
import app.vela.core.model.StopDepartures
import app.vela.core.model.TransitMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Google writes a route as "653 Tigermoth"; the open feed has "653". Synthetic Davis stop. */
class StopBoardLabelTest {
    private val t = 1_800_000_000L

    private fun line(label: String, hs: String, at: Long, color: String? = null, live: Boolean = false) = StopDepartureLine(
        label = label, mode = TransitMode.BUS, headsign = hs, colorHex = color, textColorHex = color?.let { "#ffffff" },
        upcoming = listOf(StopDeparture(epochSec = at, realtime = live, delayMin = if (live) 2 else null)),
    )

    private val open = StopDepartures(lines = listOf(line("653", "Downtown Davis (G)", t), line("S5", "Memorial Union", t + 60), line("Route 14", "Campus", t + 120)))
    private val google = StopDepartures(
        lines = listOf(
            line("653 Tigermoth", "Downtown", t, "#ca1517", live = true),
            line("S5 Circle Line", "Memorial", t + 60, "#b21c1c"),
            line("Route 14 Express", "Campus", t + 120, "#123456"),
        ),
    )

    @Test fun `a code with a name after it matches the bare code and colors it`() {
        val m = StopBoardMerge.merge(open, google)
        assertEquals(4, m.lines.size) // "Route 14 Express" has no digit code: stays its own added line
        assertEquals("#ca1517", m.lines.first { it.label == "653" }.colorHex)
        assertEquals("#b21c1c", m.lines.first { it.label == "S5" }.colorHex)
        assertEquals(true, m.lines.first { it.label == "653" }.upcoming.single().realtime)
    }

    @Test fun `a word without a digit is never a route code`() {
        assertEquals(listOf("route 14"), StopBoardMerge.labelKeys("Route 14"))
        assertEquals(listOf("653 tigermoth", "653"), StopBoardMerge.labelKeys("653 Tigermoth"))
        assertNull(StopBoardMerge.merge(open, google).lines.first { it.label == "Route 14" }.colorHex)
    }

    @Test fun `a route Google has no color for stays neutral`() {
        val m = StopBoardMerge.merge(open, StopDepartures(lines = listOf(line("653 Tigermoth", "Downtown", t))))
        assertNull(m.lines.first { it.label == "653" }.colorHex)
    }

    @Test fun `stands arriving one by one give the same board as all at once and never double rows`() {
        val a = StopDepartures(lines = listOf(google.lines[0]))
        val b = StopDepartures(lines = listOf(google.lines[1]))
        val step1 = StopBoardMerge.merge(open, StopBoardMerge.combineStands(listOf(a, null)))
        val step2 = StopBoardMerge.merge(open, StopBoardMerge.combineStands(listOf(a, b)))
        assertNull(step1.lines.first { it.label == "S5" }.colorHex)
        assertNotNull(step2.lines.first { it.label == "S5" }.colorHex)
        assertEquals(step2.lines.sumOf { it.upcoming.size }, open.lines.sumOf { it.upcoming.size })
        assertEquals(step1.lines.first { it.label == "653" }.colorHex, step2.lines.first { it.label == "653" }.colorHex)
    }

    @Test fun `the board cache serves inside the time and lends colors after`() {
        val c = StopGoogleBoardCache(ttlMs = 60_000L)
        c.put("a|b", google, 1_000L)
        assertNotNull(c.fresh("a|b", 60_000L))
        assertNull(c.fresh("a|b", 61_001L))
        assertNotNull(c.any("a|b"))
        assertNull(c.fresh("other", 1_000L))
    }
}
