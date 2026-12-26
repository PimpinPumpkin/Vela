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
 * Stop-board merge + policy. Open boards are built through [Transitous.buildBoard]
 * from trimmed St Albans shapes (scheduled-only, no colors) and synthetic Seattle
 * shapes (colors + realtime); Google boards mirror [StopDeparturesParser] output
 * (labels, colors, realtime, crowding) with delayMin as the parser fix would carry it.
 */
class StopBoardMergeTest {

    private val NOW = 1_783_845_600L

    private fun iso(sec: Long): String = java.time.Instant.ofEpochSecond(sec).toString()

    private fun st(
        route: String, headsign: String, schedOffSec: Long,
        liveOffSec: Long? = null, color: String? = null, tripId: String? = null,
    ) = Transitous.StopTime(
        place = Transitous.StPlace(
            departure = iso(NOW + (liveOffSec ?: schedOffSec)),
            scheduledDeparture = iso(NOW + schedOffSec),
            tz = "Europe/London",
        ),
        mode = "BUS", realTime = liveOffSec != null, headsign = headsign,
        routeShortName = route, routeColor = color, tripId = tripId,
    )

    private fun openBoard(vararg times: Transitous.StopTime): StopDepartures =
        Transitous.buildBoard(times.toList(), stationName = "St Albans City Railway Station", nowMs = NOW * 1000L)!!

    private fun gDep(schedOffSec: Long, realtime: Boolean, delayMin: Int? = null, crowding: String? = null, clock: String? = "10:30 AM") =
        StopDeparture(clockText = clock, epochSec = NOW + schedOffSec, realtime = realtime, crowding = crowding, delayMin = delayMin)

    private fun gLine(label: String, headsign: String, color: String, vararg deps: StopDeparture) =
        StopDepartureLine(label = label, mode = TransitMode.BUS, headsign = headsign, colorHex = color, upcoming = deps.toList())

    /** St Albans shape: 4 routes, scheduled-only, no colors anywhere. */
    private fun stAlbansOpen() = openBoard(
        st("84", "St Peter's Street", 120, tripId = "t84a"),
        st("84", "St Peter's Street", 900, tripId = "t84b"),
        st("301", "Lister Hospital", 180, tripId = "t301a"),
        st("301", "Lister Hospital", 1500, tripId = "t301b"),
        st("302", "Watford", 300, tripId = "t302a"),
        st("725", "Bus Station", 240, tripId = "t725a"),
        st("725", "Bus Station", 2100, tripId = "t725b"),
    )

    /** Google's St Albans board: 301 delayed with crowding, 724 on time (open feed
     *  has no 724 at these times... here it does not know the route at all), 230 unknown. */
    private fun stAlbansGoogle() = StopDepartures(
        stationName = "St Albans City Railway Station",
        lines = listOf(
            gLine("301", "Coreys Mill", "#1a9e9e", gDep(180, realtime = true, delayMin = 1, crowding = "least")),
            gLine("724", "Harlow Town Centre", "#1a9e9e", gDep(60, realtime = true, delayMin = 0, crowding = "least")),
            gLine("230", "Coreys Mill", "#e8710a", gDep(600, realtime = true, delayMin = 2)),
        ),
    )

    /** Seattle shape: every route colored, half the next hour live. */
    private fun seattleOpen() = Transitous.buildBoard(
        listOf(
            st("547", "Downtown", 600, liveOffSec = 600, color = "0b2a5b", tripId = "s1"),
            st("547", "Downtown", 1800, color = "0b2a5b", tripId = "s2"),
            st("H", "Federal Way", 900, liveOffSec = 900, color = "d93838", tripId = "s3"),
            st("5", "Downtown", 1200, color = "f9ab00", tripId = "s4"),
        ),
        stationName = "4th Ave & Union St", nowMs = NOW * 1000L,
    )!!

    @Test
    fun `St Albans shape asks Google - no realtime and no colors`() {
        assertTrue(StopBoardPolicy.needsGoogle(stAlbansOpen(), NOW))
    }

    @Test
    fun `Seattle shape does not ask - colors and enough realtime`() {
        assertFalse(StopBoardPolicy.needsGoogle(seattleOpen(), NOW))
    }

    @Test
    fun `empty board asks Google`() {
        assertTrue(StopBoardPolicy.needsGoogle(null, NOW))
        assertTrue(StopBoardPolicy.needsGoogle(StopDepartures(stationName = "X"), NOW))
    }

    @Test
    fun `matched row keeps open identity and gains only what it lacks`() {
        val merged = StopBoardMerge.merge(stAlbansOpen(), stAlbansGoogle())
        val line301 = merged.lines.first { it.label == "301" }
        val first = line301.upcoming.first { it.tripId == "t301a" }
        // Identity kept: the trip timeline still opens off this row.
        assertEquals("t301a", first.tripId)
        // Taken from Google: realtime, delay, crowding, route color.
        assertTrue(first.realtime)
        assertEquals(1, first.delayMin)
        assertEquals("least", first.crowding)
        assertEquals(NOW + 180 + 60, first.epochSec)
        assertEquals("#1a9e9e", line301.colorHex)
    }

