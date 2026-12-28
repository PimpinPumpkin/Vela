package app.vela.core.data.transit

import app.vela.core.model.LatLng
import app.vela.core.model.StopDeparture
import app.vela.core.model.StopDepartureLine
import app.vela.core.model.StopDepartures
import app.vela.core.model.TransitMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which runs stand for a stop's lines and what is drawn of them (Davis fixture). */
class StopLinesTest {
    private fun line(label: String?, to: String?, color: String?, vararg runs: Pair<String?, Long>, mode: TransitMode = TransitMode.BUS) =
        StopDepartureLine(label = label, headsign = to, colorHex = color, mode = mode, upcoming = runs.map { (id, at) -> StopDeparture(epochSec = at, tripId = id) })

    @Test fun oneRunForEachLineAndDirectionTheSoonestFirst() {
        val board = StopDepartures(
            "Elm St", listOf(
                line("B", "Campus", "FF0000", null to 5L, "b1" to 90L, "b2" to 95L),
                line("A", "Mall", null, "a1" to 40L),
                line("a", "mall", null, "a9" to 80L), // the same line at another bay
                line("A", "Campus", null, "a2" to 60L),
                line(null, "Nowhere", null, "x" to 1L),
                line("C", "No trip id", null, null to 1L),
            ),
        )
        assertEquals(listOf("a1", "a2", "b1"), StopLines.runs(board).map { it.tripId })
    }

    @Test fun atMostEightLines() {
        assertEquals(StopLines.MAX_LINES, StopLines.runs(StopDepartures("Hub", (1..20).map { line("$it", "x", null, "t$it" to it.toLong()) })).size)
    }

    private val out = listOf(LatLng(38.540, -121.740), LatLng(38.545, -121.740), LatLng(38.550, -121.740), LatLng(38.550, -121.730))

    @Test fun theOtherDirectionOnTheSameStreetIsDrawnOnce() {
        val runs = listOf(StopLines.Run("A", "#00ff00", TransitMode.BUS, "a1"), StopLines.Run("A", "#00ff00", TransitMode.BUS, "a2"), StopLines.Run("B", null, TransitMode.TRAIN, "b1"))
        val back = out.reversed().map { LatLng(it.lat, it.lng + 0.0002) } // the other curb, 17 m over
        val lines = StopLines.lines(runs, mapOf("a1" to out, "a2" to back, "b1" to out))
        assertEquals(listOf("A" to "00ff00", "B" to "7E57C2"), lines.map { it.name to it.color })
        val elsewhere = out.map { LatLng(it.lat, it.lng + 0.01) }
        assertEquals(2, StopLines.lines(runs.take(2), mapOf("a1" to out, "a2" to elsewhere)).size)
    }

    @Test fun aLineWithNoPathIsLeftOut() {
        val runs = listOf(StopLines.Run("A", null, TransitMode.BUS, "a1"), StopLines.Run("B", "not a color", TransitMode.BUS, "b1"))
        assertEquals(listOf("4285F4"), StopLines.lines(runs, mapOf("a1" to listOf(out[0]), "b1" to out)).map { it.color })
        assertTrue(StopLines.lines(runs, emptyMap()).isEmpty())
    }
}
