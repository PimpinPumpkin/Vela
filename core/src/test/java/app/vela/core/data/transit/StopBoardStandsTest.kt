package app.vela.core.data.transit

import app.vela.core.data.google.parse.StopDeparturesParser
import app.vela.core.model.LatLng
import app.vela.core.model.Place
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
 * A bus stop Google splits into lettered stands: the bare group listing has no
 * departures on its page, the stands do. The resolve must skip the group listing,
 * return the stands nearest first, and their boards combine into one. Candidates are
 * synthetic (Davis); the board fixture is a trimmed real bus-stop reply.
 */
class StopBoardStandsTest {

    private val at = LatLng(38.5449, -121.7405)

    private fun off(northM: Double, eastM: Double) =
        LatLng(at.lat + northM / 111_320.0, at.lng + eastM / (111_320.0 * Math.cos(Math.toRadians(at.lat))))

    private fun listing(name: String, category: String, where: LatLng, fid: String) =
        Place(id = "g:$fid", name = name, location = where, category = category, featureId = fid)

    // The real reply's layout: the group listing ("Bus stop") 28 m out, four "(Stop X)"
    // stands ("Bus station") 2 to 21 m out, and the railway station of the same name.
    private val group = listing("Memorial Union Terminal", "Bus stop", off(21.0, 18.0), "0x1:0x10")
    private val stopA = listing("Memorial Union Terminal (Stop A)", "Bus station", off(11.0, 5.0), "0x1:0xa")
    private val stopB = listing("Memorial Union Terminal (Stop B)", "Bus station", off(0.5, 1.6), "0x1:0xb")
    private val stopC = listing("Memorial Union Terminal (Stop C)", "Bus station", off(-10.5, -1.6), "0x1:0xc")
    private val stopD = listing("Memorial Union Terminal (Stop D)", "Bus station", off(-20.0, -5.8), "0x1:0xd")
    private val rail = listing("Memorial Union Terminal", "Train station", off(1.0, -25.0), "0x1:0xe")

    @Test fun `bus stop skips the group listing and returns the stands nearest first`() {
        val all = listOf(group, stopA, rail, stopB, stopC, stopD)
        val picked = StopBoardResolve.pickAll(all, "Memorial Union Terminal", at.lat, at.lng, busStop = true)
        assertEquals(listOf("0x1:0xb", "0x1:0xc", "0x1:0xa", "0x1:0xd"), picked.map { it.featureId })
        assertEquals("0x1:0xb", StopBoardResolve.pick(all, "Memorial Union Terminal", at.lat, at.lng, busStop = true)?.featureId)
    }

    @Test fun `the group listing still counts when it is the only bus listing`() {
        val picked = StopBoardResolve.pickAll(listOf(group, rail), "Memorial Union Terminal", at.lat, at.lng, busStop = true)
        assertEquals(listOf("0x1:0x10"), picked.map { it.featureId })
    }

    @Test fun `other boards keep the single nearest pick`() {
        val all = listOf(group, stopA, stopB, rail)
        assertEquals(listOf("0x1:0xb"), StopBoardResolve.pickAll(all, "Memorial Union Terminal", at.lat, at.lng).map { it.featureId })
        assertEquals(listOf("0x1:0xe"), StopBoardResolve.pickAll(all, "Memorial Union Terminal", at.lat, at.lng, busStop = false).map { it.featureId })
    }

    @Test fun `direction suffixes are separate stops, not stands`() {
        assertTrue(StopBoardResolve.isStandOf("Memorial Union Terminal (Stop A)", "Memorial Union Terminal"))
        assertTrue(StopBoardResolve.isStandOf("Memorial Union Terminal Stand 3", "Memorial Union Terminal"))
        assertTrue(StopBoardResolve.isStandOf("Memorial Union Terminal - Bay 12", "Memorial Union Terminal"))
        assertFalse(StopBoardResolve.isStandOf("5th at D / Downtown (WB)", "5th at D / Downtown"))
        assertFalse(StopBoardResolve.isStandOf("Memorial Union Terminal", "Memorial Union Terminal"))
        assertFalse(StopBoardResolve.isStandOf("Memorial Union", "Memorial Union Terminal"))
        val wb = listing("5th at D / Downtown (WB)", "Bus stop", off(2.0, 0.0), "0x2:0x1")
        val bare = listing("5th at D / Downtown", "Bus stop", off(15.0, 0.0), "0x2:0x2")
        assertEquals(listOf("0x2:0x1"), StopBoardResolve.pickAll(listOf(bare, wb), "5th at D / Downtown", at.lat, at.lng, busStop = true).map { it.featureId })
    }