    @Test
    fun `open rows with no Google match stay scheduled and duplicates never appear`() {
        val open = stAlbansOpen()
        val openTotal = open.lines.sumOf { it.upcoming.size }
        val merged = StopBoardMerge.merge(open, stAlbansGoogle())
        // Google matched one 301 row and added 724 + 230: nothing doubled, nothing lost.
        assertEquals(openTotal + 2, merged.lines.sumOf { it.upcoming.size })
        val row725 = merged.lines.first { it.label == "725" }.upcoming.first { it.tripId == "t725a" }
        assertFalse("scheduled-only row must never read live", row725.realtime)
        assertNull(row725.delayMin)
        assertNull(row725.crowding)
    }

    @Test
    fun `Google-only routes are added sorted by effective time`() {
        val merged = StopBoardMerge.merge(stAlbansOpen(), stAlbansGoogle())
        val labels = merged.lines.map { it.label }
        assertTrue(labels.contains("724"))
        assertTrue(labels.contains("230"))
        // Soonest effective departure first: 724 at NOW+60 leads.
        assertEquals("724", merged.lines.first().label)
        // Added rows carry no trip id (no trip timeline) but keep Google live data.
        val added = merged.lines.first { it.label == "230" }.upcoming.single()
        assertNull(added.tripId)
        assertTrue(added.realtime)
        assertEquals(2, added.delayMin)
        assertEquals(NOW + 600 + 120, added.epochSec)
    }

    @Test
    fun `route color from either source reaches every row and the chip`() {
        val merged = StopBoardMerge.merge(stAlbansOpen(), stAlbansGoogle())
        // 301's color came from Google; every 301 line wears it (chips read line colors).
        assertTrue(merged.lines.filter { it.label == "301" }.all { it.colorHex == "#1a9e9e" })
        // A route colored in neither source stays colorless rather than inventing one.
        assertNull(merged.lines.first { it.label == "725" }.colorHex)
    }

    @Test
    fun `open color wins over Google color for the same route`() {
        val open = Transitous.buildBoard(
            listOf(st("5", "Downtown", 300, color = "f9ab00", tripId = "o5")),
            stationName = "S", nowMs = NOW * 1000L,
        )!!
        val google = StopDepartures(
            stationName = "S",
            lines = listOf(gLine("5", "Downtown", "#0000ff", gDep(300, realtime = true, delayMin = 0))),
        )
        val merged = StopBoardMerge.merge(open, google)
        val line = merged.lines.single { it.label == "5" }
        assertEquals("#f9ab00", line.colorHex)
        assertTrue(line.upcoming.single { it.tripId == "o5" }.realtime)
    }

    @Test
    fun `match window is 2 minutes - a 3 minute gap is a different run`() {
        val open = openBoard(st("84", "Garage", 0, tripId = "o84"))
        val google = StopDepartures(
            stationName = "S",
            lines = listOf(
                gLine("84", "Garage", "#123456", gDep(120, realtime = true, delayMin = 0)),
                gLine("84", "Garage", "#123456", gDep(190, realtime = true, delayMin = 0)),
            ),
        )
        val merged = StopBoardMerge.merge(open, google)
        val line84 = merged.lines.filter { it.label == "84" }
        // +120s matched the open row (now live); +190s is a run of its own.
        assertEquals(2, line84.sumOf { it.upcoming.size })
        assertTrue(line84.flatMap { it.upcoming }.any { it.tripId == "o84" && it.realtime })
        assertTrue(line84.flatMap { it.upcoming }.any { it.tripId == null && it.epochSec == NOW + 190L })
    }

    @Test
    fun `headsign similarity breaks ties between same-minute runs`() {
        val open = openBoard(
            st("5", "Downtown", 300, tripId = "dt"),
            st("5", "Uptown", 300, tripId = "up"),
        )
        val google = StopDepartures(
            stationName = "S",
            lines = listOf(gLine("5", "Downtown Seattle", "#f9ab00", gDep(300, realtime = true, delayMin = 1, crowding = "least"))),
        )
        val merged = StopBoardMerge.merge(open, google)
        val byTrip = merged.lines.flatMap { it.upcoming }.associateBy { it.tripId }
        assertTrue(byTrip["dt"]!!.realtime)
        assertEquals("least", byTrip["dt"]!!.crowding)
        assertFalse("the wrong direction must not go live", byTrip["up"]!!.realtime)
    }

    @Test
    fun `null Google board returns the open board with its colors`() {
        val merged = StopBoardMerge.merge(seattleOpen(), null)
        assertEquals(4, merged.lines.sumOf { it.upcoming.size })
        assertEquals("#0b2a5b", merged.lines.first { it.label == "547" }.colorHex)
    }
}
