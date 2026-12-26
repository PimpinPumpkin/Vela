package app.vela.core.source

import app.vela.core.config.Calibration
import app.vela.core.model.LatLng
import app.vela.core.model.StopDeparture
import app.vela.core.model.StopDepartureLine
import app.vela.core.model.StopDepartures
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Recorded replies of the operators' own live boards (`source/live/`), also damaged and refused. */
class BoardSourcesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Before fun fresh() = SourceHealth.reset()

    private fun res(name: String) = checkNotNull(javaClass.getResource("/source/$name")) { name }.readText()

    /** "part of the address>file ..." as one site; anything else answers 404. */
    private fun web(files: String) = files.split(' ').associate { it.substringBefore('>') to res("live/" + it.substringAfter('>')) }

    private fun sources(web: Map<String, String>, at: String): LiveSources {
        SourceHealth.reset()
        val now = Instant.parse("2026-12-22T${at}Z").toEpochMilli()
        return LiveSources({ url, _ -> web.entries.firstOrNull { it.key in url }.let { SourceAnswer.Page(if (it == null) 404 else 200, "", it?.value.orEmpty()) } }, tmp.newFolder(), { now }, { Calibration.DEFAULT })
    }

    private inner class Board(val key: String, val now: String, val files: String, val at: LatLng, val stop: String, val name: String, val open: String, val want: String) {
        val zone: ZoneId = ZoneId.of(LiveDefaults.ALL.getValue(key).getValue("zone").ifEmpty { "America/Los_Angeles" })
        val day = if (key == "boardus") "2026-12-22" else "2026-12-23"

        /** "line|destination|times; ..." as the open feed gives it: timetable only, each run with its trip. */
        fun board() = StopDepartures(name, open.split("; ").map { l ->
            val (label, head, times) = l.split('|')
            StopDepartureLine(label.substringBefore('='), headsign = head, destination = head, lineName = label.substringAfter('=', "").ifEmpty { null }, upcoming = times.split(' ').map { StopDeparture(it, LocalDateTime.parse("${day}T$it").atZone(zone).toEpochSecond(), tripId = "t$it") })
        }, zone.id)

        /** The same with what is live: `*` and the delay, `/platform`, `~crowding`. */
        fun read(site: Map<String, String> = web(files)): String? = runBlocking { sources(site, now).liveBoard(board(), name, at, listOf(stop)) { true } }?.lines?.joinToString("; ") { l ->
            "${l.label}|${l.headsign}|" + l.upcoming.joinToString(" ") { d ->
                Instant.ofEpochSecond(d.epochSec!!).atZone(zone).format(DateTimeFormatter.ofPattern("HH:mm")) + (if (d.realtime) "*" + (d.delayMin ?: "") else "") + (d.platform?.let { "/$it" } ?: "") + (d.crowding?.let { "~$it" } ?: "")
            }
        }
    }

    private val boards by lazy {
        listOf(
            Board("boardat", "23:17:00", "diva=60201320>board_at.json", LatLng(48.2085, 16.3722), "at-PTA-Eastern-Region-Flex-2027_at:49:1320:0:1", "Stephansplatz",
                "U1|Wien Leopoldau|00:22 00:32 00:45; U1|Wien Alaudagasse|00:40; 1A|Wien Schottentor|00:30", "U1|Wien Leopoldau|00:18*/1 00:32*/1 00:45; U1|Wien Alaudagasse|00:40; 1A|Wien Schottentor|00:30"),
            Board("boardse", "23:17:00", "sites/9192/>board_se.json v1/sites>board_se_sites.json", LatLng(59.3195, 18.0722), "se-Trafiklab_740020101", "Slussen T-bana",
                "18|Farsta Strand T-bana|00:18 00:48 01:18; 14|Mörby centrum T-bana|00:19", "18|Farsta Strand T-bana|00:18*0/4 00:48*0/4 01:18; 14|Mörby centrum T-bana|00:19*0/2 00:49*0/2"),
            Board("boardbe", "23:17:00", "liveboard>board_be.json stations/>board_be_sites.json", LatLng(51.0357, 3.7107), "", "Gent-Sint-Pieters",
                "IC 2845|Bruges|00:22; IC 545|Ostende|01:01; T1|Gentbrugge Stelplaats|00:20", "IC 2845|Bruges|00:22*0/12~least; IC 545|Ostende|01:01*0/12~least; T1|Gentbrugge Stelplaats|00:20"),
            Board("boardch", "23:26:00", "id=8503000>board_ch.json", LatLng(47.3779, 8.5402), "ch-opentransportdataswiss26_ch:1:sloid:3000:0:1", "Zürich HB",
                "S6|Zürich Tiefenbrunnen|00:30; S12|Brugg AG|04:44", "S6|Zürich Tiefenbrunnen|00:30*0/43/44~least; S12|Brugg AG|04:44"),
            Board("boardsg", "23:17:00", "id=01559>board_sg.json", LatLng(1.3002, 103.8561), "sg-LTA_01559", "Bugis",
                "48|Opp Blk 3014|07:19 07:40 08:05", "48|Opp Blk 3014|07:22*~least 07:33*~least 07:44*~least 08:05"),
            Board("boardhkbus", "23:26:40", "stop-eta/50C82DFB0AC97FC8>board_hk.json", LatLng(22.2819, 114.1581), "hk-Hong-Kong-Transit_KMB-50C82DFB0AC97FC8", "Statue Square",
                "101|Kwun Tong (Yue Man Square)|07:45 08:00; 111|Ping Shek|07:50", "101|Kwun Tong (Yue Man Square)|07:46* 08:00; 111|Ping Shek|07:50"),
            Board("boardmtr", "23:17:05", "line=TWL&sta=CEN>board_mtr.json", LatLng(22.2819, 114.1581), "hk-Hong-Kong-Transit_MTR-CEN", "Central",
                "TWL|Tsuen Wan|07:18 07:22 07:50; ISL|Chai Wan|07:20", "TWL|Tsuen Wan|07:19*/2 07:23*/1 07:27*/2 07:31*/1 07:50; ISL|Chai Wan|07:20"),
            Board("boardus", "23:26:00", "v3/trains>board_us.json", LatLng(38.5840, -121.5008), "us-Amtrak_SAC", "Sacramento",
                "CC=Capitol Corridor|Oakland Jack London Square|15:53 17:53; 5=California Zephyr|Emeryville|15:22", "CC|Oakland Jack London Square|15:53*0 17:53; 5|Emeryville|15:22"),
        )
    }

    @Test fun `live times land on the right line and keep the timetable after them`() {
        for (b in boards) assertEquals(b.key, b.want, b.read())
        val kept = runBlocking { boards[0].let { b -> sources(web(b.files), b.now).liveBoard(b.board(), b.name, b.at, listOf(b.stop)) { true } } }
        assertEquals(listOf("t00:22", "t00:32", "t00:45"), kept!!.lines[0].upcoming.map { it.tripId })
        assertNull(runBlocking { boards[0].let { b -> sources(web(b.files), b.now).liveBoard(b.board(), b.name, b.at, listOf(b.stop)) { false } } })
    }

    @Test fun `a damaged or refused board changes nothing it cannot read`() {
        for (b in boards) for ((part, body) in web(b.files)) {
            for (i in 0..9) b.read(web(b.files) + (part to body.take(body.length * i / 10))).let { assertTrue("${b.key} cut $i: $it", it == null || it == b.want) }
            assertNull(b.key, b.read(web(b.files) + (part to res("wall_cloudflare.html"))))
        }
    }
}
