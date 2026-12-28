package app.vela.core.source

import app.vela.core.config.Calibration
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant

/** Recorded replies (`source/live/`; Alberta's with other hospitals' names) of operators that count people or minutes; each also damaged, refused, and for another place. */
class WaitSourcesTest {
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

    private class Case(val key: String, val at: String, val files: String, val want: String, val name: String, val lat: Double, val lng: Double, val category: String)

    /** What the card would say; for a Tube station its usual week as well. */
    private fun Case.read(site: Map<String, String> = web(files), name: String = this.name, lat: Double = this.lat): String = runBlocking {
        val s = sources(site, at); val place = Place("p", name, LatLng(lat, lng), category = category)
        val week = if (key != "tfl") null else s.week(place)?.times?.days?.let { d -> "Monday 6 PM ${d[0].hours[18].occupancy}, Tuesday 8 AM ${d[1].hours[8].occupancy}, Saturday 3 PM ${d[5].hours[15].occupancy}" }
        val now = s.crowd(place)?.let { c -> listOfNotNull(c.label, c.word, c.waitMin, c.people?.let { "$it people" }, c.percent?.let { "$it%" }, Instant.ofEpochMilli(c.measuredMs).toString().substring(11, 16).takeIf { c.word == CrowdWord.BORDER_WAIT }).joinToString(", ") }
        listOfNotNull(week, now).joinToString("; ")
    }

    private val hk = "facility-hosp>er_hk_places.json aedwtdata2>er_hk.json"
    private val us = "data.bts.gov>border_ports.json bwt.cbp.gov>border_us.json"
    private val cases = listOf(
        Case("erab", "23:13:00", "waittimes/en>er_ab.json", "Alberta Health Services, ER_WAIT, 233", "Royal Alexandra Hospital", 53.5573, -113.4970, "Hospital"),
        Case("erab", "23:13:00", "waittimes/en>er_ab.json", "Alberta Health Services, ER_WAIT, 173", "University of Alberta Hospital", 53.5207, -113.5237, "Hospital"),
        Case("erbc", "23:13:00", "api/wait-times>er_bc.json", "edwaittimes.ca, ER_WAIT, 270", "Vancouver General Hospital", 49.2620, -123.1240, "Hospital"),
        Case("erhk", "23:13:00", hk, "Hospital Authority, ER_WAIT, 60", "Queen Mary Hospital", 22.2703, 114.1312, "Hospital"),
        Case("borderus", "23:13:00", us, "US Customs and Border Protection, BORDER_WAIT, 19, 23:05", "Peace Bridge", 42.9070, -78.9050, "Bridge"),
        Case("borderus", "23:13:00", us, "US Customs and Border Protection, BORDER_WAIT, 10, 23:07", "Ambassador Bridge", 42.3119, -83.0741, "Bridge"),
        Case("borderus", "23:13:00", us, "US Customs and Border Protection, BORDER_WAIT, 210, 22:00", "San Ysidro Port of Entry", 32.5430, -117.0290, "Border crossing station"),
        Case("borderhk", "23:13:00", "CPQueueTimeR>border_hk.json", "Immigration Department, QUEUE_NORMAL", "Lo Wu Control Point", 22.5290, 114.1130, "Border crossing station"),
        Case("taipei", "23:13:00", "loadLocationPeopleNum>taipei.json", "Taipei City Sports Centers, 50 people, 19%", "Taipei Beitou Sports Center", 25.1166, 121.5097, "Sports complex"),
        Case("waitz", "23:13:00", "waitz.io/live/ucsd>waitz.json", "Waitz, 62 people, 2%", "Geisel Library", 32.8811, -117.2376, "University library"),
        Case("vacan", "23:13:00", "/vacancy>vacan.json v1/places?>vacan_list.json", "VACAN, SEATS_FEW", "The Standard Bakers Tokyo", 35.6814, 139.7668, "Bakery"),
        Case("ski", "16:06:00", "www.vail.com>ski.html", "Vail Resorts, LIFT_WAIT, 2", "Vail Ski Resort", 39.6061, -106.3550, "Ski resort"),
        Case("tfl", "23:13:00", "StopPoint>tfl_near.json /Live>tfl_live.json crowding/>tfl_week.json", "Monday 6 PM 100, Tuesday 8 AM 67, Saturday 3 PM 14; Transport for London, BUSIER", "Oxford Circus", 51.5152, -0.1415, "Subway station"),
    )

    @Test fun `every real reply gives what a person reads in it`() { for (c in cases) assertEquals("${c.key} ${c.name}", c.want, c.read()) }

    @Test fun `a damaged reply gives less, never something else`() {
        val word = Regex("[A-Za-z0-9_:-]+")
        for (c in cases) for ((part, body) in web(c.files)) {
            fun ok(what: String, damaged: String) { val got = c.read(web(c.files) + (part to damaged)); assertTrue("${c.key} ${c.name} $what: $got", got.isEmpty() || got == c.want || got in c.want.split("; ")) }
            for (i in 0..9) ok("$part cut at $i/10", body.take(body.length * i / 10))
            LiveDefaults.ALL.getValue(c.key).values.flatMap { v -> word.findAll(v).map { it.value } }.toSet().filter { "\"$it\":" in body }.forEach { n -> ok("without $n", body.replace("\"$n\":", "\"new_$n\":")) }
        }
    }

    @Test fun `a refusal is never read and pauses the source at once`() {
        for (c in cases) {
            assertEquals(c.key, "", c.read(web(c.files).mapValues { res("wall_cloudflare.html") }))
            assertTrue(c.key, !SourceHealth.canTry(SourceHealth.Site.valueOf(LiveDefaults.ALL.getValue(c.key).getValue("breaker")), Instant.parse("2026-12-22T${c.at}Z").toEpochMilli()))
        }
    }

    @Test fun `another place, an old or an impossible value gives nothing`() {
        for (c in cases) assertEquals("${c.key} a degree away", "", c.read(lat = c.lat - 1))
        for (c in cases.filter { it.key !in listOf("ski", "taipei", "borderhk") }) assertEquals("${c.key} other name", "", c.read(name = "Golden Lion"))
        fun swap(key: String, a: String, b: String) = cases.first { it.key == key }.let { c -> c.read(web(c.files).mapValues { it.value.replace(a, b) }) }
        assertEquals("", swap("erbc", "2026-12-22T23:12", "2026-12-22T21:12"))
        assertEquals("", swap("erhk", "7:00AM", "3:00AM"))
        assertEquals("", swap("erab", "3 hr 53 min", "Wait times unavailable"))
        assertEquals("", swap("borderus", "At 5:57 pm EST", "At 2:00 pm EST"))
        assertEquals("", swap("borderus", "At 5:57 pm EST", ""))
        assertEquals("", swap("borderhk", "\"depQueue\":0", "\"depQueue\":99"))
        assertEquals("", swap("waitz", "\"people\":62", "\"people\":9000"))
        assertEquals("", swap("vacan", "\"crowded\"", "\"closed\""))
        assertEquals("", swap("ski", "\"Status\": 1", "\"Status\": 3"))
        assertEquals(cases.last().want.substringBefore(";"), swap("tfl", "\"dataAvailable\":true", "\"dataAvailable\":false"))
        assertEquals(listOf(63, 90, 25, 270, null, null), listOf("1 hr 3 min", "1.5 hours", "25 minutes", "270", "Wait times unavailable", null).map { WaitReaders.minutes(it) })
    }
}
