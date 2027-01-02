package app.vela.core.data.transit

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.StopDeparture
import app.vela.core.model.StopDepartureLine
import app.vela.core.model.StopDepartures
import app.vela.core.model.TransitMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The pairs a St Albans phone run logged: an open-feed rail row with the train number as its short
 * label and the operator as its line name, and Google's row for the same run labeled by the operator.
 */
class StopBoardLiveFixTest {

    private val sched = 1_796_054_220L

    private fun openTrain(headsign: String, vararg deps: StopDeparture) = StopDepartureLine(
        label = "TL371000", lineName = "Thameslink", mode = TransitMode.SUBWAY, headsign = headsign,
        colorHex = "#ff5aa4", textColorHex = "#000000", upcoming = deps.toList(),
    )

    private fun googleTrain(headsign: String, vararg deps: StopDeparture) = StopDepartureLine(
        label = "Thameslink", mode = TransitMode.TRAIN, headsign = headsign,
        colorHex = "#30104d", textColorHex = "#ffffff", upcoming = deps.toList(),
    )

    @Test
    fun `a train number label still meets the operator label through the line name`() {
        val open = StopDepartures(lines = listOf(openTrain("Brighton", StopDeparture("3:57 PM", sched, tripId = "trip1"))))
        val google = StopDepartures(lines = listOf(googleTrain("Brighton",
            StopDeparture("3:58 PM", sched, realtime = true, delayMin = 1, crowding = "less"))))
        val merged = StopBoardMerge.merge(open, google)
        val rows = merged.lines.flatMap { it.upcoming }
        assertEquals("one run, one row (was two: 9 min and 10 min)", 1, rows.size)
        assertEquals("trip1", rows[0].tripId)
        assertTrue(rows[0].realtime)
        assertEquals(1, rows[0].delayMin)
        assertEquals(sched + 60L, rows[0].epochSec)
        assertEquals("less", rows[0].crowding)
    }

    @Test
    fun `an exactly on time live Google row marks the open row live with delay 0`() {
        val open = StopDepartures(lines = listOf(openTrain("Brighton", StopDeparture("3:57 PM", sched, tripId = "trip1"))))
        val google = StopDepartures(lines = listOf(googleTrain("Brighton", StopDeparture("3:57 PM", sched, realtime = true, delayMin = 0))))
        val row = StopBoardMerge.merge(open, google).lines.single().upcoming.single()
        assertTrue(row.realtime)
        assertEquals(0, row.delayMin)
        assertEquals(sched, row.epochSec)
    }

    @Test
    fun `matching runs on the timetable time when the open row already carries a live time`() {
        // The open feed stored 2 minutes late as its epoch, with the delay beside it.
        val open = StopDepartures(lines = listOf(openTrain("Brighton",
            StopDeparture("3:59 PM", sched + 120L, realtime = true, delayMin = 2, tripId = "trip1"))))
        val google = StopDepartures(lines = listOf(googleTrain("Brighton",
            StopDeparture("3:59 PM", sched, realtime = true, delayMin = 2))))
        val rows = StopBoardMerge.merge(open, google).lines.flatMap { it.upcoming }
        assertEquals(1, rows.size)
    }

    @Test
    fun `routeKeys carries both the label and the line name`() {
        assertEquals(setOf("tl371000", "thameslink"), StopBoardMerge.routeKeys(openTrain("Brighton")))
    }

    // -- listing choice: a bus-only board takes the bus listing, not the station of the same name --

    private val at = LatLng(51.7505, -0.3270)

    private fun listing(category: String, fid: String) =
        Place(id = "g:$fid", name = "St Albans City Railway Station", location = at, category = category, featureId = fid)

    @Test
    fun `a bus-only board never takes the railway station listing`() {
        val rail = listing("Train station", "0x1:0x1")
        val bus = listing("Bus stop", "0x2:0x2")
        assertEquals("0x2:0x2", StopBoardResolve.pick(listOf(rail, bus), "St Albans City Railway Station", at.lat, at.lng, busStop = true)?.featureId)
        assertNull(StopBoardResolve.pick(listOf(rail), "St Albans City Railway Station", at.lat, at.lng, busStop = true))
    }

    @Test
    fun `a rail board prefers the station but a bus listing is better than none`() {
        val rail = listing("Train station", "0x1:0x1")
        val bus = listing("Bus stop", "0x2:0x2")
        assertEquals("0x1:0x1", StopBoardResolve.pick(listOf(bus, rail), "St Albans City Railway Station", at.lat, at.lng, busStop = false)?.featureId)
        assertNotNull(StopBoardResolve.pick(listOf(bus), "St Albans City Railway Station", at.lat, at.lng, busStop = false))
        assertEquals("0x2:0x2", StopBoardResolve.pick(listOf(bus), "St Albans City Railway Station", at.lat, at.lng)?.featureId)
    }

    // -- the board zone --

    @Test
    fun `an open board carries its stop zone and a merged one keeps it`() {
        val t = Transitous.StopTime(
            place = Transitous.StPlace(departure = "2026-11-30T15:57:00Z", scheduledDeparture = "2026-11-30T15:57:00Z", tz = "America/Los_Angeles"),
            mode = "BUS", headsign = "Downtown", routeShortName = "301", tripId = "t",
        )
        val board = Transitous.buildBoard(listOf(t), "Spring St", nowMs = 1_796_054_000_000L)!!
        assertEquals("America/Los_Angeles", board.zoneId)
        val google = StopDepartures(lines = listOf(googleTrain("Brighton", StopDeparture("3:57 PM", sched))), zoneId = "Europe/London")
        assertEquals("America/Los_Angeles", StopBoardMerge.merge(board, google).zoneId)
    }
}
