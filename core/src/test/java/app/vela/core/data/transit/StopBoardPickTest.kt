package app.vela.core.data.transit

import app.vela.core.config.Calibration
import app.vela.core.model.LatLng
import app.vela.core.model.StopDeparture
import app.vela.core.model.StopDepartureLine
import app.vela.core.model.StopDepartures
import app.vela.core.model.TransitMode
import app.vela.core.source.LiveSources
import app.vela.core.source.SourceHealth
import app.vela.core.source.SourceAnswer
import app.vela.core.source.liveBoard
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant

/** Several stops of one name: a place gets the board of its own one. Recorded replies of Transitous (Euston) and Transport for London. */
class StopBoardPickTest {
    @get:Rule val tmp = TemporaryFolder()

    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
    private fun res(name: String) = javaClass.getResource(name)!!.readText()
    private val euston by lazy { json.decodeFromString<List<Transitous.MapStop>>(res("/transitous/board-euston-stops.json")) }
    private val buses by lazy { euston.filter { "BUS" in it.modes } }

    @Test fun `the letter of a stand is read, a direction or a plain name is not`() {
        assertEquals(listOf("E", "3", "2", "AZ"), listOf("Euston Station (Stop E)", "Main Street, Stand 3", "Ferry Terminal @ Bay 2", "Euston Station (Stop AZ)").map { StopBoardPick.standOf(it) })
        for (n in listOf("Euston Station", "5th St & G St (NB)", "Main St (Stop NB)", "Baker Street", "Bus stop", null)) assertNull(n, StopBoardPick.standOf(n))
        assertEquals("E", StopBoardPick.standOfId("gb-dft-bods_490000077E"))
        assertNull(StopBoardPick.standOfId("gb-dft-bods_9400ZZLUEUS2"))
    }

    @Test fun `every lettered stop of Euston is itself, also when another one is nearer`() {
        fun ids(name: String, lat: Double = 51.52777, lng: Double = -0.1317) = StopBoardPick.stand(buses, lat, lng, name)?.ids
        for (c in listOf("B", "C", "D", "E", "H", "AZ")) assertEquals(listOf("gb-dft-bods_490000077$c"), ids("Euston Station (Stop $c)"))
        assertEquals(listOf("gb-dft-bods_490000077E"), ids("Euston Station (Stop E)", 51.52770, -0.13231)) // the point lies on stop D
        assertEquals(listOf("gb-dft-bods_490000077G"), ids("Euston Bus Station (Stop G)"))
        assertNull(ids("Euston Station"))
        assertNull(ids("Euston Station (Stop Q)"))
        assertNull(ids("Warren Street (Stop E)"))
    }

    @Test fun `a feed without letters gives the stop at that very spot`() {
        val plain = listOf(Transitous.MapStop(name = "Main St", stopId = "x_1", lat = 10.0, lon = 20.0, modes = listOf("BUS")), Transitous.MapStop(name = "Main St", stopId = "x_2", lat = 10.001, lon = 20.0, modes = listOf("BUS")))
        assertEquals(listOf("x_2"), StopBoardPick.stand(plain, 10.0009, 20.0, "Main St (Stop B)")?.ids)
        assertNull(StopBoardPick.stand(plain, 10.0005, 20.0, "Main St (Stop B)"))
    }

    @Test fun `letter, then full name, then distance`() {
        fun best(name: String, vararg all: Pair<String, Double>) = StopBoardPick.best(name, all.toList(), { it.first }, { StopBoardPick.standOf(it.first) }, { it.second })?.let { "${it.first} ${it.second.toInt()}" }
        assertEquals("Slussen 90", best("Slussen T-bana", "Slussen/Södermalmstorg" to 20.0, "Slussen" to 90.0, "Slussen" to 200.0))
        assertEquals("Slussen (Stop B) 300", best("Slussen (Stop B)", "Slussen (Stop A)" to 5.0, "Slussen" to 10.0, "Slussen (Stop B)" to 300.0))
        assertNull(best("Slussen", "Gamla stan" to 5.0))
    }

