package app.vela.core.data.transit

import app.vela.core.model.StopDeparture
import app.vela.core.model.StopDepartureLine
import app.vela.core.model.StopDepartures
import app.vela.core.model.TransitMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the REVIEW-A1-1 findings against [StopBoardMerge]:
 * dropped Google rows, value-equality aliasing, greedy misassignment, non-Latin
 * headsigns, and the Google-fallback live shift. Boards are built by hand (no
 * Transitous fixtures) so each failing sequence from the review reads directly.
 */
class StopBoardMergeReviewTest {

    private val T = 1_783_845_600L

    private fun openLine(label: String?, headsign: String, vararg deps: StopDeparture) =
        StopDepartureLine(label = label, mode = TransitMode.BUS, headsign = headsign, upcoming = deps.toList())

    private fun schedDep(epoch: Long, trip: String? = null) =
        StopDeparture(clockText = "x", epochSec = epoch, realtime = false, tripId = trip)

    private fun liveDep(sched: Long, delayMin: Int, crowd: String? = null) =
        StopDeparture(clockText = "x", epochSec = sched, realtime = true, delayMin = delayMin, crowding = crowd)

    @Test
    fun `Google rows without a label or time are added, colors kept`() {
        val open = StopDepartures(
            stationName = "S",
            lines = listOf(openLine("5", "Downtown", schedDep(T, "o5"))),
        )
        val google = StopDepartures(
            stationName = "S",
            lines = listOf(
                StopDepartureLine(
                    label = null, mode = TransitMode.BUS, headsign = "Depot",
                    colorHex = "#123456", textColorHex = "#ffffff",
                    upcoming = listOf(liveDep(T + 300, 1)),
                ),
                StopDepartureLine(
                    label = "  ", mode = TransitMode.BUS, headsign = "Garage",
                    colorHex = "#654321", upcoming = listOf(liveDep(T + 400, 0)),
                ),
                StopDepartureLine(
                    label = "99", mode = TransitMode.BUS, headsign = "Nowhere",
                    upcoming = listOf(StopDeparture(clockText = "x", epochSec = null, realtime = false)),
                ),
            ),
        )
        val merged = StopBoardMerge.merge(open, google)
        // The open row matches nothing; all three Google rows land as added lines.
        assertEquals(1 + 3, merged.lines.sumOf { it.upcoming.size })
        val unlabeled = merged.lines.single { it.label == null }
        assertEquals("#123456", unlabeled.colorHex)
        assertEquals("#ffffff", unlabeled.textColorHex)
        assertEquals(T + 300 + 60, unlabeled.upcoming.single().epochSec)
        assertTrue(merged.lines.any { it.label == "99" && it.upcoming.single().epochSec == null })
        assertTrue("the open row stays scheduled", merged.lines.flatMap { it.upcoming }.single { it.tripId == "o5" }.realtime == false)
    }

    @Test
    fun `equal open departures on different lines enrich independently`() {
        val dep = StopDeparture(clockText = "10:00 AM", epochSec = T, realtime = false)
        val open = StopDepartures(
            stationName = "S",
            lines = listOf(openLine("14", "Downtown", dep), openLine("27", "Downtown", dep.copy())),
        )
        val google = StopDepartures(
            stationName = "S",
            lines = listOf(
                StopDepartureLine(
                    label = "14", mode = TransitMode.BUS, headsign = "Downtown",
                    colorHex = "#111111", upcoming = listOf(liveDep(T, 2, crowd = "least")),
                ),
            ),
        )
        val merged = StopBoardMerge.merge(open, google)
        val l14 = merged.lines.single { it.label == "14" }.upcoming.single()
        val l27 = merged.lines.single { it.label == "27" }.upcoming.single()
        assertTrue(l14.realtime)
        assertEquals(2, l14.delayMin)
        assertEquals(T + 120, l14.epochSec)
        assertFalse("the other line must not inherit the enrichment", l27.realtime)
        assertNull(l27.delayMin)
    }

    @Test
    fun `listing order does not let a poor candidate steal the match`() {
        val open = StopDepartures(
            stationName = "S",
            lines = listOf(openLine("14", "Downtown", schedDep(T, "dt"))),
        )
        // Google lists the wrong-direction run FIRST: greedy matching would spend the
        // open row on it and duplicate Downtown as an added line.
        val google = StopDepartures(
            stationName = "S",
            lines = listOf(
                StopDepartureLine(
                    label = "14", mode = TransitMode.BUS, headsign = "Airport",
                    colorHex = "#aaaaaa", upcoming = listOf(liveDep(T + 60, 2)),
                ),
                StopDepartureLine(
                    label = "14", mode = TransitMode.BUS, headsign = "Downtown",
                    colorHex = "#aaaaaa", upcoming = listOf(liveDep(T, 1, crowd = "least")),
                ),
            ),
        )
        val merged = StopBoardMerge.merge(open, google)
        val mine = merged.lines.flatMap { it.upcoming }.single { it.tripId == "dt" }
        assertTrue(mine.realtime)
        assertEquals(1, mine.delayMin)
        assertEquals("least", mine.crowding)
        val added = merged.lines.flatMap { line -> line.upcoming.map { line.headsign to it } }
            .filter { it.second.tripId == null }
        assertEquals(listOf("Airport"), added.map { it.first })
        assertEquals(2, merged.lines.sumOf { it.upcoming.size })
    }

    @Test
    fun `non-Latin headsigns keep their identity in the tie-break`() {
        assertEquals(0.0, StopBoardMerge.headSim("渋谷", "新宿"), 0.0001)
        assertEquals(1.0, StopBoardMerge.headSim("渋谷", "渋谷"), 0.0001)
    }

    @Test
    fun `non-Latin directions match their own run`() {
        // The wrong direction is listed FIRST: with similarity collapsed to 1.0 for
        // every non-Latin pair, greedy matching would enrich 新宿 from 渋谷's run.
        val open = StopDepartures(
            stationName = "S",
            lines = listOf(
                openLine("5", "新宿", schedDep(T, "shinjuku")),
                openLine("5", "渋谷", schedDep(T, "shibuya")),
            ),
        )
        val google = StopDepartures(
            stationName = "S",
            lines = listOf(
                StopDepartureLine(
                    label = "5", mode = TransitMode.BUS, headsign = "渋谷",
                    colorHex = "#aaaaaa", upcoming = listOf(liveDep(T, 1)),
                ),
            ),
        )
        val merged = StopBoardMerge.merge(open, google)
        val byTrip = merged.lines.flatMap { it.upcoming }.associateBy { it.tripId }
        assertTrue(byTrip["shibuya"]!!.realtime)
        assertFalse("the opposite direction must not go live", byTrip["shinjuku"]!!.realtime)
    }

    @Test
    fun `shiftBoardToLive moves delayed fallbacks to live, nothing else`() {
        val board = StopDepartures(
            stationName = "S",
            lines = listOf(
                openLine(
                    "14", "Downtown",
                    liveDep(T, 10),
                    schedDep(T + 900, "s"),
                    StopDeparture(clockText = "x", epochSec = T + 1200, realtime = true, delayMin = null),
                ),
            ),
        )
        val shifted = StopBoardMerge.shiftBoardToLive(board)
        val deps = shifted.lines.single().upcoming
        assertEquals(T + 600, deps[0].epochSec)
        assertEquals(10, deps[0].delayMin)
        assertEquals(T + 900, deps[1].epochSec)
        assertEquals(T + 1200, deps[2].epochSec)
    }
}
