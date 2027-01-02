package app.vela.core.data.transit

import app.vela.core.model.StopDepartureLine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A Tokyo rail hub's board (Shinjuku Station, one parent id for JR East, Keio, Odakyu, Tokyo Metro
 * and Toei): every operator is listed, a line wears its own colors and its English name beside its
 * code, and a headsign reads as a destination plus a service type. The fixtures are saved
 * `/api/v1/stoptimes` replies for the parent station, one row per (route, headsign):
 * `-en` was asked with `language=en`, `-bilingual` without (the feed's own "JR山手線 JR Yamanote
 * Line" strings).
 */
class TransitousTokyoBoardTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun board(res: String) = Transitous.buildBoard(
        json.decodeFromJsonElement<List<Transitous.StopTime>>(
            json.parseToJsonElement(javaClass.getResourceAsStream("/transitous/$res")!!.bufferedReader().readText())
                .jsonObject["stopTimes"]!!,
        ),
        stationName = "Shinjuku",
    )!!

    private fun line(b: app.vela.core.model.StopDepartures, code: String, name: String? = null): StopDepartureLine =
        b.lines.first { it.label == code && (name == null || it.lineName == name) }

    @Test fun `every operator at the station is on the board`() {
        for (res in listOf("stoptimes-tokyo-shinjuku-en.json", "stoptimes-tokyo-shinjuku-bilingual.json")) {
            val codes = board(res).lines.mapNotNull { it.label }.toSet()
            // JR East (Yamanote, Chuo, Chuo-Sobu), Keio, Odakyu, Tokyo Metro, Toei.
            for (c in listOf("JY", "JC", "JB", "KO", "OH", "M", "E", "S")) assertTrue("$c in $res", c in codes)
        }
    }

    @Test fun `a line wears its feed colors and its English name`() {
        val b = board("stoptimes-tokyo-shinjuku-en.json")
        val yamanote = line(b, "JY")
        assertEquals("Yamanote Line", yamanote.lineName)      // "JR " dropped, the operator is JR East
        assertEquals("#80c747", yamanote.colorHex)
        assertEquals("#000000", yamanote.textColorHex)
        assertEquals("Chūō Rapid Line", line(b, "JC").lineName)
        assertEquals("Marunouchi Line", line(b, "M").lineName)
        assertEquals("Ōedo Line", line(b, "E").lineName)
        // Not the operator's own word: "Odakyu Odawara Line" keeps Odakyu.
        assertEquals("Odakyu Odawara Line", line(b, "OH").lineName)
    }

    @Test fun `the bilingual form reads the same as the English one`() {
        val b = board("stoptimes-tokyo-shinjuku-bilingual.json")
        assertEquals("Yamanote Line", line(b, "JY").lineName)
        assertEquals("Chūō-Sobu Local Line", line(b, "JB").lineName)
        val local = b.lines.first { it.label == "JB" && it.serviceType == "Local" }
        assertTrue(local.destination!!.all { it.code < 0x3000 })            // no CJK left
        assertEquals("Local", local.serviceType)
    }

    @Test fun `two lines sharing a code stay two lines`() {
        val b = board("stoptimes-tokyo-shinjuku-en.json")
        val names = b.lines.filter { it.label == "KO" }.mapNotNull { it.lineName }.toSet()
        assertEquals(setOf("Keiō Line", "Keiō New Line"), names)
        assertEquals(names.size, b.lines.filter { it.label == "KO" }.map { it.lineKey }.toSet().size)
    }

    @Test fun `headsigns split into a destination and a service type`() {
        assertEquals(Transitous.Headsign("Tsudanuma", "Local"), Transitous.splitHeadsign("(Local) Tsudanuma"))
        assertEquals(Transitous.Headsign("Tsudanuma", "Local"), Transitous.splitHeadsign("(普通 Local) 津田沼 Tsudanuma"))
        assertEquals(Transitous.Headsign("Ikebukuro (Outer Loop)", null), Transitous.splitHeadsign("(外回り Outer Loop) 池袋 Ikebukuro"))
        assertEquals(Transitous.Headsign("Inner Loop", null), Transitous.splitHeadsign("内回り Inner Loop"))
        assertEquals(Transitous.Headsign("Aspenview", null), Transitous.splitHeadsign("Aspenview"))
        assertEquals(Transitous.Headsign("Takao", "Chuo Special Rapid"), Transitous.splitHeadsign("(中央特快 Chuo Special Rapid) 高尾 Takao"))
        assertEquals(Transitous.Headsign(null, null), Transitous.splitHeadsign(null))
    }

    @Test fun `a numbered route keeps its number and gets no line name`() {
        // A numbered light-rail route: the short name is the route, the long name lists the ends.
        assertNull(Transitous.lineNameOf("201", "Aspenview / 89 Street Station", "City Transit", "TRAM"))
        // A bus with a letter code is not a rail line either.
        assertNull(Transitous.lineNameOf("B1", "Harbour Loop", "City Bus", "BUS"))
        assertEquals("Elizabeth Line", Transitous.lineNameOf("ELIZ", "Elizabeth Line", "TfL", "SUBWAY"))
    }

    @Test fun `delay and platform come from the stop time`() {
        fun st(dep: String, sched: String, rt: Boolean, track: String?) = Transitous.StopTime(
            place = Transitous.StPlace(departure = dep, scheduledDeparture = sched, tz = "UTC", track = track),
            mode = "SUBWAY", realTime = rt, headsign = "X", routeShortName = "A",
        )
        val b = Transitous.buildBoard(
            listOf(
                st("2026-01-01T10:03:00Z", "2026-01-01T10:00:00Z", true, " 4/5 "),
                st("2026-01-01T10:10:00Z", "2026-01-01T10:10:00Z", true, null),
                st("2026-01-01T10:20:00Z", "2026-01-01T10:20:00Z", false, null),
            ),
            stationName = null,
        )!!
        val deps = b.lines.single().upcoming
        assertEquals(3, deps[0].delayMin); assertEquals("4/5", deps[0].platform)
        assertEquals(0, deps[1].delayMin); assertNull(deps[1].platform)
        assertNull(deps[2].delayMin)                                         // a timetable row has no live delay
    }

    @Test fun `a second feed's copy of a line under a junk name is dropped`() {
        fun st(dep: String, code: String, long: String?, head: String) = Transitous.StopTime(
            place = Transitous.StPlace(departure = dep, scheduledDeparture = dep, tz = "UTC"),
            mode = "SUBWAY", headsign = head, routeShortName = code, routeLongName = long, routeId = code,
        )
        val b = Transitous.buildBoard(
            listOf(
                st("2026-01-01T10:00:00Z", "E", "Ōedo Line", "(Local) Tochomae"),
                st("2026-01-01T10:00:00Z", "Oedo Line", "Oedo Line", "Tochomae"),
                st("2026-01-01T10:00:00Z", "13774114", null, "TOCHOMAE"),
                st("2026-01-01T10:07:00Z", "13774114", null, "OTHER"),   // not a copy: stays
            ),
            stationName = null,
        )!!
        assertEquals(setOf("E", "13774114"), b.lines.mapNotNull { it.label }.toSet())
        assertEquals("OTHER", b.lines.single { it.label == "13774114" }.headsign)
    }
}