    @Test fun `a request asks for the place's own stop and kind of vehicle`() {
        assertEquals("&exactRadius=true", StopBoardPick.query(rail = false, exact = true))
        assertEquals("", StopBoardPick.query(rail = false, exact = false))
        assertEquals(true, StopBoardPick.query(rail = true, exact = false).let { "SUBWAY" in it && "BUS" !in it })
        val e = Transitous.standAt(euston, 51.52777, -0.1317, "Euston Station (Stop E)")!!
        assertEquals("E" to listOf("gb-dft-bods_490000077E"), e.stand to Transitous.boardIds(e))
        assertNull(Transitous.standAt(euston, 51.52777, -0.1317, "Euston Station"))
    }

    private fun sec(t: String) = Instant.parse("2026-12-23T${t}:00Z").epochSecond
    private fun row(t: String, delay: Int? = null) = StopDeparture(t, sec(t), realtime = delay != null, tripId = t, delayMin = delay)

    @Test fun `a stand's letter stands on every row without a platform`() {
        val board = StopDepartures("S", listOf(StopDepartureLine("18", TransitMode.BUS, upcoming = listOf(row("01:20"), row("01:40").copy(platform = "2")))), "Europe/London")
        assertEquals(listOf("E", "2"), StopBoardPick.lettered(board, "E").lines[0].upcoming.map { it.platform })
        assertEquals(board, StopBoardPick.lettered(board, null))
    }

    /** "label|destination|time time; ..." with TfL's reply on it. */
    private fun live(open: String, mode: TransitMode, name: String, file: String, asked: MutableList<String>, vararg stops: String): String? {
        SourceHealth.reset()
        val board = StopDepartures(name, open.split("; ").map { l -> l.split('|').let { (a, b, c) -> StopDepartureLine(a, mode, b, destination = b, upcoming = c.split(' ').map { row(it) }) } }, "Europe/London")
        val sources = LiveSources({ url, _ -> asked += url.substringAfter("StopPoint/"); SourceAnswer.Page(200, "", res("/source/live/$file")) }, tmp.newFolder(), { sec("01:21") * 1000 }, { Calibration.DEFAULT })
        return runBlocking { sources.liveBoard(board, name, LatLng(51.5224, -0.1563), stops.toList()) { true } }?.lines?.joinToString("; ") { l ->
            "${l.label}|${l.destination}|" + l.upcoming.joinToString(" ") { d -> Instant.ofEpochSecond(d.epochSec!!).toString().substring(11, 16) + (if (d.realtime) "*" else "") + (d.platform?.let { "/$it" } ?: "") }
        }
    }

    @Test fun `London's buses and Tube get their live times, platform and destination`() {
        val asked = ArrayList<String>()
        assertEquals("N18|Trafalgar Square|01:44*/D 02:10/D; 74|Baker Street Station|01:25*/D; 9|Aldwych|01:30",
            live("N18|Northumberland Avenue|01:42 02:10; 74|Baker Street|01:24; 9|Aldwych|01:30", TransitMode.BUS, "Baker Street Station (Stop D)", "board_gb_bus.json", asked, "gb-dft-bods_490000011E", "gb-dft-bods_490000011D", "gb-dft-bods_9400ZZLUBST3"))
        assertEquals(listOf("490000011D/Arrivals"), asked)
        asked.clear()
        assertEquals("Bakerloo|Elephant & Castle|01:34*/Southbound platform 8 01:36*/Southbound platform 8 05:50/Southbound platform 8; Jubilee|Stratford|05:22",
            live("Bakerloo|Elephant & Castle|01:33 05:50; Jubilee|Stratford|05:22", TransitMode.SUBWAY, "Baker Street", "board_gb_tube.json", asked, "gb-dft-bods_490000011E", "gb-dft-bods_9400ZZLUBST3", "gb-dft-bods_9400ZZLUBST6"))
        assertEquals(listOf("940GZZLUBST/Arrivals"), asked)
    }
}
