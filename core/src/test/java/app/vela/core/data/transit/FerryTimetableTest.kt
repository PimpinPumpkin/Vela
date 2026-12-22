package app.vela.core.data.transit

import app.vela.core.data.transit.Transitous.MapStop
import app.vela.core.data.transit.Transitous.StPlace
import app.vela.core.data.transit.Transitous.StopTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** How a ferry terminal's days are paged into one board. */
class FerryTimetableTest {
    private val t0 = Instant.parse("2026-12-22T15:00:00Z").epochSecond
    private val day = 86_400L
    private fun stop(vararg siblings: String) = MapStop(name = "Ferry Terminal", stopId = "sf_1", lat = 37.7956, lon = -122.3934, siblingIds = siblings.toList())
    private fun sailing(sec: Long, to: String = "Larkspur", mode: String = "FERRY", liveDelay: Long = 0) = StopTime(
        place = StPlace(departure = Instant.ofEpochSecond(sec + liveDelay).toString(), scheduledDeparture = Instant.ofEpochSecond(sec).toString(), tz = "America/Los_Angeles"),
        mode = mode, realTime = liveDelay != 0L, headsign = to, routeShortName = "GGF", tripId = "t$sec",
    )

    /** A sailing every 6 hours; each page holds three and starts at the time asked for. */
    private fun page(from: Long) = (0L..40L).map { t0 + it * 6 * 3_600 }.filter { it >= from }.take(3).map { sailing(it) }

    @Test fun pagesAreFollowedToTheEndOfTheWindowAndASharedSailingCountsOnce() {
        val asked = ArrayList<Long>()
        val board = Transitous.ferryTimetable(stop(), t0, t0 + day) { _, at -> asked += at; page(at) }!!
        assertEquals(listOf(0L, 6L, 12L, 18L), board.lines.single().upcoming.map { (it.epochSec!! - t0) / 3_600 })
        assertEquals(listOf(0L, 12L), asked.map { (it - t0) / 3_600 })
    }

    @Test fun aFailedPageKeepsWhatCameBeforeIt() {
        var n = 0
        val part = Transitous.ferryTimetable(stop(), t0, t0 + 3 * day) { _, at -> if (n++ == 1) null else page(at) }
        org.junit.Assert.assertTrue("what came before the failure", part!!.lines.isNotEmpty())
        assertNull("nothing before it", Transitous.ferryTimetable(stop(), t0, t0 + 3 * day) { _, _ -> null })
    }

    @Test fun aTerminalWithManyIdsStaysUnderTheRequestLimit() {
        var n = 0
        Transitous.ferryTimetable(stop("a", "b", "c", "d"), t0, t0 + 30 * day) { _, at -> n++; page(at) }
        assertEquals(6, n)
    }

    @Test fun onlyFerriesAtTheirScheduledTimes() {
        val board = Transitous.ferryTimetable(stop(), t0, t0 + day) { _, _ -> listOf(sailing(t0 + 600, liveDelay = 300), sailing(t0 + 900, to = "Downtown", mode = "BUS")) }!!
        val only = board.lines.single().upcoming.single()
        assertEquals(t0 + 600, only.epochSec)
        assertTrue(!only.realtime)
        assertNull(Transitous.ferryTimetable(stop(), t0, t0 + day) { _, _ -> emptyList() })
    }
}