    @Test fun `a bus stop searches for its stands`() {
        assertEquals("Memorial Union Terminal bus stop", StopBoardResolve.searchQuery(" Memorial Union Terminal ", true))
        assertEquals("Memorial Union Terminal", StopBoardResolve.searchQuery("Memorial Union Terminal", null))
        assertEquals("Memorial Union Terminal", StopBoardResolve.searchQuery("Memorial Union Terminal", false))
        assertEquals("Davis Bus Depot", StopBoardResolve.searchQuery("Davis Bus Depot", true))
    }

    private fun line(label: String, fill: String?, epoch: Long, live: Boolean = false) = StopDepartureLine(
        label = label, mode = TransitMode.BUS, headsign = "Downtown", colorHex = fill,
        upcoming = listOf(StopDeparture(clockText = "x", epochSec = epoch, realtime = live)),
    )

    @Test fun `stand boards combine into one, soonest first`() {
        val a = StopDepartures(stationName = "Stop A", lines = listOf(line("42A", "#ff0000", 200L, live = true)), zoneId = "America/Los_Angeles")
        val b = StopDepartures(stationName = "Stop B", lines = listOf(line("P", "#00ff00", 100L)), zoneId = null)
        val empty = StopDepartures(stationName = "Stop C", lines = emptyList())
        val c = StopBoardMerge.combineStands(listOf(b, null, empty, a))!!
        assertEquals(listOf("P", "42A"), c.lines.map { it.label })
        assertEquals("America/Los_Angeles", c.zoneId)
        assertNull(StopBoardMerge.combineStands(listOf(null, empty)))
        assertEquals(a, StopBoardMerge.combineStands(listOf(a)))
    }

    @Test fun `combined stand boards color every open route and mark live rows`() {
        val open = StopDepartures(
            stationName = "Memorial Union Terminal",
            lines = listOf(line("42A", null, 200L), line("P", null, 100L), line("Z", null, 300L)),
        )
        val google = StopBoardMerge.combineStands(listOf(
            StopDepartures(lines = listOf(line("P", "#00ff00", 100L))),
            StopDepartures(lines = listOf(line("42A", "#ff0000", 200L, live = true))),
        ))
        val merged = StopBoardMerge.merge(open, google)
        val byLabel = merged.lines.associateBy { it.label }
        assertEquals("#00ff00", byLabel["P"]?.colorHex)
        assertEquals("#ff0000", byLabel["42A"]?.colorHex)
        assertTrue(byLabel["42A"]!!.upcoming.single().realtime)
        // A route no stand serves keeps its row, neutral.
        assertNull(byLabel["Z"]?.colorHex)
        assertEquals(3, merged.lines.sumOf { it.upcoming.size })
    }

    private fun resource(name: String): String =
        checkNotNull(javaClass.classLoader!!.getResourceAsStream("google_stop/$name")) { "missing fixture" }
            .readBytes().toString(Charsets.UTF_8)

    @Test fun `a real bus stand reply parses with pill colors, text colors and live rows`() {
        val d = StopDeparturesParser.parse(resource("bus-board-toronto.txt"))!!
        assertEquals("Bloor St West at Christie St", d.stationName)
        assertEquals("America/Toronto", d.zoneId)
        val labels = d.lines.mapNotNull { it.label }.toSet()
        assertTrue("labels $labels", labels.isNotEmpty() && labels.all { it.startsWith("300") })
        val blue = d.lines.first { it.label == "300B" }
        assertEquals(TransitMode.BUS, blue.mode)
        assertEquals("#ffffff", blue.colorHex)
        assertEquals("#0154a6", blue.textColorHex)
        // The live epoch is 31 s past the timetable: a live row.
        assertTrue(d.lines.flatMap { it.upcoming }.any { it.realtime })
    }

    @Test fun `the group listing of a stand-split stop has no board`() {
        assertNull(StopDeparturesParser.parse(resource("bus-group-no-board.txt")))
    }
}
