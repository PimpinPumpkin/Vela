package app.vela.core.data.transit

import app.vela.core.data.google.GoogleResponse
import app.vela.core.data.google.at
import app.vela.core.data.google.parse.StopDeparturesParser
import app.vela.core.model.StopDepartureLine
import app.vela.core.model.StopDepartures
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Station boards from saved replies: Davis (the three open-feed parents' stoptimes and Google's board, read together)
 * and Shinjuku (Google's own board). Davis printed "For Davis" on most rows and listed the Coast Starlight and the
 * Thruway bus twice.
 */
class StationBoardRealTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun resource(path: String) = javaClass.getResourceAsStream(path)!!.bufferedReader().readText()

    private fun open(res: String, station: String) = Transitous.buildBoard(
        json.decodeFromJsonElement<List<Transitous.StopTime>>(json.parseToJsonElement(resource("/transitous/$res")).jsonObject["stopTimes"]!!),
        stationName = station,
    )!!

    private fun google(res: String) = StopDeparturesParser.parse(GoogleResponse.parse(resource(res)))!!

    private fun rows(b: StopDepartures): List<Pair<StopDepartureLine, Long>> =
        b.lines.flatMap { l -> l.upcoming.map { l to it.epochSec!! } }

    @Test fun `a feed headsign naming the station itself gives way to the last stop`() {
        val b = open("stoptimes-davis.json", "Davis")
        assertTrue(b.lines.none { it.headsign == "Davis" })
        assertEquals(
            setOf("Oakland Jack London", "Sacramento", "San Jose", "Auburn-Conheim"),
            b.lines.filter { it.label == "CC" }.map { it.destination }.toSet(),
        )
        // The long-distance train is printed by its name, not its number.
        assertEquals(setOf("Seattle", "Los Angeles"), b.lines.filter { it.label == "Coast Starlight" }.map { it.headsign }.toSet())
        assertTrue(b.lines.none { it.label == "14" || it.label == "11" })
        // The same run from two of the station's feeds is one row.
        assertEquals(rows(b).size, rows(b).distinctBy { it.first.label to it.second }.size)
    }

    @Test fun `Google's pill names are read whole`() {
        val g = google("/google/station_board_davis.json")
        assertEquals(setOf("CC", "Coast Starlight", "Amtrak Thruway Connecting Service"), g.lines.map { it.label }.toSet())
    }

    @Test fun `Davis merged lists every train once, under Google's names`() {
        val o = open("stoptimes-davis.json", "Davis")
        val m = StopBoardMerge.merge(o, google("/google/station_board_davis.json"))
        assertEquals("one departure per minute here", rows(m).size, rows(m).distinctBy { it.second }.size)
        // Google has two Sacramento trains and three later buses the open rows lack.
        assertEquals(rows(o).size + 5, rows(m).size)
        val cc = m.lines.filter { it.label == "CC" }
        assertTrue("Google prints the code alone", cc.all { it.lineName == null })
        assertEquals(setOf("CC"), cc.map { it.lineKey }.toSet())
        assertEquals(setOf("Oakland", "Sacramento", "San Jose", "Auburn"), cc.map { it.destination ?: it.headsign }.toSet())
        assertTrue(m.lines.none { it.label == "Thruway 3" })
        assertTrue(m.lines.any { it.label == "Amtrak Thruway Connecting Service" && it.headsign == "Stockton" })
    }

    @Test fun `a Japanese station's board reads line names and feed headsigns`() {
        val g = google("/google/station_board_shinjuku.json")
        val labels = g.lines.map { it.label }
        assertFalse(labels.contains(null))
        assertTrue(labels.containsAll(listOf("Ch\u016b\u014d Line", "Ch\u016b\u014d-S\u014dbu Line(Local)")))
        assertTrue(g.lines.all { it.headsign!!.startsWith("For ") })
        // The open feed's names meet Google's: accents apart, "Chuo Line" is "Ch\u016b\u014d Line".
        assertEquals(StopBoardMerge.normRoute("Chuo Line"), StopBoardMerge.normRoute("Ch\u016b\u014d Line"))
        // A Japanese rail code is not a long-distance train number: the feed's board keeps it.
        assertTrue(open("stoptimes-tokyo-shinjuku-en.json", "Shinjuku").lines.any { it.label == "JY" && it.lineName == "Yamanote Line" })
    }
}
